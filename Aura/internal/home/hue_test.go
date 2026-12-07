package home

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// fakeBridge is a minimal Hue bridge (local API v1).
type fakeBridge struct {
	mu      sync.Mutex
	pressed bool
	calls   []string
}

func (f *fakeBridge) handler() http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		f.mu.Lock()
		defer f.mu.Unlock()
		body, _ := io.ReadAll(r.Body)
		switch {
		case r.Method == http.MethodPost && r.URL.Path == "/api":
			if !f.pressed {
				w.Write([]byte(`[{"error":{"type":101,"address":"","description":"link button not pressed"}}]`))
				return
			}
			w.Write([]byte(`[{"success":{"username":"key123"}}]`))
		case !strings.HasPrefix(r.URL.Path, "/api/key123/"):
			w.Write([]byte(`[{"error":{"type":1,"address":"/","description":"unauthorized user"}}]`))
		case r.URL.Path == "/api/key123/config":
			w.Write([]byte(`{"name":"Hue Bridge"}`))
		case r.URL.Path == "/api/key123/lights":
			w.Write([]byte(`{"1":{"name":"Sofa","state":{"on":true,"bri":127,"reachable":true}},"2":{"name":"Plug","state":{"on":false,"reachable":true}}}`))
		case r.URL.Path == "/api/key123/lights/1":
			w.Write([]byte(`{"name":"Sofa","state":{"on":true,"bri":127,"reachable":true}}`))
		case r.URL.Path == "/api/key123/groups":
			w.Write([]byte(`{"1":{"name":"Living room","type":"Room","lights":["1","2"]}}`))
		case r.URL.Path == "/api/key123/scenes":
			w.Write([]byte(`{"abc":{"name":"Relax","type":"GroupScene","group":"1"},"tmp":{"name":"x","type":"GroupScene","group":"1","recycle":true}}`))
		default:
			f.calls = append(f.calls, r.Method+" "+r.URL.Path+" "+string(body))
			w.Write([]byte(`[{"success":{}}]`))
		}
	})
}

func newHueService(t *testing.T) (*Service, *fakeBridge, string) {
	t.Helper()
	fake := &fakeBridge{}
	srv := httptest.NewServer(fake.handler())
	t.Cleanup(srv.Close)
	store, err := config.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	return New(store), fake, strings.TrimPrefix(srv.URL, "http://")
}

func TestHuePairAndSnapshot(t *testing.T) {
	s, fake, addr := newHueService(t)
	ctx := context.Background()
	if _, err := s.PairHue(ctx, addr); !errors.Is(err, ErrHueLinkButton) {
		t.Fatalf("expected link-button error, got %v", err)
	}
	fake.mu.Lock()
	fake.pressed = true
	fake.mu.Unlock()
	bridge, err := s.PairHue(ctx, addr)
	if err != nil || bridge.Username != "key123" || bridge.Name != "Hue Bridge" {
		t.Fatalf("pair: %+v %v", bridge, err)
	}
	s.store.Update(func(c *config.Config) error { c.SmartHome.Hue = bridge; return nil })

	snap := s.Snapshot(ctx)
	if !snap.Hue.Connected || snap.Hue.Error != "" {
		t.Fatalf("hue not connected: %+v", snap.Hue)
	}
	if len(snap.Devices) != 2 || len(snap.Scenes) != 1 || len(snap.Rooms) != 1 || snap.Rooms[0] != "Living room" {
		t.Fatalf("devices %d scenes %d rooms %v", len(snap.Devices), len(snap.Scenes), snap.Rooms)
	}
	for _, d := range snap.Devices {
		if d.ID == "hue:light:1" && (!d.On || !d.Dimmable || d.Brightness == nil || *d.Brightness != 50 || d.Room != "Living room") {
			t.Fatalf("sofa %+v", d)
		}
	}
	if snap.Scenes[0].ID != "hue:scene:1:abc" {
		t.Fatalf("scene id %s", snap.Scenes[0].ID)
	}
}

func TestHueActionsAndCinema(t *testing.T) {
	s, fake, addr := newHueService(t)
	s.store.Update(func(c *config.Config) error {
		c.SmartHome.Hue = config.HueBridge{Address: addr, Username: "key123"}
		c.SmartHome.Cinema = config.CinemaMode{Enabled: true, OnPlay: "hue:scene:1:abc"}
		return nil
	})
	ctx := context.Background()
	half := 50.0
	for _, a := range []Action{
		{EntityID: "hue:light:1", Action: "toggle"},
		{EntityID: "hue:light:1", Action: "brightness", Value: &half},
		{EntityID: "hue:scene:1:abc", Action: "activate"},
	} {
		if err := s.Do(ctx, a); err != nil {
			t.Fatalf("%+v: %v", a, err)
		}
	}
	for _, bad := range []Action{{EntityID: "hue:light:../x", Action: "on"}, {EntityID: "hue:scene:1:abc", Action: "brightness"}} {
		if err := s.Do(ctx, bad); err == nil {
			t.Fatalf("accepted %+v", bad)
		}
	}
	s.OnPlayback("tv", true, true) // cinema mode with Hue only (Home Assistant not set up)
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		fake.mu.Lock()
		n := len(fake.calls)
		fake.mu.Unlock()
		if n >= 4 {
			break
		}
		time.Sleep(20 * time.Millisecond)
	}
	fake.mu.Lock()
	defer fake.mu.Unlock()
	want := []string{
		`PUT /api/key123/lights/1/state {"on":false}`,
		`PUT /api/key123/lights/1/state {"bri":127,"on":true}`,
		`PUT /api/key123/groups/1/action {"scene":"abc"}`,
		`PUT /api/key123/groups/1/action {"scene":"abc"}`,
	}
	if len(fake.calls) != len(want) {
		t.Fatalf("calls %v", fake.calls)
	}
	for i := range want {
		var a, b any
		_, bodyA, _ := strings.Cut(strings.SplitN(fake.calls[i], " ", 3)[2], "")
		_ = json.Unmarshal([]byte(bodyA), &a)
		_ = json.Unmarshal([]byte(strings.SplitN(want[i], " ", 3)[2]), &b)
		if strings.Join(strings.SplitN(fake.calls[i], " ", 3)[:2], " ") != strings.Join(strings.SplitN(want[i], " ", 3)[:2], " ") || !equalJSON(a, b) {
			t.Fatalf("call %d = %s, want %s", i, fake.calls[i], want[i])
		}
	}
}

func equalJSON(a, b any) bool {
	x, _ := json.Marshal(a)
	y, _ := json.Marshal(b)
	return string(x) == string(y)
}

func TestDiscoverHueKeepsPrivateAddresses(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Write([]byte(`[{"id":"a","internalipaddress":"192.168.1.20"},{"id":"b","internalipaddress":"8.8.8.8"}]`))
	}))
	defer srv.Close()
	old := DiscoveryURL
	DiscoveryURL = srv.URL
	defer func() { DiscoveryURL = old }()
	s, _, _ := newHueService(t)
	found, err := s.DiscoverHue(context.Background())
	if err != nil || len(found) != 1 || found[0].Address != "192.168.1.20" {
		t.Fatalf("%+v %v", found, err)
	}
}

func TestNormalizeHueAddress(t *testing.T) {
	for in, want := range map[string]string{"192.168.1.20": "192.168.1.20", "http://hue.local/": "hue.local", "10.0.0.5:8080": "10.0.0.5:8080"} {
		if got, err := NormalizeHueAddress(in); err != nil || got != want {
			t.Fatalf("%s: %s %v", in, got, err)
		}
	}
	for _, bad := range []string{"http://x/api", "http://u:p@x"} {
		if _, err := NormalizeHueAddress(bad); err == nil {
			t.Fatalf("accepted %s", bad)
		}
	}
}
