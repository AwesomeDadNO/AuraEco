package indexer

import (
	"context"
	"crypto/sha1"
	"encoding/hex"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestTorrentInfo(t *testing.T) {
	bs := func(s string) string { return fmt.Sprintf("%d:%s", len(s), s) }
	info := "d" + bs("length") + "i1234e" + bs("name") + bs("Album.zip") + bs("piece length") + "i16384e" + bs("pieces") + bs(strings.Repeat("a", 20)) + "e"
	torrent := "d" + bs("announce") + bs("udp://tr.example:80") + bs("announce-list") +
		"ll" + bs("udp://tr.example:80") + "el" + bs("http://tr2.ex/an") + "ee" + bs("info") + info + "e"
	hash, trackers, err := TorrentInfo([]byte(torrent))
	if err != nil {
		t.Fatal(err)
	}
	want := sha1.Sum([]byte(info))
	if hash != hex.EncodeToString(want[:]) {
		t.Fatalf("hash %s", hash)
	}
	if len(trackers) != 2 || trackers[0] != "udp://tr.example:80" || trackers[1] != "http://tr2.ex/an" {
		t.Fatalf("trackers %v", trackers)
	}
	for _, bad := range []string{"", "x", "d4:infoi1e", "d4:info", "d3:abc"} {
		if _, _, err := TorrentInfo([]byte(bad)); err == nil {
			t.Errorf("%q: no error", bad)
		}
	}
}

func TestGuessFormat(t *testing.T) {
	for title, want := range map[string]string{
		"Artist - Album (2021) [FLAC]":         "FLAC",
		"Artist - Album 2021 FLAC 24bit 96kHz": "FLAC 24-bit",
		"Artist - Album (2021) [24-96 FLAC]":   "FLAC 24-bit",
		"Artist - Album [MP3 320]":             "MP3 320",
		"Artist - Album 2020 Mp3 320kbps":      "MP3 320",
		"Artist - Album [V0]":                  "MP3 V0",
		"Artist - Album (AAC)":                 "AAC",
		"Artist - Album":                       "",
	} {
		if got := GuessFormat(title); got != want {
			t.Errorf("%q: %q, want %q", title, got, want)
		}
	}
}

func TestMatching(t *testing.T) {
	rs := []Release{
		{ID: "mp3", Title: "Björk - Homogenic (1997) [MP3 320]", Seeders: 50},
		{ID: "flac", Title: "Bjork - Homogenic 1997 FLAC", Seeders: 10},
		{ID: "dead", Title: "Björk - Homogenic FLAC", Seeders: 0},
		{ID: "disco", Title: "Björk - Discography 1993-2022 FLAC (incl. Homogenic)", Seeders: 400},
		{ID: "other", Title: "Björk - Debut FLAC", Seeders: 90},
	}
	got := Matching(rs, "Björk", "Homogenic")
	if len(got) != 2 || got[0].ID != "flac" || got[1].ID != "mp3" {
		ids := []string{}
		for _, r := range got {
			ids = append(ids, r.ID)
		}
		t.Fatalf("got %v", ids)
	}
	if got := Matching(rs, "Various Artists", "Debut"); len(got) != 1 || got[0].ID != "other" {
		t.Fatalf("various: %v", got)
	}
}

func TestProwlarrSearchAndMagnet(t *testing.T) {
	torrent := "d4:infod4:name1:ae8:announce12:udp://t.ex:1e"
	var srvURL string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/api/v1/search":
			if r.Header.Get("X-Api-Key") != "KEY" {
				w.WriteHeader(401)
				return
			}
			if r.URL.Query().Get("categories") != "3000" || r.URL.Query().Get("query") != "donda" {
				t.Errorf("query %v", r.URL.Query())
			}
			fmt.Fprintf(w, `[
			 {"guid":"1","title":"Kanye West - Donda [MP3]","size":100,"indexer":"A","indexerId":1,"seeders":5,"protocol":"torrent","magnetUrl":"magnet:?xt=urn:btih:%s"},
			 {"guid":"2","title":"Kanye West - Donda FLAC","size":900,"indexer":"B","indexerId":2,"seeders":30,"protocol":"torrent","downloadUrl":"%s/dl/torrent"},
			 {"guid":"3","title":"Kanye West - Donda (nzb)","indexer":"C","indexerId":3,"protocol":"usenet","downloadUrl":"%s/x"},
			 {"guid":"4","title":"dup","indexer":"D","indexerId":4,"seeders":1,"protocol":"torrent","infoHash":"%s","magnetUrl":"magnet:?xt=urn:btih:%s"},
			 {"guid":"5","title":"Kanye West - Donda redirect","indexer":"E","indexerId":5,"seeders":2,"protocol":"torrent","downloadUrl":"%s/dl/redirect"}
			]`, strings.Repeat("ab", 20), srvURL, srvURL, strings.Repeat("ab", 20), strings.Repeat("ab", 20), srvURL)
		case "/dl/torrent":
			if r.Header.Get("X-Api-Key") != "" {
				t.Error("API key sent with a download")
			}
			w.Write([]byte(torrent))
		case "/dl/redirect":
			http.Redirect(w, r, "magnet:?xt=urn:btih:"+strings.Repeat("cd", 20), http.StatusFound)
		default:
			w.WriteHeader(404)
		}
	}))
	defer srv.Close()
	srvURL = srv.URL

	p := NewProwlarr(srv.URL+"/", "KEY")
	rs, err := p.Search(context.Background(), "donda", 0)
	if err != nil {
		t.Fatal(err)
	}
	if len(rs) != 3 {
		t.Fatalf("want 3 torrents (usenet and duplicate dropped), got %d: %+v", len(rs), rs)
	}
	if rs[0].Indexer != "B" || rs[0].Format != "FLAC" || !strings.HasPrefix(rs[0].ID, "src_") {
		t.Fatalf("order/fields: %+v", rs[0])
	}

	m, err := p.Magnet(context.Background(), rs[0])
	if err != nil {
		t.Fatal(err)
	}
	h := sha1.Sum([]byte("d4:name1:ae"))
	if !strings.HasPrefix(m, "magnet:?xt=urn:btih:"+hex.EncodeToString(h[:])) || !strings.Contains(m, "tr=udp") {
		t.Fatalf("magnet from torrent: %s", m)
	}
	m, err = p.Magnet(context.Background(), rs[2])
	if err != nil || m != "magnet:?xt=urn:btih:"+strings.Repeat("cd", 20) {
		t.Fatalf("magnet from redirect: %s %v", m, err)
	}

	if _, err := NewProwlarr(srv.URL, "WRONG").Search(context.Background(), "donda", 0); err == nil || !strings.Contains(err.Error(), "API-nøkkelen") {
		t.Fatalf("bad key: %v", err)
	}
}

func TestKnabenSearch(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		q := r.URL.Query()
		if r.URL.Path != "/v2/search" || q.Get("q") != "homogenic" || q.Get("c") != "1000000" || q.Get("o") != "seeders" {
			t.Errorf("request %s", r.URL)
		}
		fmt.Fprintf(w, `{"hits":[
		 {"id":"a","title":"Björk - Homogenic [FLAC]","bytes":300,"hash":"%s","magnetUrl":null,"seeders":9,"peers":12,"tracker":"TPB","details":"https://x/1","date":"2025-01-02T00:00:00+00:00"},
		 {"id":"b","title":"no hash","bytes":1,"hash":"","magnetUrl":null,"seeders":3,"peers":3,"tracker":"Y"},
		 {"id":"c","title":"Björk - Homogenic MP3","bytes":100,"hash":"","magnetUrl":"magnet:?xt=urn:btih:%s&dn=x","seeders":2,"peers":2,"tracker":"Z"}]}`,
			strings.Repeat("AB", 20), strings.Repeat("cd", 20))
	}))
	defer srv.Close()
	k := NewKnaben()
	k.BaseURL = srv.URL
	rs, err := k.Search(context.Background(), "homogenic", 0)
	if err != nil {
		t.Fatal(err)
	}
	if len(rs) != 2 || rs[0].InfoHash != strings.Repeat("ab", 20) || rs[0].Leechers != 3 || rs[0].Format != "FLAC" || rs[0].Source != "Knaben" || rs[0].Indexer != "TPB" {
		t.Fatalf("hits %+v", rs)
	}
	if rs[1].InfoHash != strings.Repeat("cd", 20) {
		t.Fatalf("hash from magnet: %+v", rs[1])
	}
	m, err := MagnetFor(context.Background(), []Source{k}, rs[0])
	if err != nil || !strings.HasPrefix(m, "magnet:?xt=urn:btih:"+strings.Repeat("ab", 20)) {
		t.Fatalf("magnet %q %v", m, err)
	}
}

type failSource struct{}

func (failSource) Name() string { return "Broken" }
func (failSource) Search(context.Context, string, int) ([]Release, error) {
	return nil, fmt.Errorf("nede")
}
func (failSource) Magnet(context.Context, Release) (string, error) { return "", fmt.Errorf("nede") }

type listSource []Release

func (listSource) Name() string                                             { return "List" }
func (l listSource) Search(context.Context, string, int) ([]Release, error) { return l, nil }
func (listSource) Magnet(context.Context, Release) (string, error)          { return "", nil }

func TestSearchAll(t *testing.T) {
	a := listSource{{ID: "1", InfoHash: "h1", Seeders: 1}, {ID: "2", InfoHash: "h2", Seeders: 9}}
	b := listSource{{ID: "3", InfoHash: "h1", Seeders: 50}, {ID: "4", Seeders: 5}}
	rs, err := SearchAll(context.Background(), []Source{a, failSource{}, b}, "q", 10)
	if err != nil || len(rs) != 3 || rs[0].ID != "2" || rs[2].ID != "1" {
		t.Fatalf("merged %+v %v", rs, err)
	}
	if _, err := SearchAll(context.Background(), []Source{failSource{}}, "q", 10); err == nil {
		t.Fatal("all failed but no error")
	}
}
