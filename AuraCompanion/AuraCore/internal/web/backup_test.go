package web

import (
	"bytes"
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
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/backup"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/core"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/database"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/guard"
)

func backupServer(t *testing.T, setup bool) (*Server, *http.ServeMux, string) {
	t.Helper()
	dir := t.TempDir()
	g, err := guard.Open(dir)
	if err != nil {
		t.Fatal(err)
	}
	store, err := config.OpenSealed(filepath.Join(dir, "config.json"), g.Vault())
	if err != nil {
		t.Fatal(err)
	}
	_, _ = store.Update(func(c *config.Config) error {
		c.SetupComplete = setup
		c.ServerName = "Test"
		c.ServerID = "core-" + filepath.Base(dir)
		return nil
	})
	db, err := database.Open(filepath.Join(dir, "auracore.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { db.Close() })
	s := &Server{store: store, db: db, devices: auth.NewDeviceManager(store), sessions: auth.NewSessions(time.Hour), guard: g}
	mux := http.NewServeMux()
	s.registerBackupRoutes(mux)
	return s, mux, dir
}

func call(mux *http.ServeMux, method, path string, body []byte, hdr ...string) *httptest.ResponseRecorder {
	r := httptest.NewRequest(method, path, bytes.NewReader(body))
	for i := 0; i+1 < len(hdr); i += 2 {
		r.Header.Set(hdr[i], hdr[i+1])
	}
	w := httptest.NewRecorder()
	mux.ServeHTTP(w, r) // httptest requests come from 192.0.2.1: not local, so admin routes need a session
	return w
}

func TestBackupMoveToNewServer(t *testing.T) {
	// The old machine: a profile, a paired device, a media folder.
	old, oldMux, oldDir := backupServer(t, true)
	cookie := func() string { tok := old.sessions.Create(); return "auracore_session=" + tok }
	_ = old.db.SaveUserProfile(context.Background(), database.UserProfile{ProfileID: "p_emma", Name: "Emma", AgeGroup: "kids"})
	media := filepath.Join(oldDir, "Filmer")
	_ = os.MkdirAll(media, 0o755)
	_ = os.MkdirAll(filepath.Join(oldDir, "matter"), 0o700)
	_ = os.WriteFile(filepath.Join(oldDir, "matter", "fabric.json"), []byte("paired"), 0o600)
	_, _ = old.store.Update(func(c *config.Config) error {
		c.Devices = map[string]config.Device{"tv-1": {ID: "tv-1", Name: "Stue", TokenHash: "abc"}}
		c.MediaManager.Folders = []config.MediaFolder{{Path: media, Kind: "movies"}}
		c.Energy.TibberToken = "tibber-secret" // encrypted on disk by AuraGuard
		return nil
	})
	oldLog, _ := core.NewLog(old.db.SQL(), 0)
	_ = oldLog.Encrypt(old.guard.Vault())
	_, _ = oldLog.Emit(core.Event{Source: "media", Kind: "media.play", Data: map[string]any{"title": "Kept"}})

	if w := call(oldMux, "POST", "/api/v1/backup/download", []byte(`{"password":"hemmelig passord"}`)); w.Code != http.StatusUnauthorized {
		t.Fatalf("download without login: %d", w.Code)
	}
	w := call(oldMux, "POST", "/api/v1/backup/download", []byte(`{"password":"hemmelig passord"}`), "Cookie", cookie())
	if w.Code != 200 || !strings.Contains(w.Header().Get("Content-Disposition"), ".aurabackup") {
		t.Fatalf("download: %d %s", w.Code, w.Body)
	}
	file := w.Body.Bytes()

	// The new machine, before setup: restore without an admin account.
	nw, newMux, newDir := backupServer(t, false)
	if w := call(newMux, "POST", "/api/v1/restore/inspect", file, "X-Backup-Password", "feil passord!"); w.Code != http.StatusBadRequest {
		t.Fatalf("wrong password: %d", w.Code)
	}
	w = call(newMux, "POST", "/api/v1/restore/inspect", file, "X-Backup-Password", "hemmelig passord")
	var info struct {
		Manifest backup.Manifest `json:"manifest"`
		Paths    []pathRef       `json:"paths"`
	}
	if err := json.Unmarshal(w.Body.Bytes(), &info); err != nil || w.Code != 200 {
		t.Fatalf("inspect: %d %s", w.Code, w.Body)
	}
	if info.Manifest.Devices != 1 || info.Manifest.Profiles != 1 || len(info.Paths) != 1 || info.Paths[0].Path != media {
		t.Fatalf("inspect: %+v", info)
	}
	newMedia := filepath.Join(newDir, "Media")
	body, _ := json.Marshal(map[string]any{"password": "hemmelig passord", "paths": map[string]string{info.Paths[0].Key: newMedia}})
	if w := call(newMux, "POST", "/api/v1/restore/apply", body); w.Code != 200 {
		t.Fatalf("apply: %d %s", w.Code, w.Body)
	}
	nw.db.Close() // AuraCore restarts here
	if ok, err := backup.ApplyPending(newDir); !ok || err != nil {
		t.Fatalf("pending: %v %v", ok, err)
	}
	// The new machine starts with AuraGuard's key from the backup, so what the old one encrypted opens.
	g, err := guard.Open(newDir)
	if err != nil {
		t.Fatal(err)
	}
	store, err := config.OpenSealed(filepath.Join(newDir, "config.json"), g.Vault())
	if err != nil {
		t.Fatal(err)
	}
	c := store.Get()
	if c.Energy.TibberToken != "tibber-secret" {
		t.Fatalf("restored secret: %q", c.Energy.TibberToken)
	}
	if c.ServerID != old.store.Get().ServerID || !c.SetupComplete || c.Devices["tv-1"].Name != "Stue" || c.MediaManager.Folders[0].Path != newMedia {
		t.Fatalf("restored settings: %+v", c)
	}
	db, err := database.Open(filepath.Join(newDir, "auracore.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if p, _ := db.GetUserProfiles(context.Background()); len(p) != 1 || p[0].Name != "Emma" {
		t.Fatalf("profiles: %+v", p)
	}
	newLog, _ := core.NewLog(db.SQL(), 0)
	_ = newLog.Encrypt(g.Vault())
	if ev, _ := newLog.Query(context.Background(), core.Filter{}); len(ev) != 1 || ev[0].Data["title"] != "Kept" {
		t.Fatalf("restored event log: %+v", ev)
	}
	if b, _ := os.ReadFile(filepath.Join(newDir, "matter", "fabric.json")); string(b) != "paired" {
		t.Fatal("Matter pairings were not restored")
	}
	// After setup, restore needs the admin.
	if w := call(newMux, "POST", "/api/v1/restore/inspect", file); w.Code != 400 && w.Code != 401 {
		t.Fatalf("restore after setup: %d", w.Code)
	}
}

func TestNightlyBackupKeepsNewest(t *testing.T) {
	s, mux, dir := backupServer(t, true)
	tok := s.sessions.Create()
	ck := "auracore_session=" + tok
	if w := call(mux, "POST", "/api/v1/backup/now", nil, "Cookie", ck); w.Code != http.StatusBadRequest {
		t.Fatalf("backup without password: %d", w.Code)
	}
	bdir := filepath.Join(dir, "b")
	body, _ := json.Marshal(map[string]any{"password": "et godt passord", "keep": 2, "auto": true, "dir": bdir})
	if w := call(mux, "PUT", "/api/v1/backup", body, "Cookie", ck); w.Code != 200 {
		t.Fatalf("put: %d %s", w.Code, w.Body)
	}
	for i, stamp := range []string{"2026-01-01-0300", "2026-01-02-0300", "2026-01-03-0300"} {
		p := filepath.Join(bdir, "AuraCore-Test-"+stamp+".aurabackup")
		_ = os.WriteFile(p, []byte("old"), 0o600)
		at := time.Date(2026, 1, 1+i, 3, 0, 0, 0, time.UTC)
		_ = os.Chtimes(p, at, at)
	}
	_ = os.WriteFile(filepath.Join(bdir, "my-notes.txt"), []byte("not ours"), 0o600)
	if w := call(mux, "POST", "/api/v1/backup/now", nil, "Cookie", ck); w.Code != 200 {
		t.Fatalf("now: %d %s", w.Code, w.Body)
	}
	files := s.backupFiles(bdir)
	if len(files) != 2 || strings.Contains(files[1].Name, "2026-01-01") || strings.Contains(files[1].Name, "2026-01-02") {
		t.Fatalf("kept: %+v", files)
	}
	if _, err := os.Stat(filepath.Join(bdir, "my-notes.txt")); err != nil {
		t.Fatal("removed a file that is not a backup")
	}
	data, _ := os.ReadFile(filepath.Join(bdir, files[0].Name))
	if _, err := backup.Open(data, "et godt passord"); err != nil {
		t.Fatalf("the nightly backup does not open with the password: %v", err)
	}
}
