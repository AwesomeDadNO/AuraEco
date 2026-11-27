package torbox

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

const testKey = "test-key"

func newTestClient(t *testing.T, h http.HandlerFunc) *Client {
	t.Helper()
	srv := httptest.NewServer(h)
	t.Cleanup(srv.Close)
	c, err := New(testKey, WithBaseURL(srv.URL))
	if err != nil {
		t.Fatal(err)
	}
	return c
}

func TestNewRejectsEmptyKey(t *testing.T) {
	if _, err := New("  "); err == nil {
		t.Fatal("expected error for empty key")
	}
}

func TestCreateTorrent(t *testing.T) {
	c := newTestClient(t, func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost || r.URL.Path != "/torrents/createtorrent" {
			t.Errorf("unexpected %s %s", r.Method, r.URL.Path)
		}
		if got := r.Header.Get("Authorization"); got != "Bearer "+testKey {
			t.Errorf("Authorization = %q", got)
		}
		if err := r.ParseMultipartForm(1 << 20); err != nil {
			t.Errorf("not multipart: %v", err)
		}
		if !strings.HasPrefix(r.FormValue("magnet"), "magnet:?") {
			t.Errorf("magnet = %q", r.FormValue("magnet"))
		}
		if r.FormValue("add_only_if_cached") != "true" {
			t.Errorf("add_only_if_cached not sent")
		}
		fmt.Fprint(w, `{"success":true,"error":null,"detail":"Found Cached Torrent.","data":{"torrent_id":42,"hash":"abc","auth_id":"x"}}`)
	})
	got, err := c.CreateTorrent(context.Background(), "magnet:?xt=urn:btih:abc", CreateOptions{OnlyIfCached: true})
	if err != nil {
		t.Fatal(err)
	}
	if got.TorrentID != 42 || got.Hash != "abc" {
		t.Fatalf("got %+v", got)
	}
}

func TestCreateTorrentRejectsNonMagnet(t *testing.T) {
	c, _ := New(testKey)
	if _, err := c.CreateTorrent(context.Background(), "http://example.com/x.torrent", CreateOptions{}); err == nil {
		t.Fatal("expected error")
	}
}

func TestAPIError(t *testing.T) {
	c := newTestClient(t, func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusForbidden)
		fmt.Fprint(w, `{"success":false,"error":"BAD_TOKEN","detail":"Invalid token.","data":null}`)
	})
	_, err := c.Me(context.Background())
	if !IsCode(err, "BAD_TOKEN") {
		t.Fatalf("err = %v", err)
	}
	var ae *APIError
	if !errors.As(err, &ae) || ae.Status != 403 || ae.Detail != "Invalid token." {
		t.Fatalf("ae = %+v", ae)
	}
}

func TestValidationErrorDetailArray(t *testing.T) {
	c := newTestClient(t, func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusUnprocessableEntity)
		fmt.Fprint(w, `{"detail":[{"loc":["query","id"],"msg":"bad","type":"int"}]}`)
	})
	_, err := c.GetTorrent(context.Background(), 1)
	var ae *APIError
	if !errors.As(err, &ae) || ae.Status != 422 || !strings.Contains(ae.Detail, "bad") {
		t.Fatalf("err = %v", err)
	}
}

func TestGetTorrentAcceptsObjectAndList(t *testing.T) {
	for name, data := range map[string]string{
		"object": `{"id":7,"name":"Album","download_state":"cached","download_finished":true,"download_present":true,"files":[{"id":0,"short_name":"01.flac","size":10,"mimetype":"audio/flac"}]}`,
		"list":   `[{"id":3},{"id":7,"name":"Album","download_finished":true,"download_present":true,"files":[{"id":0,"short_name":"01.flac"}]}]`,
	} {
		t.Run(name, func(t *testing.T) {
			c := newTestClient(t, func(w http.ResponseWriter, r *http.Request) {
				if r.URL.Query().Get("id") != "7" || r.URL.Query().Get("bypass_cache") != "true" {
					t.Errorf("query = %s", r.URL.RawQuery)
				}
				fmt.Fprintf(w, `{"success":true,"error":null,"detail":"","data":%s}`, data)
			})
			tr, err := c.GetTorrent(context.Background(), 7)
			if err != nil {
				t.Fatal(err)
			}
			if tr.ID != 7 || !tr.Ready() || len(tr.Files) != 1 || tr.Files[0].ShortName != "01.flac" {
				t.Fatalf("got %+v", tr)
			}
		})
	}
}

func TestGetTorrentNotFound(t *testing.T) {
	c := newTestClient(t, func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, `{"success":true,"error":null,"detail":"","data":[]}`)
	})
	if _, err := c.GetTorrent(context.Background(), 7); !IsCode(err, "ITEM_NOT_FOUND") {
		t.Fatalf("err = %v", err)
	}
}

func TestWaitUntilReadyPollsThroughTransientError(t *testing.T) {
	var calls atomic.Int32
	c := newTestClient(t, func(w http.ResponseWriter, r *http.Request) {
		switch calls.Add(1) {
		case 1:
			fmt.Fprint(w, `{"success":true,"data":{"id":7,"download_state":"downloading","progress":0.5}}`)
		case 2:
			w.WriteHeader(http.StatusInternalServerError)
			fmt.Fprint(w, `{"success":false,"error":"DATABASE_ERROR","detail":"oops"}`)
		default:
			fmt.Fprint(w, `{"success":true,"data":{"id":7,"download_state":"completed","progress":1,"download_finished":true,"download_present":true}}`)
		}
	})
	updates := 0
	tr, err := c.WaitUntilReady(context.Background(), 7, time.Second, func(*Torrent) { updates++ })
	if err != nil {
		t.Fatal(err)
	}
	if !tr.Ready() || calls.Load() != 3 || updates != 2 {
		t.Fatalf("ready=%v calls=%d updates=%d", tr.Ready(), calls.Load(), updates)
	}
}

func TestWaitUntilReadyStopsOnFailureAndAuth(t *testing.T) {
	c := newTestClient(t, func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, `{"success":true,"data":{"id":7,"download_state":"error"}}`)
	})
	if _, err := c.WaitUntilReady(context.Background(), 7, time.Second, nil); !errors.Is(err, ErrTorrentFailed) {
		t.Fatalf("err = %v", err)
	}

	c = newTestClient(t, func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusForbidden)
		fmt.Fprint(w, `{"success":false,"error":"BAD_TOKEN","detail":"no"}`)
	})
	if _, err := c.WaitUntilReady(context.Background(), 7, time.Second, nil); !IsCode(err, "BAD_TOKEN") {
		t.Fatalf("err = %v", err)
	}
}

func TestWaitUntilReadyHonoursContext(t *testing.T) {
	c := newTestClient(t, func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, `{"success":true,"data":{"id":7,"download_state":"downloading"}}`)
	})
	ctx, cancel := context.WithTimeout(context.Background(), 50*time.Millisecond)
	defer cancel()
	if _, err := c.WaitUntilReady(ctx, 7, time.Second, nil); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("err = %v", err)
	}
}

func TestDownloadLink(t *testing.T) {
	c := newTestClient(t, func(w http.ResponseWriter, r *http.Request) {
		q := r.URL.Query()
		if r.URL.Path != "/torrents/requestdl" || q.Get("token") != testKey || q.Get("torrent_id") != "7" || q.Get("file_id") != "2" {
			t.Errorf("unexpected %s?%s", r.URL.Path, r.URL.RawQuery)
		}
		fmt.Fprint(w, `{"success":true,"error":null,"detail":"ok","data":"https://cdn.example/file.flac"}`)
	})
	link, err := c.DownloadLink(context.Background(), 7, 2)
	if err != nil || link != "https://cdn.example/file.flac" {
		t.Fatalf("link=%q err=%v", link, err)
	}
}

func TestNetworkErrorDoesNotLeakKey(t *testing.T) {
	c, _ := New("secret-key", WithBaseURL("http://127.0.0.1:1"))
	_, err := c.DownloadLink(context.Background(), 1, 0)
	if err == nil || strings.Contains(err.Error(), "secret-key") {
		t.Fatalf("err = %v", err)
	}
}
