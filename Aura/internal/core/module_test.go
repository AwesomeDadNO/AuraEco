package core

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

// memSettings stands in for AuraCore's config file.
type memSettings struct {
	mu sync.Mutex
	m  map[string]struct {
		on  *bool
		raw json.RawMessage
	}
}

func (s *memSettings) ModuleSettings(id string) (*bool, json.RawMessage) {
	s.mu.Lock()
	defer s.mu.Unlock()
	v := s.m[id]
	return v.on, v.raw
}

func (s *memSettings) SaveModuleSettings(id string, on *bool, raw json.RawMessage) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.m == nil {
		s.m = map[string]struct {
			on  *bool
			raw json.RawMessage
		}{}
	}
	s.m[id] = struct {
		on  *bool
		raw json.RawMessage
	}{on, raw}
	return nil
}

// sample is a small module, the way AuraHome and AuraMediaEngine will plug in.
type sample struct {
	host    *Host
	running chan bool
}

func (m *sample) ID() string   { return "sample" }
func (m *sample) Name() string { return "Sample" }
func (m *sample) Register(h *Host) error {
	m.host = h
	h.Handle("GET", "/hello", Device, func(w http.ResponseWriter, r *http.Request) {
		who := WhoFrom(r)
		_, _ = h.Emit(Event{Kind: "sample.hello", Subject: who.DeviceID})
		_, _ = w.Write([]byte("hello " + who.DeviceName))
	})
	h.Handle("PUT", "/settings", Admin, func(w http.ResponseWriter, r *http.Request) {
		var v struct{ Greeting string }
		_ = json.NewDecoder(r.Body).Decode(&v)
		if err := h.SaveSettings(v); err != nil {
			http.Error(w, err.Error(), 500)
		}
	})
	return nil
}
func (m *sample) Run(ctx context.Context) {
	m.running <- true
	<-ctx.Done()
	m.running <- false
}

// gate lets a request in when it carries X-Test-Role matching the route's access.
func testGate(a Access, fn http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		role := r.Header.Get("X-Test-Role")
		ok := a == Public || (a == Admin && role == "admin") || (a == Device && role == "device") ||
			(a == AdminOrDevice && role != "")
		if !ok {
			http.Error(w, "no", http.StatusUnauthorized)
			return
		}
		fn(w, r.WithContext(WithWho(r.Context(), Who{Admin: role == "admin", DeviceID: "tv-1", DeviceName: "Stue-TV"})))
	})
}

func TestModuleGetsRoutesEventsSettingsAndASwitch(t *testing.T) {
	l := testLog(t)
	h, _ := NewHome(l.db, l)
	settings := &memSettings{}
	k := NewKernel(l, h, t.TempDir(), testGate, settings)
	m := &sample{running: make(chan bool, 2)}
	if err := k.Add(m); err != nil {
		t.Fatal(err)
	}
	if err := k.Add(&sample{}); err == nil {
		t.Fatal("the same module id twice must be refused")
	}
	mux := http.NewServeMux()
	k.Mount(mux)
	ctx, stop := context.WithCancel(context.Background())
	defer stop()
	k.Start(ctx)
	if !<-m.running {
		t.Fatal("Run did not start")
	}

	call := func(method, path, role string) *httptest.ResponseRecorder {
		r := httptest.NewRequest(method, path, nil)
		if method == "PUT" {
			r = httptest.NewRequest(method, path, strings.NewReader(`{"Greeting":"hei"}`))
		}
		r.Header.Set("X-Test-Role", role)
		w := httptest.NewRecorder()
		mux.ServeHTTP(w, r)
		return w
	}
	if w := call("GET", "/api/v1/sample/hello", "device"); w.Code != 200 || w.Body.String() != "hello Stue-TV" {
		t.Fatalf("device call: %d %q", w.Code, w.Body)
	}
	if w := call("GET", "/api/v1/sample/hello", ""); w.Code != 401 {
		t.Fatalf("without access: %d", w.Code)
	}
	evs, _ := l.Query(context.Background(), Filter{Kinds: []string{"sample."}})
	if len(evs) != 1 || evs[0].Source != "sample" || evs[0].Subject != "tv-1" {
		t.Fatalf("module event: %+v", evs)
	}
	if w := call("PUT", "/api/v1/sample/settings", "admin"); w.Code != 200 {
		t.Fatalf("settings: %d", w.Code)
	}
	var saved struct{ Greeting string }
	if err := m.host.LoadSettings(&saved); err != nil || saved.Greeting != "hei" {
		t.Fatalf("settings back: %+v %v", saved, err)
	}
	if dir, err := m.host.DataDir(); err != nil || filepath.Base(dir) != "sample" {
		t.Fatalf("data folder: %s %v", dir, err)
	}

	// Switched off: its routes are gone and its work stops; its settings stay.
	if err := k.SetEnabled("sample", false); err != nil {
		t.Fatal(err)
	}
	select {
	case r := <-m.running:
		if r {
			t.Fatal("expected Run to stop")
		}
	case <-time.After(2 * time.Second):
		t.Fatal("Run did not stop")
	}
	if w := call("GET", "/api/v1/sample/hello", "device"); w.Code != 404 {
		t.Fatalf("switched off: %d", w.Code)
	}
	if mods := k.Modules(); len(mods) != 1 || mods[0].Enabled {
		t.Fatalf("modules: %+v", mods)
	}
	saved.Greeting = ""
	_ = m.host.LoadSettings(&saved)
	if saved.Greeting != "hei" {
		t.Fatal("switching off must keep the settings")
	}
	_ = k.SetEnabled("sample", true)
	if !<-m.running {
		t.Fatal("Run did not start again")
	}
}

func TestModuleIDsCannotTakeCoreAddresses(t *testing.T) {
	k := NewKernel(nil, nil, t.TempDir(), testGate, nil)
	for _, id := range []string{"login", "link", "events", "Home", "a", "media/x"} {
		if err := k.Add(named(id)); err == nil {
			t.Errorf("module id %q was accepted", id)
		}
	}
}

type named string

func (n named) ID() string             { return string(n) }
func (n named) Name() string           { return string(n) }
func (n named) Register(h *Host) error { return nil }

// optIn is a module only some homes want: off until switched on, with a route at its own address.
type optIn struct{}

func (optIn) ID() string             { return "optin" }
func (optIn) Name() string           { return "Opt-in" }
func (optIn) EnabledByDefault() bool { return false }
func (optIn) Register(h *Host) error {
	h.Handle("GET", "", Public, func(w http.ResponseWriter, r *http.Request) { _, _ = w.Write([]byte("here")) })
	return nil
}

func TestModuleCanStartOffAndAnswerAtItsOwnAddress(t *testing.T) {
	l := testLog(t)
	h, _ := NewHome(l.db, l)
	k := NewKernel(l, h, t.TempDir(), testGate, &memSettings{})
	if err := k.Add(optIn{}); err != nil {
		t.Fatal(err)
	}
	mux := http.NewServeMux()
	k.Mount(mux)
	get := func() int {
		w := httptest.NewRecorder()
		mux.ServeHTTP(w, httptest.NewRequest("GET", "/api/v1/optin", nil))
		return w.Code
	}
	if k.Enabled("optin") || get() != http.StatusNotFound {
		t.Fatal("a module that starts off must answer 404")
	}
	if err := k.SetEnabled("optin", true); err != nil {
		t.Fatal(err)
	}
	if !k.Enabled("optin") || get() != http.StatusOK {
		t.Fatal("switched on, it answers at /api/v1/optin")
	}
}
