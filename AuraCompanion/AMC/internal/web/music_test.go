package web

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/debrid"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/downloads"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/library"
)

// fakeDownloader is the fake debrid provider that can also fetch torrents.
type fakeDownloader struct {
	*fakeProvider
	files string // base URL serving the files
}

func (f *fakeDownloader) AddMagnet(context.Context, *debrid.Credentials, string) (string, error) {
	return "T1", nil
}
func (f *fakeDownloader) Transfer(context.Context, *debrid.Credentials, string) (*debrid.Transfer, error) {
	return &debrid.Transfer{ID: "T1", Name: "Sleep Token - Even in Arcadia (2025) [FLAC]", Ready: true,
		Files: []debrid.RemoteFile{{ID: "1", Path: "Sleep Token - Even in Arcadia (2025) [FLAC]/01 Look to Windward.flac", Size: 4}}}, nil
}
func (f *fakeDownloader) FileURL(context.Context, *debrid.Credentials, *debrid.Transfer, debrid.RemoteFile) (string, error) {
	return f.files + "/file", nil
}

type musicHarness struct {
	*harness
	downloadDir string
	scans       chan struct{}
}

func newMusicHarness(t *testing.T) *musicHarness {
	h, _ := newLibraryHarness(t)
	hash := strings.Repeat("ab", 20)
	ext := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/file":
			w.Write([]byte("fLaC"))
		case "/api/v1/system/status":
			fmt.Fprint(w, `{"version":"1.30.0"}`)
		case "/api/v1/indexer":
			fmt.Fprint(w, `[{"enable":true},{"enable":false}]`)
		case "/api/v1/search":
			if r.Header.Get("X-Api-Key") != "PKEY" {
				w.WriteHeader(401)
				return
			}
			fmt.Fprintf(w, `[{"guid":"g1","title":"Sleep Token - Even in Arcadia (2025) [FLAC]","size":400000000,"indexer":"Idx","indexerId":1,"seeders":40,"protocol":"torrent","magnetUrl":"magnet:?xt=urn:btih:%s"}]`, hash)
		case "/v2/search":
			if r.URL.Query().Get("c") != "1000000" {
				t.Errorf("knaben category %q", r.URL.Query().Get("c"))
			}
			// The same torrent as Prowlarr's (merged), plus an MP3 one.
			fmt.Fprintf(w, `{"hits":[
			 {"id":"k1","title":"Sleep Token - Even in Arcadia (2025) [FLAC]","bytes":400000000,"hash":"%s","magnetUrl":null,"seeders":38,"peers":40,"tracker":"The Pirate Bay"},
			 {"id":"k2","title":"Sleep Token - Even in Arcadia (2025) MP3 320","bytes":100000000,"hash":"%s","magnetUrl":null,"seeders":12,"peers":12,"tracker":"1337x"}]}`,
				strings.ToUpper(hash), strings.Repeat("12", 20))
		case "/ws/2/release-group/":
			fmt.Fprint(w, `{"release-groups":[{"id":"0d6a5a2c-1f8f-4b3c-9c11-5d8a1f0e2b3a","title":"Even in Arcadia","primary-type":"Album","first-release-date":"2025-05-09","artist-credit":[{"name":"Sleep Token","joinphrase":""}]},
			 {"id":"rg-donda","title":"Donda","primary-type":"Album","artist-credit":[{"name":"Kanye West","joinphrase":""}]}]}`)
		case "/ws/2/recording/":
			fmt.Fprint(w, `{"recordings":[
			 {"id":"rec-1","title":"Look to Windward","length":464000,"artist-credit":[{"name":"Sleep Token","joinphrase":""}],
			  "releases":[{"title":"Look to Windward","status":"Official","date":"2025-04-01","release-group":{"id":"rg-single","primary-type":"Single"}},
			              {"title":"Even in Arcadia","status":"Official","date":"2025-05-09","release-group":{"id":"0d6a5a2c-1f8f-4b3c-9c11-5d8a1f0e2b3a","primary-type":"Album"}}]},
			 {"id":"rec-2","title":"Hurricane","length":243000,"artist-credit":[{"name":"Kanye West","joinphrase":""}],
			  "releases":[{"title":"Donda","status":"Official","date":"2021","release-group":{"id":"rg-donda","primary-type":"Album"}}]}]}`)
		case "/ws/2/release-group/0d6a5a2c-1f8f-4b3c-9c11-5d8a1f0e2b3a":
			fmt.Fprint(w, `{"id":"0d6a5a2c-1f8f-4b3c-9c11-5d8a1f0e2b3a","title":"Even in Arcadia","artist-credit":[{"name":"Sleep Token","joinphrase":""}]}`)
		default:
			w.WriteHeader(404)
		}
	}))
	t.Cleanup(ext.Close)

	dl := &fakeDownloader{fakeProvider: h.fake, files: ext.URL}
	h.srv.providers = []debrid.Provider{dl}
	h.srv.MusicBrainzURL = ext.URL + "/ws/2"
	h.srv.KnabenURL = ext.URL
	dir := t.TempDir()
	h.srv.store.Update(func(c *config.Config) error {
		c.DownloadDir = dir
		c.Debrid = map[string]config.DebridAccount{"fake": {Enabled: true, Token: "TOKEN"}}
		return nil
	})
	if code, out := h.do("PUT", "/api/settings", map[string]any{
		"music_dir": h.srv.store.Get().MusicDir, "download_dir": dir,
		"metadata": map[string]any{"musicbrainz": true},
		"indexer":  map[string]any{"enabled": true, "url": ext.URL, "api_key": "PKEY"},
	}); code != 200 || out["indexer"].(map[string]any)["has_key"] != true {
		t.Fatalf("settings: %d %v", code, out)
	}

	// Scan the download folder too, as AMC does, and report changes.
	h.srv.Library = library.New(func() []string { c := h.srv.store.Get(); return []string{c.MusicDir, c.DownloadDir} }, t.TempDir())
	h.srv.Library.OnChange = h.srv.LibraryChanged
	if err := h.srv.Library.Scan(context.Background()); err != nil {
		t.Fatal(err)
	}
	mh := &musicHarness{harness: h, downloadDir: dir, scans: make(chan struct{}, 8)}
	h.srv.Downloads = downloads.New(downloads.Options{
		DownloadDir: func() string { return h.srv.store.Get().DownloadDir },
		Service:     h.srv.DownloadService,
		Resolve:     h.srv.ResolveDownload,
		OnDone:      func(downloads.Job) { mh.scans <- struct{}{} },
		OnUpdate:    h.srv.DownloadChanged,
	})
	ctx, cancel := context.WithCancel(context.Background())
	t.Cleanup(cancel)
	go h.srv.Downloads.Run(ctx)
	return mh
}

func (h *musicHarness) waitDone(id string) map[string]any {
	h.t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for {
		_, j := h.do("GET", "/api/admin/downloads", nil)
		for _, it := range j["items"].([]any) {
			m := it.(map[string]any)
			if m["id"] == id && (m["state"] == "done" || m["state"] == "failed") {
				return m
			}
		}
		if time.Now().After(deadline) {
			h.t.Fatalf("download %s did not finish: %v", id, j)
		}
		time.Sleep(10 * time.Millisecond)
	}
}

func TestAppSearchesAndDownloads(t *testing.T) {
	h := newMusicHarness(t)
	tok := h.pairDevice("phone-dl")

	_, st := h.app("GET", "/api/music/status", tok, nil)
	if st["sources"] != true || st["download"] != true || st["service"] != "Fake" || st["can_download"] != true {
		t.Fatalf("status %v", st)
	}

	code, out := h.app("GET", "/api/music/sources?q=sleep+token", tok, nil)
	items, _ := out["items"].([]any)
	if code != 200 || len(items) != 2 {
		t.Fatalf("sources (Knaben + Prowlarr, merged): %d %v", code, out)
	}
	hit := items[0].(map[string]any)
	if hit["format"] != "FLAC" || hit["magnet_url"] != nil || hit["source"] != "Knaben" || hit["indexer"] != "The Pirate Bay" {
		t.Fatalf("hit leaks or lacks fields: %v", hit)
	}

	code, out = h.app("POST", "/api/music/downloads", tok, map[string]string{"source_id": hit["id"].(string)})
	if code != 202 {
		t.Fatalf("request: %d %v", code, out)
	}
	job := out["download"].(map[string]any)
	if job["mine"] != true || job["requested_by"] != "phone-dl" {
		t.Fatalf("job %v", job)
	}
	done := h.waitDone(job["id"].(string))
	if done["state"] != "done" {
		t.Fatalf("job failed: %v", done)
	}
	<-h.scans
	b, err := os.ReadFile(filepath.Join(h.downloadDir, "Sleep Token - Even in Arcadia (2025) [FLAC]", "01 Look to Windward.flac"))
	if err != nil || string(b) != "fLaC" {
		t.Fatalf("file: %q %v", b, err)
	}

	// Another device sees the job but cannot cancel it.
	other := h.pairDevice("tv-dl")
	if code, out := h.app("GET", "/api/music/downloads", other, nil); code != 200 || len(out["items"].([]any)) != 1 || out["items"].([]any)[0].(map[string]any)["mine"] != false {
		t.Fatalf("list for other: %d %v", code, out)
	}
	if code, _ := h.app("DELETE", "/api/music/downloads/"+job["id"].(string), other, nil); code != 403 {
		t.Fatalf("other device cancelled: %d", code)
	}
	if code, _ := h.app("DELETE", "/api/music/downloads/"+job["id"].(string), tok, nil); code != 200 {
		t.Fatalf("own remove: %d", code)
	}

	// Apps cannot send raw magnets.
	if code, _ := h.app("POST", "/api/music/downloads", tok, map[string]string{"magnet": "magnet:?xt=urn:btih:" + strings.Repeat("cd", 20)}); code != 400 {
		t.Fatalf("app magnet: %d", code)
	}

	// The admin can switch downloads off for a device.
	h.do("POST", "/api/devices/tv-dl/downloads", map[string]bool{"can_download": false})
	if code, out := h.app("POST", "/api/music/downloads", other, map[string]string{"source_id": hit["id"].(string)}); code != 403 || out["error"] != "not_allowed" {
		t.Fatalf("blocked device: %d %v", code, out)
	}
}

func TestDownloadAlbumByReleaseID(t *testing.T) {
	h := newMusicHarness(t)
	tok := h.pairDevice("phone-rg")
	code, out := h.app("POST", "/api/music/downloads", tok, map[string]string{"release_id": "0d6a5a2c-1f8f-4b3c-9c11-5d8a1f0e2b3a"})
	if code != 202 {
		t.Fatalf("request: %d %v", code, out)
	}
	job := out["download"].(map[string]any)
	if job["artist"] != "Sleep Token" || job["album"] != "Even in Arcadia" {
		t.Fatalf("lookup: %v", job)
	}
	done := h.waitDone(job["id"].(string))
	if done["state"] != "done" || done["indexer"] != "The Pirate Bay" || done["source"] != "Knaben" || done["format"] != "FLAC" {
		t.Fatalf("resolved job: %v", done)
	}
}

func TestKnabenAloneIsEnough(t *testing.T) {
	h := newMusicHarness(t)
	// Prowlarr off: Knaben (on by default) still finds and downloads the album.
	h.do("PUT", "/api/settings", map[string]any{
		"download_dir": h.downloadDir, "metadata": map[string]any{"musicbrainz": true},
		"indexer": map[string]any{"enabled": false},
	})
	tok := h.pairDevice("phone-kn")
	_, st := h.app("GET", "/api/music/status", tok, nil)
	if st["download"] != true || fmt.Sprint(st["search_sources"]) != "[Knaben]" {
		t.Fatalf("status %v", st)
	}
	code, out := h.app("POST", "/api/music/downloads", tok, map[string]string{"artist": "Sleep Token", "album": "Even in Arcadia"})
	if code != 202 {
		t.Fatalf("request: %d %v", code, out)
	}
	done := h.waitDone(out["download"].(map[string]any)["id"].(string))
	if done["state"] != "done" || done["source"] != "Knaben" || done["format"] != "FLAC" {
		t.Fatalf("job %v", done)
	}

	// Both off: nothing to search with.
	h.do("PUT", "/api/settings", map[string]any{
		"download_dir": h.downloadDir, "metadata": map[string]any{"musicbrainz": true},
		"indexer": map[string]any{"knaben": false, "enabled": false},
	})
	if code, out := h.app("GET", "/api/music/sources?q=x", tok, nil); code != 409 || out["status"] != "unavailable" {
		t.Fatalf("no sources: %d %v", code, out)
	}
}

func TestAdminSearchMagnetAndIndexerTest(t *testing.T) {
	h := newMusicHarness(t)
	if _, out := h.do("POST", "/api/indexer/test", map[string]any{}); out["ok"] != true || !strings.Contains(out["detail"].(string), "1 aktive") {
		t.Fatalf("indexer test: %v", out)
	}
	if code, out := h.do("GET", "/api/admin/sources?q=sleep", nil); code != 200 || len(out["items"].([]any)) != 2 {
		t.Fatalf("admin sources: %d %v", code, out)
	}
	if code, out := h.do("POST", "/api/admin/downloads", map[string]string{"magnet": "not a magnet"}); code != 400 {
		t.Fatalf("bad magnet: %d %v", code, out)
	}
	code, out := h.do("POST", "/api/admin/downloads", map[string]string{"magnet": "magnet:?xt=urn:btih:" + strings.Repeat("ef", 20) + "&dn=Some+Album"})
	if code != 200 {
		t.Fatalf("magnet: %d %v", code, out)
	}
	job := out["download"].(map[string]any)
	if job["title"] != "Some Album" || job["requested_by"] != "Admin" {
		t.Fatalf("job %v", job)
	}
	h.waitDone(job["id"].(string))
	if _, out := h.do("POST", "/api/admin/downloads/clear", map[string]any{}); len(out["items"].([]any)) != 0 {
		t.Fatalf("clear: %v", out)
	}

	// Settings keep the key when it is left out, and never return it.
	_, s := h.do("PUT", "/api/settings", map[string]any{
		"download_dir": h.downloadDir, "metadata": map[string]any{"musicbrainz": true},
		"indexer": map[string]any{"enabled": true, "url": "http://localhost:9696"},
	})
	if h.srv.store.Get().Indexer.APIKey != "PKEY" || strings.Contains(fmt.Sprint(s), "PKEY") {
		t.Fatalf("key handling: %v", s)
	}
}

func TestCombinedSearch(t *testing.T) {
	h := newMusicHarness(t)
	tok := h.pairDevice("phone-s")
	code, out := h.app("GET", "/api/music/search?q=donda", tok, nil)
	if code != 200 {
		t.Fatalf("search: %d %v", code, out)
	}
	lib := out["library"].(map[string]any)
	if len(lib["albums"].([]any)) != 1 {
		t.Fatalf("library part: %v", lib)
	}
	albums := out["albums"].([]any)
	if len(albums) != 2 || albums[0].(map[string]any)["in_library"] != nil || albums[1].(map[string]any)["in_library"] == nil {
		t.Fatalf("albums: %v", albums)
	}
	songs := out["songs"].([]any)
	first := songs[0].(map[string]any)
	// The album is preferred over the single the song also came out on.
	if len(songs) != 2 || first["release_id"] != "0d6a5a2c-1f8f-4b3c-9c11-5d8a1f0e2b3a" || first["album"] != "Even in Arcadia" || first["in_library"] != nil {
		t.Fatalf("songs: %v", songs)
	}
	if songs[1].(map[string]any)["in_library"] == nil {
		t.Fatalf("Hurricane is on the server: %v", songs[1])
	}
	if _, out := h.app("GET", "/api/music/search?q=x&types=songs", tok, nil); len(out["albums"].([]any)) != 0 {
		t.Fatalf("types=songs still searched albums: %v", out)
	}
}

// sse reads Server-Sent Events from an open stream.
type sse struct {
	t  *testing.T
	rd *bufio.Reader
}

func (s *sse) next() (string, map[string]any) {
	s.t.Helper()
	var name, data string
	for {
		line, err := s.rd.ReadString('\n')
		if err != nil {
			s.t.Fatalf("stream ended: %v", err)
		}
		line = strings.TrimRight(line, "\n")
		switch {
		case strings.HasPrefix(line, "event: "):
			name = line[7:]
		case strings.HasPrefix(line, "data: "):
			data = line[6:]
		case line == "" && name != "":
			var m map[string]any
			json.Unmarshal([]byte(data), &m)
			return name, m
		}
	}
}

func TestEventStream(t *testing.T) {
	h := newMusicHarness(t)
	tok := h.pairDevice("phone-ev")

	req, _ := http.NewRequest("GET", h.ts.URL+"/api/events", nil)
	if resp, _ := http.DefaultClient.Do(req); resp.StatusCode != 401 {
		t.Fatalf("no token: %d", resp.StatusCode)
	}
	req.Header.Set("Authorization", "Bearer "+tok)
	resp, err := http.DefaultClient.Do(req)
	if err != nil || resp.Header.Get("Content-Type") != "text/event-stream" {
		t.Fatalf("stream: %v %v", err, resp.Header)
	}
	defer resp.Body.Close()
	ev := &sse{t: t, rd: bufio.NewReader(resp.Body)}
	name, hello := ev.next()
	if name != "hello" || hello["library"].(map[string]any)["tracks"] != 4.0 || hello["music"].(map[string]any)["download"] != true {
		t.Fatalf("hello: %s %v", name, hello)
	}
	// The admin page sees the app as connected.
	_, devs := h.do("GET", "/api/devices", nil)
	if devs["devices"].([]any)[0].(map[string]any)["live"] != true {
		t.Fatalf("not live: %v", devs)
	}

	code, out := h.app("POST", "/api/music/downloads", tok, map[string]string{"artist": "Sleep Token", "album": "Even in Arcadia"})
	if code != 202 {
		t.Fatalf("request: %d %v", code, out)
	}
	id := out["download"].(map[string]any)["id"]
	sawDone, sawLibrary, albumIDs := false, false, []any(nil)
	deadline := time.Now().Add(10 * time.Second)
	for (!sawLibrary || albumIDs == nil) && time.Now().Before(deadline) {
		name, data := ev.next()
		switch name {
		case "download":
			if data["id"] != id || data["mine"] != true {
				t.Fatalf("download event: %v", data)
			}
			if data["state"] == "done" {
				sawDone = true
				if ids, ok := data["album_ids"].([]any); ok {
					albumIDs = ids
				}
			}
		case "library":
			sawLibrary = true
			if data["tracks"] != 5.0 {
				t.Fatalf("library event: %v", data)
			}
		}
		if sawDone && !sawLibrary {
			select {
			case <-h.scans:
				go h.srv.Library.Scan(context.Background())
			default:
			}
		}
	}
	if !sawDone || !sawLibrary || len(albumIDs) != 1 {
		t.Fatalf("done=%v library=%v album_ids=%v", sawDone, sawLibrary, albumIDs)
	}
	if code, out := h.app("GET", "/api/library/albums/"+albumIDs[0].(string), tok, nil); code != 200 {
		t.Fatalf("album from download: %d %v", code, out)
	}

	// Removing the device closes its stream.
	h.do("POST", "/api/devices/phone-ev/remove", map[string]any{})
	done := make(chan struct{})
	go func() {
		for {
			if _, err := ev.rd.ReadString('\n'); err != nil {
				close(done)
				return
			}
		}
	}()
	select {
	case <-done:
	case <-time.After(3 * time.Second):
		t.Fatal("stream still open after the device was removed")
	}
}

func TestNewestSearchWins(t *testing.T) {
	h := newMusicHarness(t)
	tok := h.pairDevice("phone-typing")
	type res struct {
		q   string
		out map[string]any
		at  time.Time
	}
	results := make(chan res, 3)
	for _, q := range []string{"s", "sl", "sleep"} {
		go func() {
			_, out := h.app("GET", "/api/music/search?q="+q, tok, nil)
			results <- res{q, out, time.Now()}
		}()
		time.Sleep(50 * time.Millisecond)
	}
	var last res
	for i := 0; i < 3; i++ {
		r := <-results
		if r.q != "sleep" && r.out["superseded"] != true {
			t.Fatalf("%q was not superseded: %v", r.q, r.out)
		}
		last = r
	}
	if last.q != "sleep" || last.out["superseded"] != nil || len(last.out["albums"].([]any)) == 0 {
		t.Fatalf("newest search must answer last, with results: %q %v", last.q, last.out)
	}
	// Another device's search is not affected.
	other := h.pairDevice("tv-typing")
	if _, out := h.app("GET", "/api/music/search?q=x", other, nil); out["superseded"] != nil {
		t.Fatalf("other device: %v", out)
	}
}
