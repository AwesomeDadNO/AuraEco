package web

import (
	"encoding/json"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

func TestUploadIntoTheLibraryOnly(t *testing.T) {
	s, _ := securityServer(t)
	music, films, outside := t.TempDir(), t.TempDir(), t.TempDir()
	_, _ = s.store.Update(func(c *config.Config) error {
		c.AMC.Enabled, c.AMC.MusicDir = true, music
		c.MediaManager.Enabled = true
		c.MediaManager.Folders = []config.MediaFolder{{Path: films, Kind: "movies"}}
		return nil
	})
	// A link inside the music folder that points outside it.
	if err := os.Symlink(outside, filepath.Join(music, "escape")); err != nil {
		t.Fatal(err)
	}
	mux := http.NewServeMux()
	mux.Handle("GET /api/v1/admin/upload", s.requireAdmin(s.getUploadTargets))
	mux.Handle("PUT /api/v1/admin/upload", s.requireAdmin(s.uploadFile))
	h := securityHeaders(mux)
	put := func(target, dir, name, body string, extra ...string) (int, string) {
		q := url.Values{"target": {target}, "dir": {dir}, "name": {name}}
		for i := 0; i+1 < len(extra); i += 2 {
			q.Set(extra[i], extra[i+1])
		}
		w := send(h, "PUT", "/api/v1/admin/upload?"+q.Encode(), "127.0.0.1:1", "localhost:8989", body, "Content-Type", "application/octet-stream")
		return w.Code, w.Body.String()
	}

	w := send(h, "GET", "/api/v1/admin/upload", "127.0.0.1:1", "localhost:8989", "")
	var got struct{ Targets []uploadTarget }
	_ = json.Unmarshal(w.Body.Bytes(), &got)
	if len(got.Targets) != 2 || got.Targets[0].ID != "music" || got.Targets[1].Kind != "movies" {
		t.Fatalf("targets: %s", w.Body)
	}
	if w := send(h, "PUT", "/api/v1/admin/upload?target=music&name=a.flac", "192.168.1.9:1", "core:8989", "x"); w.Code != 401 {
		t.Fatalf("uploads are the admin's only: %d", w.Code)
	}

	if code, out := put("music", "Artist/Album", "01 Song.flac", "fLaC data"); code != 200 {
		t.Fatalf("upload: %d %s", code, out)
	}
	if b, _ := os.ReadFile(filepath.Join(music, "Artist", "Album", "01 Song.flac")); string(b) != "fLaC data" {
		t.Fatal("the file is not where it should be")
	}
	if code, _ := put("music", "Artist/Album", "01 Song.flac", "again"); code != 409 {
		t.Fatalf("overwrote without asking: %d", code)
	}
	if code, _ := put("music", "Artist/Album", "01 Song.flac", "new", "replace", "1"); code != 200 {
		t.Fatal("replace was refused")
	}
	if code, _ := put("media-0", "Film (2020)", "Film (2020).mkv", "video"); code != 200 {
		t.Fatal("a film upload was refused")
	}
	for _, c := range []struct{ target, dir, name string }{
		{"music", "", "../evil.flac"},
		{"music", "..", "evil.flac"},
		{"music", "a/../../b", "evil.flac"},
		{"music", "escape", "evil.flac"},
		{"music", "", ".hidden.flac"},
		{"music", "", "run.sh"},
		{"media-0", "", "song.flac"},
		{"media-9", "", "film.mkv"},
		{"", "", "film.mkv"},
	} {
		if code, out := put(c.target, c.dir, c.name, "x"); code == 200 {
			t.Errorf("%+v was accepted: %s", c, out)
		}
	}
	if entries, _ := os.ReadDir(outside); len(entries) != 0 {
		t.Fatal("a file landed outside the library")
	}
	leftovers, _ := filepath.Glob(filepath.Join(music, "*", "*", ".aura-upload-*"))
	if len(leftovers) != 0 {
		t.Fatalf("temporary files left: %v", leftovers)
	}
}
