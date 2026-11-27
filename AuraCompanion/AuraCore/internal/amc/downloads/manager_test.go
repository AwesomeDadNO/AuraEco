package downloads

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/debrid"
)

// fakeDL is a debrid.Downloader whose transfer is ready after `polls` polls.
type fakeDL struct {
	debrid.Torbox // for the Provider methods
	base          string
	polls         int32
	seen          atomic.Int32
	fail          bool
	mu            sync.Mutex
	added         []string
}

func (*fakeDL) ID() string   { return "fake" }
func (*fakeDL) Name() string { return "Fake" }
func (f *fakeDL) AddMagnet(_ context.Context, _ *debrid.Credentials, m string) (string, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.added = append(f.added, m)
	return "42", nil
}
func (f *fakeDL) Transfer(_ context.Context, _ *debrid.Credentials, id string) (*debrid.Transfer, error) {
	if id != "42" {
		return nil, debrid.ErrNotFound
	}
	if f.fail {
		return &debrid.Transfer{ID: id, Failed: true, Status: "error"}, nil
	}
	if f.seen.Add(1) < f.polls {
		return &debrid.Transfer{ID: id, Status: "downloading", Progress: .5}, nil
	}
	return &debrid.Transfer{ID: id, Name: "Artist - Album (2020) [FLAC]", Ready: true, Progress: 1, Files: []debrid.RemoteFile{
		{ID: "1", Path: "Artist - Album (2020) [FLAC]/01 - One.flac", Size: 5},
		{ID: "2", Path: "Artist - Album (2020) [FLAC]/CD2/../../../escape.flac", Size: 6},
		{ID: "3", Path: "Artist - Album (2020) [FLAC]/cover.jpg", Size: 3},
		{ID: "4", Path: "Artist - Album (2020) [FLAC]/sample.nfo", Size: 9},
	}}, nil
}
func (f *fakeDL) FileURL(_ context.Context, _ *debrid.Credentials, _ *debrid.Transfer, rf debrid.RemoteFile) (string, error) {
	return f.base + "/f/" + rf.ID, nil
}

func newTest(t *testing.T, dl *fakeDL) (*Manager, string, chan Job) {
	files := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Write([]byte(map[string]string{"/f/1": "audio", "/f/2": "escape", "/f/3": "jpg", "/f/4": "nfo-file"}[r.URL.Path]))
	}))
	t.Cleanup(files.Close)
	dl.base = files.URL
	root := t.TempDir()
	done := make(chan Job, 4)
	m := New(Options{
		Path:        filepath.Join(t.TempDir(), "downloads.json"),
		DownloadDir: func() string { return root },
		Service: func(context.Context, string) (debrid.Downloader, *debrid.Credentials, error) {
			return dl, &debrid.Credentials{Token: "T"}, nil
		},
		Resolve: func(_ context.Context, j Job) (Job, error) {
			if j.Album == "missing" {
				return j, errors.New("fant ingen kilde")
			}
			j.Magnet = "magnet:?xt=urn:btih:" + strings.Repeat("ab", 20)
			j.Title = "Resolved title"
			return j, nil
		},
		OnDone:       func(j Job) { done <- j },
		PollInterval: 5 * time.Millisecond,
	})
	ctx, cancel := context.WithCancel(context.Background())
	t.Cleanup(cancel)
	go m.Run(ctx)
	return m, root, done
}

func waitState(t *testing.T, m *Manager, id string, want State) Job {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		if j, _ := m.Get(id); j.State == want {
			return j
		}
		time.Sleep(5 * time.Millisecond)
	}
	j, _ := m.Get(id)
	t.Fatalf("job %s: state %s (%s), want %s", id, j.State, j.Error, want)
	return j
}

func TestDownloadCompletes(t *testing.T) {
	dl := &fakeDL{polls: 3}
	m, root, done := newTest(t, dl)

	j, existing := m.Add(Job{Artist: "Artist", Album: "Album", ReleaseID: "rg", RequestedBy: "phone"})
	if existing || j.State != Queued || j.Title != "Artist – Album" {
		t.Fatalf("add: %+v %v", j, existing)
	}
	if again, existing := m.Add(Job{ReleaseID: "rg"}); !existing || again.ID != j.ID {
		t.Fatal("same release queued twice")
	}

	<-done
	j = waitState(t, m, j.ID, Done)
	if j.Folder != "Artist - Album (2020) [FLAC]" || j.Files != 3 || j.FilesDone != 3 || j.Title != "Resolved title" || j.Service != "fake" {
		t.Fatalf("job %+v", j)
	}
	dir := filepath.Join(root, j.Folder)
	if b, _ := os.ReadFile(filepath.Join(dir, "01 - One.flac")); string(b) != "audio" {
		t.Fatalf("track: %q", b)
	}
	if _, err := os.Stat(filepath.Join(dir, "cover.jpg")); err != nil {
		t.Fatal("cover missing")
	}
	if _, err := os.Stat(filepath.Join(dir, "sample.nfo")); err == nil {
		t.Fatal("unwanted file downloaded")
	}
	// "../" parts are dropped, so the file stays inside the job folder.
	if _, err := os.Stat(filepath.Join(root, "..", "escape.flac")); err == nil {
		t.Fatal("file escaped the download folder")
	}
	if _, err := os.Stat(filepath.Join(dir, "CD2", "escape.flac")); err != nil {
		t.Fatalf("sanitised file missing: %v", err)
	}
	if m.ActiveBy("phone") != 0 {
		t.Fatal("still active")
	}

	// The queue survives a restart.
	m2 := New(Options{Path: m.opt.Path})
	if got, ok := m2.Get(j.ID); !ok || got.State != Done {
		t.Fatalf("reloaded: %+v", got)
	}
}

func TestDownloadFailsAndRetries(t *testing.T) {
	dl := &fakeDL{polls: 1, fail: true}
	m, _, done := newTest(t, dl)
	j, _ := m.Add(Job{Album: "missing"})
	j = waitState(t, m, j.ID, Failed)
	if !strings.Contains(j.Error, "fant ingen kilde") {
		t.Fatalf("error %q", j.Error)
	}

	j, _ = m.Add(Job{Magnet: "magnet:?xt=urn:btih:" + strings.Repeat("cd", 20)})
	j = waitState(t, m, j.ID, Failed)
	if !strings.Contains(j.Error, "Fake klarte ikke") {
		t.Fatalf("error %q", j.Error)
	}
	dl.fail = false
	m.Retry(j.ID)
	<-done
	waitState(t, m, j.ID, Done)
}

func TestCancel(t *testing.T) {
	dl := &fakeDL{polls: 1 << 30}
	m, _, _ := newTest(t, dl)
	j, _ := m.Add(Job{Magnet: "magnet:?xt=urn:btih:" + strings.Repeat("ef", 20), RequestedBy: "tv"})
	waitState(t, m, j.ID, Remote)
	if m.Remove(j.ID) {
		t.Fatal("removed an active job")
	}
	m.Cancel(j.ID)
	waitState(t, m, j.ID, Cancelled)
	if !m.Remove(j.ID) {
		t.Fatal("could not remove cancelled job")
	}
}

func TestSafeName(t *testing.T) {
	for in, want := range map[string]string{
		"..":                   "",
		" . ":                  "",
		"AC/DC: Back in Black": "AC_DC_ Back in Black",
		"tab\tname.":           "tabname",
		"Björk":                "Björk",
	} {
		if got := SafeName(in); got != want {
			t.Errorf("%q: %q, want %q", in, got, want)
		}
	}
	if got := SafeName(strings.Repeat("ø", 100)); len(got) > 150 || !strings.HasPrefix(got, "øø") {
		t.Errorf("long name: %d bytes", len(got))
	}
}
