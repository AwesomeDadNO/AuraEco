package metadata

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

// Trimmed from a real MusicBrainz reply for "Kanye West Donda".
const donda = `{"count":1,"release-groups":[{"id":"7f4792fe-b563-4554-849a-95a89be71f84","title":"Donda","first-release-date":"2021-08-29","primary-type":"Album","artist-credit":[{"name":"Kanye West","artist":{"id":"x","name":"Ye"}}]}]}`

func TestSearchAlbums(t *testing.T) {
	var ua, query string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		ua, query = r.UserAgent(), r.URL.Query().Get("query")
		if r.URL.Path != "/release-group/" || r.URL.Query().Get("fmt") != "json" {
			t.Errorf("unexpected %s", r.URL)
		}
		fmt.Fprint(w, donda)
	}))
	defer srv.Close()

	m := NewMusicBrainz("me@example.com", true)
	m.BaseURL = srv.URL
	got, err := m.SearchAlbums(context.Background(), " Kanye West Donda ", 5)
	if err != nil {
		t.Fatal(err)
	}
	if query != "Kanye West Donda" || !strings.Contains(ua, "( me@example.com )") {
		t.Fatalf("query=%q ua=%q", query, ua)
	}
	want := Album{ID: "7f4792fe-b563-4554-849a-95a89be71f84", Title: "Donda", Artist: "Kanye West", Year: "2021", Type: "Album",
		CoverURL: "https://coverartarchive.org/release-group/7f4792fe-b563-4554-849a-95a89be71f84/front-250"}
	if len(got) != 1 || got[0] != want {
		t.Fatalf("got %+v", got)
	}

	m.CoverBaseURL = ""
	got, _ = m.SearchAlbums(context.Background(), "x", 5)
	if got[0].CoverURL != "" {
		t.Fatal("cover URL set with covers disabled")
	}
}

func TestRateLimit(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, `{"release-groups":[]}`)
	}))
	defer srv.Close()
	m := NewMusicBrainz("", false)
	m.BaseURL = srv.URL
	start := time.Now()
	for _, q := range []string{"x", "y"} {
		if _, err := m.SearchAlbums(context.Background(), q, 1); err != nil {
			t.Fatal(err)
		}
	}
	if time.Since(start) < time.Second {
		t.Fatal("second request was not delayed")
	}
	// The same search again comes from the cache, without waiting.
	start = time.Now()
	if _, err := m.SearchAlbums(context.Background(), "x", 1); err != nil || time.Since(start) > 100*time.Millisecond {
		t.Fatalf("cached search: %v after %s", err, time.Since(start))
	}
}

func TestAbandonedWaitsDoNotQueue(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, `{"release-groups":[]}`)
	}))
	defer srv.Close()
	m := NewMusicBrainz("", false)
	m.BaseURL = srv.URL
	m.SearchAlbums(context.Background(), "first", 1)
	// Ten searches given up while waiting (an app typing fast)...
	for i := 0; i < 10; i++ {
		ctx, cancel := context.WithTimeout(context.Background(), 20*time.Millisecond)
		m.SearchAlbums(ctx, fmt.Sprint("typing", i), 1)
		cancel()
	}
	// ...must not push the next one back by ten seconds.
	start := time.Now()
	if _, err := m.SearchAlbums(context.Background(), "final", 1); err != nil || time.Since(start) > 1500*time.Millisecond {
		t.Fatalf("final search: %v after %s", err, time.Since(start))
	}
}

func TestHTTPError(t *testing.T) {
	calls := 0
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls++
		w.WriteHeader(503)
	}))
	defer srv.Close()
	m := NewMusicBrainz("", false)
	m.BaseURL = srv.URL
	if _, err := m.SearchAlbums(context.Background(), "x", 1); err == nil || !strings.Contains(err.Error(), "503") || calls != 3 {
		t.Fatalf("err = %v, calls = %d", err, calls)
	}
}

func TestRetriesOnce503(t *testing.T) {
	calls := 0
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if calls++; calls == 1 {
			w.WriteHeader(503)
			return
		}
		fmt.Fprint(w, donda)
	}))
	defer srv.Close()
	m := NewMusicBrainz("", false)
	m.BaseURL = srv.URL
	got, err := m.SearchAlbums(context.Background(), "x", 1)
	if err != nil || len(got) != 1 || calls != 2 {
		t.Fatalf("got %v err %v calls %d", got, err, calls)
	}
}
