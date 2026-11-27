package debrid

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestMagnetHash(t *testing.T) {
	hex := strings.Repeat("ab", 20)
	if got := MagnetHash("magnet:?xt=urn:btih:" + strings.ToUpper(hex) + "&dn=x"); got != hex {
		t.Fatalf("hex: %q", got)
	}
	// Base32 form of 20 bytes of 0xab.
	if got := MagnetHash("magnet:?xt=urn:btih:VOV2XK5LVOV2XK5LVOV2XK5LVOV2XK5L"); got != hex {
		t.Fatalf("base32: %q", got)
	}
	if MagnetHash("https://example.com") != "" || MagnetHash("magnet:?xt=urn:btih:zz") != "" {
		t.Fatal("bad input gave a hash")
	}
}

func TestTorboxTransfer(t *testing.T) {
	hash := strings.Repeat("cd", 20)
	listed := false
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "Bearer TOK" {
			w.WriteHeader(401)
			return
		}
		switch {
		case r.URL.Path == "/v1/api/torrents/createtorrent":
			if r.FormValue("allow_zip") != "false" {
				t.Error("zip not disabled")
			}
			fmt.Fprintf(w, `{"success":true,"data":{"queued_id":9,"hash":"%s"}}`, hash)
		case r.URL.Path == "/v1/api/torrents/mylist" && r.URL.Query().Get("id") == "":
			listed = true
			fmt.Fprintf(w, `{"success":true,"data":[{"id":77,"hash":"%s","name":"Album","download_state":"downloading","progress":0.3}]}`, hash)
		case r.URL.Path == "/v1/api/torrents/mylist":
			fmt.Fprint(w, `{"success":true,"data":{"id":77,"name":"Album","download_state":"cached","download_finished":true,"download_present":true,"files":[{"id":0,"name":"Album/01.flac","size":10}]}}`)
		case r.URL.Path == "/v1/api/torrents/requestdl":
			if r.URL.Query().Get("torrent_id") != "77" || r.URL.Query().Get("file_id") != "0" {
				t.Errorf("requestdl %v", r.URL.Query())
			}
			fmt.Fprint(w, `{"success":true,"data":"https://cdn.example/01.flac"}`)
		default:
			t.Errorf("unexpected %s", r.URL)
		}
	}))
	defer srv.Close()
	tb := &Torbox{BaseURL: srv.URL, HTTP: srv.Client()}
	c := &Credentials{Token: "TOK"}
	ctx := context.Background()

	id, err := tb.AddMagnet(ctx, c, "magnet:?xt=urn:btih:"+hash)
	if err != nil || id != "hash:"+hash {
		t.Fatalf("add: %q %v", id, err)
	}
	tr, err := tb.Transfer(ctx, c, id)
	if err != nil || !listed || tr.ID != "77" || tr.Ready || tr.Progress != 0.3 {
		t.Fatalf("queued transfer: %+v %v", tr, err)
	}
	tr, err = tb.Transfer(ctx, c, tr.ID)
	if err != nil || !tr.Ready || len(tr.Files) != 1 || tr.Files[0].Path != "Album/01.flac" {
		t.Fatalf("ready transfer: %+v %v", tr, err)
	}
	u, err := tb.FileURL(ctx, c, tr, tr.Files[0])
	if err != nil || u != "https://cdn.example/01.flac" {
		t.Fatalf("file url: %q %v", u, err)
	}
}

func TestRealDebridTransferSelectsMusic(t *testing.T) {
	state := "waiting_files_selection"
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/rest/1.0/torrents/addMagnet":
			w.WriteHeader(201)
			fmt.Fprint(w, `{"id":"RD1"}`)
		case "/rest/1.0/torrents/info/RD1":
			sel := 0
			if state == "downloaded" {
				sel = 1
			}
			fmt.Fprintf(w, `{"id":"RD1","filename":"Album","status":"%s","progress":100,
				"links":["https://real-debrid.com/d/A","https://real-debrid.com/d/B"],
				"files":[{"id":1,"path":"/Album/01.flac","bytes":10,"selected":%d},
				         {"id":2,"path":"/Album/sample.mkv","bytes":99,"selected":0},
				         {"id":3,"path":"/Album/cover.jpg","bytes":2,"selected":%d}]}`, state, sel, sel)
		case "/rest/1.0/torrents/selectFiles/RD1":
			if r.FormValue("files") != "1,3" {
				t.Errorf("selected %q", r.FormValue("files"))
			}
			state = "downloaded"
			w.WriteHeader(204)
		case "/rest/1.0/unrestrict/link":
			fmt.Fprintf(w, `{"download":"https://cdn.rd/%s"}`, strings.TrimPrefix(r.FormValue("link"), "https://real-debrid.com/d/"))
		default:
			w.WriteHeader(404)
		}
	}))
	defer srv.Close()
	rd := &RealDebrid{BaseURL: srv.URL, HTTP: srv.Client()}
	c := &Credentials{Token: "TOK"}
	ctx := context.Background()

	id, err := rd.AddMagnet(ctx, c, "magnet:?xt=urn:btih:x")
	if err != nil || id != "RD1" {
		t.Fatalf("add %q %v", id, err)
	}
	if tr, err := rd.Transfer(ctx, c, id); err != nil || tr.Ready {
		t.Fatalf("selection step: %+v %v", tr, err)
	}
	tr, err := rd.Transfer(ctx, c, id)
	if err != nil || !tr.Ready || len(tr.Files) != 2 {
		t.Fatalf("ready: %+v %v", tr, err)
	}
	u, err := rd.FileURL(ctx, c, tr, tr.Files[1])
	if err != nil || u != "https://cdn.rd/B" {
		t.Fatalf("cover link: %q %v", u, err)
	}
	if _, err := rd.Transfer(ctx, c, "nope"); err != ErrNotFound {
		t.Fatalf("missing: %v", err)
	}
}
