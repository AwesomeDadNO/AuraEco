package web

import (
	"bytes"
	"compress/gzip"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"path/filepath"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/config"
)

// BenchmarkSignedURLs signs what one 500-track page needs: a stream and a
// cover URL per track, with 10 paired devices in the config.
func BenchmarkSignedURLs(b *testing.B) {
	store, err := config.Open(filepath.Join(b.TempDir(), "config.json"))
	if err != nil {
		b.Fatal(err)
	}
	store.Update(func(c *config.Config) error {
		c.URLSecret = "0123456789abcdef0123456789abcdef"
		c.Devices = map[string]config.Device{}
		for i := 0; i < 10; i++ {
			id := fmt.Sprintf("dev%d", i)
			c.Devices[id] = config.Device{ID: id, Name: id}
		}
		return nil
	})
	s := New(store, nil, "x")
	g := newSigner(s.store.Get().URLSecret, "dev1", signedExpiry())
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		for j := 0; j < 1000; j++ {
			g.url("/api/library/stream/0123456789abcdef")
		}
	}
}

func TestJSONIsGzipped(t *testing.T) {
	h := newHarness(t)
	req, _ := http.NewRequest("GET", h.ts.URL+"/", nil)
	req.Header.Set("Accept-Encoding", "gzip")
	resp, err := http.DefaultTransport.RoundTrip(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.Header.Get("Content-Encoding") != "gzip" {
		t.Fatalf("admin page not gzipped: %v", resp.Header)
	}
	zr, err := gzip.NewReader(resp.Body)
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(zr)
	if !bytes.Equal(body, indexHTML) {
		t.Fatal("gzipped page differs")
	}

	// Without Accept-Encoding the answer is plain.
	req, _ = http.NewRequest("GET", h.ts.URL+"/api/state", nil)
	resp2, err := http.DefaultTransport.RoundTrip(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp2.Body.Close()
	if resp2.Header.Get("Content-Encoding") != "" {
		t.Fatal("gzipped without Accept-Encoding")
	}
	var out map[string]any
	if err := json.NewDecoder(resp2.Body).Decode(&out); err != nil {
		t.Fatal(err)
	}
}
