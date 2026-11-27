package indexer

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestSlskdStatusAndSearch(t *testing.T) {
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/api/v1/system/status":
			w.Header().Set("Content-Type", "application/json")
			_ = json.NewEncoder(w).Encode(map[string]any{"version": "0.18.0"})
		case "/api/v1/searches":
			w.Header().Set("Content-Type", "application/json")
			_ = json.NewEncoder(w).Encode(slskdSearchResp{ID: "search-123", IsComplete: false})
		case "/api/v1/searches/search-123/responses":
			w.Header().Set("Content-Type", "application/json")
			responses := []slskdResponse{
				{
					Username: "user1",
					Files: []slskdFile{
						{Filename: "music/track1.flac", Size: 30000000, BitRate: 1411, Extension: "flac"},
						{Filename: "music/track1.mp3", Size: 8000000, BitRate: 320, Extension: "mp3"},
					},
				},
			}
			_ = json.NewEncoder(w).Encode(responses)
		default:
			http.NotFound(w, r)
		}
	}))
	defer ts.Close()

	s := NewSlskd(ts.URL, "test-api-key")
	ver, err := s.Status(context.Background())
	if err != nil {
		t.Fatalf("Status error: %v", err)
	}
	if ver != "0.18.0" {
		t.Errorf("expected version 0.18.0, got %s", ver)
	}

	releases, err := s.Search(context.Background(), "test track", 10)
	if err != nil {
		t.Fatalf("Search error: %v", err)
	}
	if len(releases) != 2 {
		t.Fatalf("expected 2 releases, got %d", len(releases))
	}
	if releases[0].Format != "FLAC" {
		t.Errorf("expected top result to be FLAC, got %s", releases[0].Format)
	}
}
