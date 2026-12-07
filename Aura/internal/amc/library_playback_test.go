package amc

import (
	"context"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/library"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/signurl"
)

func TestLocalLibraryPlaybackSupportsSignedRanges(t *testing.T) {
	root := t.TempDir()
	if err := os.WriteFile(filepath.Join(root, "Track.flac"), []byte("0123456789"), 0600); err != nil {
		t.Fatal(err)
	}
	store, err := config.Open(filepath.Join(t.TempDir(), "core.json"))
	if err != nil {
		t.Fatal(err)
	}
	_, err = store.Update(func(c *config.Config) error {
		c.Devices = map[string]config.Device{"amp": {ID: "amp", TokenHash: auth.HashToken("token"), CanStream: true}}
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	service := New(store, t.TempDir(), "test")
	service.Library = library.New(func() []string { return []string{root} }, t.TempDir())
	if err := service.Library.Scan(context.Background()); err != nil {
		t.Fatal(err)
	}
	tracks := service.Library.Index().Tracks()
	if len(tracks) != 1 {
		t.Fatalf("found %d tracks, want 1", len(tracks))
	}
	mux := http.NewServeMux()
	reject := func(http.HandlerFunc) http.Handler {
		return http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(http.StatusUnauthorized) })
	}
	service.registerLibraryRoutes(mux, reject, reject)
	path := "/api/library/stream/" + tracks[0].ID
	signed := signurl.For(store, "amp").URL(path)
	for _, tc := range []struct {
		method, path, byteRange, body, contentRange string
		code                                        int
	}{
		{http.MethodGet, path, "", "", "", 401},
		{http.MethodHead, signed, "", "", "", 200},
		{http.MethodGet, signed, "bytes=4-7", "4567", "bytes 4-7/10", 206},
		{http.MethodGet, signed, "bytes=8-", "89", "bytes 8-9/10", 206},
	} {
		req := httptest.NewRequest(tc.method, tc.path, nil)
		req.Header.Set("Range", tc.byteRange)
		got := httptest.NewRecorder()
		mux.ServeHTTP(got, req)
		if got.Code != tc.code || got.Body.String() != tc.body || got.Header().Get("Content-Range") != tc.contentRange {
			t.Errorf("%s %q returned %d %q %q", tc.method, tc.byteRange, got.Code, got.Body.String(), got.Header().Get("Content-Range"))
		}
	}
}
