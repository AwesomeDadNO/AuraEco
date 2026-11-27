package web

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/cookiejar"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/debrid"
)

const setupCode = "1234-5678"

// fakeProvider is a debrid.Provider whose login completes after `approveAfter` polls.
type fakeProvider struct {
	polls        atomic.Int32
	approveAfter int32
	expire       bool
}

func (*fakeProvider) ID() string   { return "fake" }
func (*fakeProvider) Name() string { return "Fake" }
func (*fakeProvider) StartPin(context.Context) (*debrid.Pin, error) {
	return &debrid.Pin{UserCode: "ABCD", VerifyURL: "https://fake.example/link", ExpiresAt: time.Now().Add(time.Minute), Interval: 10 * time.Millisecond}, nil
}
func (f *fakeProvider) PollPin(context.Context, *debrid.Pin) (*debrid.Credentials, error) {
	if f.expire {
		return nil, debrid.ErrExpired
	}
	if f.polls.Add(1) < f.approveAfter {
		return nil, debrid.ErrPending
	}
	return &debrid.Credentials{Token: "TOKEN"}, nil
}
func (*fakeProvider) Refresh(context.Context, *debrid.Credentials) (bool, error) { return false, nil }
func (*fakeProvider) Account(_ context.Context, c *debrid.Credentials) (*debrid.Account, error) {
	if c.Token != "TOKEN" {
		return nil, fmt.Errorf("bad token")
	}
	return &debrid.Account{Name: "user@fake", Premium: true}, nil
}

type harness struct {
	t      *testing.T
	srv    *Server
	ts     *httptest.Server
	client *http.Client
	fake   *fakeProvider
}

func newHarness(t *testing.T) *harness {
	t.Helper()
	store, err := config.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	fake := &fakeProvider{approveAfter: 3}
	srv := New(store, []debrid.Provider{fake}, setupCode)
	ts := httptest.NewServer(srv.Handler())
	t.Cleanup(ts.Close)
	jar, _ := cookiejar.New(nil)
	return &harness{t: t, srv: srv, ts: ts, client: &http.Client{Jar: jar}, fake: fake}
}

func (h *harness) do(method, path string, body any) (int, map[string]any) {
	h.t.Helper()
	var req *http.Request
	if body != nil {
		b, _ := json.Marshal(body)
		req, _ = http.NewRequest(method, h.ts.URL+path, strings.NewReader(string(b)))
		req.Header.Set("Content-Type", "application/json")
	} else {
		req, _ = http.NewRequest(method, h.ts.URL+path, nil)
	}
	resp, err := h.client.Do(req)
	if err != nil {
		h.t.Fatal(err)
	}
	defer resp.Body.Close()
	var out map[string]any
	json.NewDecoder(resp.Body).Decode(&out)
	return resp.StatusCode, out
}

func (h *harness) setupAdmin() {
	h.t.Helper()
	code, out := h.do("POST", "/api/setup", map[string]string{"setup_code": setupCode, "username": "admin", "password": "hemmelig123"})
	if code != 200 {
		h.t.Fatalf("setup: %d %v", code, out)
	}
}

func TestSetupLoginLogout(t *testing.T) {
	h := newHarness(t)

	if _, st := h.do("GET", "/api/state", nil); st["setup_needed"] != true {
		t.Fatalf("state %v", st)
	}
	if code, _ := h.do("GET", "/api/settings", nil); code != 401 {
		t.Fatalf("settings before setup: %d", code)
	}

	// On the machine AMC runs on, no setup code is asked for.
	if _, st := h.do("GET", "/api/state", nil); st["setup_code_needed"] != false {
		t.Fatalf("local state asks for a code: %v", st)
	}
	code, out := h.do("POST", "/api/setup", map[string]string{"setup_code": "wrong", "username": "", "password": "short"})
	errs, _ := out["errors"].(map[string]any)
	if code != 400 || errs["setup_code"] != nil || errs["username"] == nil || errs["password"] == nil {
		t.Fatalf("bad local setup: %d %v", code, out)
	}
	// Through a proxy (or from another device) the code is required.
	req, _ := http.NewRequest("POST", h.ts.URL+"/api/setup", strings.NewReader(`{"setup_code":"wrong","username":"admin","password":"hemmelig123"}`))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("X-Forwarded-For", "192.168.1.50")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	var proxied map[string]any
	json.NewDecoder(resp.Body).Decode(&proxied)
	resp.Body.Close()
	if perrs, _ := proxied["errors"].(map[string]any); resp.StatusCode != 400 || perrs["setup_code"] == nil {
		t.Fatalf("proxied setup without code: %d %v", resp.StatusCode, proxied)
	}

	h.setupAdmin() // also logs in
	if _, st := h.do("GET", "/api/state", nil); st["logged_in"] != true || st["username"] != "admin" {
		t.Fatalf("state after setup %v", st)
	}
	// Only one admin.
	if code, _ := h.do("POST", "/api/setup", map[string]string{"setup_code": setupCode, "username": "x", "password": "hemmelig123"}); code != 409 {
		t.Fatalf("second setup: %d", code)
	}

	// Password hash stored, not the password.
	b, _ := os.ReadFile(h.srv.store.Path())
	if strings.Contains(string(b), "hemmelig123") {
		t.Fatal("plain password in config file")
	}

	h.do("POST", "/api/logout", map[string]string{})
	if code, _ := h.do("GET", "/api/settings", nil); code != 401 {
		t.Fatalf("settings after logout: %d", code)
	}
	if code, _ := h.do("POST", "/api/login", map[string]string{"username": "admin", "password": "feil-passord"}); code != 401 {
		t.Fatalf("wrong password: %d", code)
	}
	if code, _ := h.do("POST", "/api/login", map[string]string{"username": "admin", "password": "hemmelig123"}); code != 200 {
		t.Fatalf("login: %d", code)
	}
	if code, _ := h.do("GET", "/api/settings", nil); code != 200 {
		t.Fatalf("settings after login: %d", code)
	}
}

func TestLoginLockout(t *testing.T) {
	h := newHarness(t)
	h.setupAdmin()
	h.do("POST", "/api/logout", map[string]string{})
	for i := 0; i < 5; i++ {
		h.do("POST", "/api/login", map[string]string{"username": "admin", "password": "nope-nope"})
	}
	code, out := h.do("POST", "/api/login", map[string]string{"username": "admin", "password": "hemmelig123"})
	if code != 429 {
		t.Fatalf("expected lockout, got %d %v", code, out)
	}
}

func TestChangePassword(t *testing.T) {
	h := newHarness(t)
	h.setupAdmin()
	if code, _ := h.do("POST", "/api/password", map[string]string{"current": "feil", "new": "nyttpassord1"}); code != 400 {
		t.Fatalf("wrong current accepted: %d", code)
	}
	if code, _ := h.do("POST", "/api/password", map[string]string{"current": "hemmelig123", "new": "kort"}); code != 400 {
		t.Fatalf("short new accepted: %d", code)
	}
	if code, _ := h.do("POST", "/api/password", map[string]string{"current": "hemmelig123", "new": "nyttpassord1"}); code != 200 {
		t.Fatalf("change: %d", code)
	}
	h.do("POST", "/api/logout", map[string]string{})
	if code, _ := h.do("POST", "/api/login", map[string]string{"username": "admin", "password": "nyttpassord1"}); code != 200 {
		t.Fatalf("login with new password: %d", code)
	}
}

func TestDebridPinFlow(t *testing.T) {
	h := newHarness(t)
	h.setupAdmin()

	code, out := h.do("POST", "/api/debrid/fake/connect", map[string]string{})
	if code != 200 {
		t.Fatalf("connect: %d %v", code, out)
	}
	svc := out["debrid"].([]any)[0].(map[string]any)
	pending, _ := svc["pending"].(map[string]any)
	if pending["user_code"] != "ABCD" || pending["status"] != "waiting" {
		t.Fatalf("pending %v", svc)
	}

	// The background poller finishes after a few polls.
	deadline := time.Now().Add(3 * time.Second)
	for {
		_, s := h.do("GET", "/api/settings", nil)
		svc = s["debrid"].([]any)[0].(map[string]any)
		if svc["connected"] == true {
			break
		}
		if time.Now().After(deadline) {
			t.Fatalf("never connected: %v", svc)
		}
		time.Sleep(20 * time.Millisecond)
	}
	if svc["enabled"] != true || svc["account"] != "user@fake" || svc["pending"] != nil {
		t.Fatalf("connected view %v", svc)
	}
	// The token is stored but never sent to the browser.
	if h.srv.store.Get().Debrid["fake"].Token != "TOKEN" {
		t.Fatal("token not stored")
	}
	_, s := h.do("GET", "/api/settings", nil)
	if b, _ := json.Marshal(s); strings.Contains(string(b), "TOKEN") {
		t.Fatal("token leaked to GUI")
	}

	if _, out := h.do("POST", "/api/debrid/fake/test", map[string]string{}); out["ok"] != true {
		t.Fatalf("test %v", out)
	}
	h.do("POST", "/api/debrid/fake/enabled", map[string]bool{"enabled": false})
	if h.srv.store.Get().Debrid["fake"].Enabled {
		t.Fatal("not disabled")
	}
	h.do("POST", "/api/debrid/fake/disconnect", map[string]string{})
	if _, ok := h.srv.store.Get().Debrid["fake"]; ok {
		t.Fatal("not disconnected")
	}
	if code, _ := h.do("POST", "/api/debrid/fake/enabled", map[string]bool{"enabled": true}); code != 409 {
		t.Fatalf("enable while disconnected: %d", code)
	}
	if code, _ := h.do("POST", "/api/debrid/nope/connect", map[string]string{}); code != 404 {
		t.Fatalf("unknown provider: %d", code)
	}
}

func TestDebridPinExpiredAndCancel(t *testing.T) {
	h := newHarness(t)
	h.setupAdmin()
	h.fake.expire = true
	h.do("POST", "/api/debrid/fake/connect", map[string]string{})
	deadline := time.Now().Add(2 * time.Second)
	for {
		_, s := h.do("GET", "/api/settings", nil)
		svc := s["debrid"].([]any)[0].(map[string]any)
		if p, _ := svc["pending"].(map[string]any); p["status"] == "expired" {
			break
		}
		if time.Now().After(deadline) {
			t.Fatalf("never expired: %v", svc)
		}
		time.Sleep(20 * time.Millisecond)
	}
	_, out := h.do("POST", "/api/debrid/fake/cancel", map[string]string{})
	if svc := out["debrid"].([]any)[0].(map[string]any); svc["pending"] != nil {
		t.Fatalf("not cancelled: %v", svc)
	}
}

func TestSettingsValidation(t *testing.T) {
	h := newHarness(t)
	h.setupAdmin()
	dl := t.TempDir()
	code, out := h.do("PUT", "/api/settings", map[string]any{
		"music_dir": "relative", "download_dir": "/no/such/amc-dir",
		"metadata": map[string]any{"musicbrainz": true, "contact": "a (b)"},
	})
	errs, _ := out["errors"].(map[string]any)
	if code != 400 || errs["music_dir"] == nil || errs["download_dir"] == nil || errs["contact"] == nil {
		t.Fatalf("validation: %d %v", code, out)
	}
	code, out = h.do("PUT", "/api/settings", map[string]any{
		"music_dir": dl, "download_dir": dl,
		"metadata": map[string]any{"musicbrainz": true, "cover_art": false, "contact": "me@example.com"},
	})
	if code != 200 {
		t.Fatalf("save: %d %v", code, out)
	}
	c := h.srv.store.Get()
	if c.DownloadDir != dl || c.Metadata.CoverArt || c.Metadata.Contact != "me@example.com" {
		t.Fatalf("saved %+v", c)
	}
}

func TestMetadataSearch(t *testing.T) {
	mb := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, `{"release-groups":[{"id":"x","title":"Donda","first-release-date":"2021-08-29","primary-type":"Album","artist-credit":[{"name":"Kanye West"}]}]}`)
	}))
	defer mb.Close()
	h := newHarness(t)
	h.srv.MusicBrainzURL = mb.URL
	h.setupAdmin()

	code, out := h.do("GET", "/api/metadata/search?q=donda", nil)
	albums, _ := out["albums"].([]any)
	if code != 200 || len(albums) != 1 || albums[0].(map[string]any)["artist"] != "Kanye West" {
		t.Fatalf("search: %d %v", code, out)
	}
	h.srv.store.Update(func(c *config.Config) error { c.Metadata.MusicBrainz = false; return nil })
	if code, _ := h.do("GET", "/api/metadata/search?q=donda", nil); code != 409 {
		t.Fatalf("search while disabled: %d", code)
	}
}

func TestCrossOriginRefused(t *testing.T) {
	h := newHarness(t)
	req, _ := http.NewRequest("POST", h.ts.URL+"/api/login", strings.NewReader(`{}`))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Origin", "https://evil.example")
	resp, _ := h.client.Do(req)
	if resp.StatusCode != 403 {
		t.Fatalf("code = %d", resp.StatusCode)
	}
	req, _ = http.NewRequest("POST", h.ts.URL+"/api/login", strings.NewReader(`{}`))
	req.Header.Set("Content-Type", "text/plain")
	resp, _ = h.client.Do(req)
	if resp.StatusCode != 415 {
		t.Fatalf("code = %d", resp.StatusCode)
	}
}
