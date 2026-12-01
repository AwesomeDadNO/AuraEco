package web

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/media"
)

func TestMediaAPI(t *testing.T) {
	lib, data := t.TempDir(), t.TempDir()
	movie := filepath.Join(lib, "Heat (1995)", "Heat (1995).mp4")
	_ = os.MkdirAll(filepath.Dir(movie), 0o755)
	_ = os.WriteFile(movie, []byte("0123456789abcdefghij"), 0o644)
	_ = os.WriteFile(filepath.Join(lib, "Heat (1995)", "Heat (1995).no.srt"), []byte("1\n00:00:01,000 --> 00:00:02,000\nP\xe5 tide\n"), 0o644)

	store, err := config.Open(filepath.Join(data, "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	s := &Server{store: store, devices: auth.NewDeviceManager(store), sessions: auth.NewSessions(time.Hour), media: media.New(store, data)}
	mux := http.NewServeMux()
	s.registerMediaRoutes(mux)
	code, _ := s.devices.NewCode("admin")
	token, _, err := s.devices.ClaimCode(code.Code, "tv-1", "Stue", "TV")
	if err != nil {
		t.Fatal(err)
	}

	do := func(method, path, tok string, body string, hdr ...string) *httptest.ResponseRecorder {
		r := httptest.NewRequest(method, path, strings.NewReader(body))
		r.RemoteAddr, r.Host = "192.168.1.20:5000", "auracore.lan"
		if tok != "" {
			r.Header.Set("Authorization", "Bearer "+tok)
		}
		for i := 0; i+1 < len(hdr); i += 2 {
			r.Header.Set(hdr[i], hdr[i+1])
		}
		w := httptest.NewRecorder()
		mux.ServeHTTP(w, r)
		return w
	}

	if w := do("GET", "/api/v1/media/movies", "", ""); w.Code != http.StatusUnauthorized {
		t.Fatalf("without a token: %d", w.Code)
	}
	if w := do("GET", "/api/v1/media/movies", token, ""); w.Code != http.StatusServiceUnavailable {
		t.Fatalf("turned off: %d", w.Code)
	}
	_, _ = store.Update(func(c *config.Config) error {
		c.MediaManager = config.MediaManager{Enabled: true, Folders: []config.MediaFolder{{Path: lib, Kind: "auto"}}}
		return nil
	})
	if err := s.media.Scan(context.Background()); err != nil {
		t.Fatal(err)
	}

	w := do("GET", "/api/v1/media/movies", token, "")
	var list struct {
		Items []movieView `json:"items"`
		Total int         `json:"total"`
	}
	if err := json.Unmarshal(w.Body.Bytes(), &list); err != nil || list.Total != 1 || list.Items[0].Title != "Heat" {
		t.Fatalf("movies: %d %s", w.Code, w.Body)
	}
	w = do("GET", "/api/v1/media/movies/"+list.Items[0].ID, token, "")
	var mv movieView
	_ = json.Unmarshal(w.Body.Bytes(), &mv)
	if len(mv.Files) != 1 || len(mv.Files[0].Subtitles) != 1 || mv.Files[0].Rel != "" || !strings.Contains(mv.Files[0].StreamURL, "&s=") {
		t.Fatalf("movie: %s", w.Body)
	}

	// The signed link plays without a token, with seeking; a tampered one does not.
	stream := mv.Files[0].StreamURL
	if w := do("GET", stream, "", "", "Range", "bytes=10-14"); w.Code != http.StatusPartialContent || w.Body.String() != "abcde" {
		t.Fatalf("range: %d %q", w.Code, w.Body)
	}
	if w := do("GET", strings.Replace(stream, "d=tv-1", "d=tv-2", 1), "", ""); w.Code != http.StatusUnauthorized {
		t.Fatalf("tampered link: %d", w.Code)
	}
	if w := do("GET", mv.Files[0].Subtitles[0].URL, "", ""); w.Code != 200 || !strings.Contains(w.Body.String(), "WEBVTT") || !strings.Contains(w.Body.String(), "På tide") {
		t.Fatalf("subtitle: %d %q", w.Code, w.Body)
	}
	// A signed link does not open the library lists.
	if w := do("GET", "/api/v1/media/movies?"+strings.SplitN(stream, "?", 2)[1], "", ""); w.Code != http.StatusUnauthorized {
		t.Fatalf("signed list: %d", w.Code)
	}
	// Admin routes need the admin.
	if w := do("GET", "/api/v1/media/tidy", token, ""); w.Code != http.StatusUnauthorized {
		t.Fatalf("device on admin route: %d", w.Code)
	}
	// A device without stream permission cannot play.
	_, _ = store.Update(func(c *config.Config) error {
		d := c.Devices["tv-1"]
		d.CanStream = false
		c.Devices["tv-1"] = d
		return nil
	})
	if w := do("GET", "/api/v1/media/stream/"+mv.Files[0].ID, token, ""); w.Code != http.StatusForbidden {
		t.Fatalf("no stream permission: %d", w.Code)
	}
}
