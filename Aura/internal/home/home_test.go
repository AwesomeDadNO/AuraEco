package home

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"sync"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// fakeHA is a minimal Home Assistant REST API.
type fakeHA struct {
	mu    sync.Mutex
	calls []string
}

func (f *fakeHA) handler(t *testing.T) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "Bearer good-token" {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		switch r.URL.Path {
		case "/api/config":
			w.Write([]byte(`{"version":"2026.11.0"}`))
		case "/api/states":
			w.Write([]byte(`[
				{"entity_id":"light.sofa","state":"on","attributes":{"friendly_name":"Sofa","brightness":128,"supported_color_modes":["brightness"]}},
				{"entity_id":"light.hall","state":"off","attributes":{"friendly_name":"Hall","supported_color_modes":["onoff"]}},
				{"entity_id":"sensor.living_temp","state":"21.5","attributes":{"friendly_name":"Temp","device_class":"temperature","unit_of_measurement":"°C"}},
				{"entity_id":"sensor.power","state":"3","attributes":{"friendly_name":"Power","device_class":"power"}},
				{"entity_id":"scene.movie","state":"scening","attributes":{"friendly_name":"Movie"}},
				{"entity_id":"automation.x","state":"on","attributes":{}}
			]`))
		case "/api/template":
			w.Write([]byte("light.sofa\tLiving room\nsensor.living_temp\tLiving room\n"))
		default:
			body, _ := io.ReadAll(r.Body)
			f.mu.Lock()
			f.calls = append(f.calls, r.URL.Path+" "+string(body))
			f.mu.Unlock()
			w.Write([]byte(`[]`))
		}
	})
}

func newService(t *testing.T, sh config.SmartHome) (*Service, *fakeHA) {
	t.Helper()
	fake := &fakeHA{}
	srv := httptest.NewServer(fake.handler(t))
	t.Cleanup(srv.Close)
	store, err := config.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	sh.Address = srv.URL
	if _, err := store.Update(func(c *config.Config) error { c.SmartHome = sh; return nil }); err != nil {
		t.Fatal(err)
	}
	return New(store), fake
}

func TestSnapshot(t *testing.T) {
	s, _ := newService(t, config.SmartHome{Enabled: true, APIKey: "good-token"})
	snap := s.Snapshot(context.Background())
	if !snap.Connected || snap.Error != "" || snap.Version != "2026.11.0" {
		t.Fatalf("not connected: %+v", snap)
	}
	if len(snap.Devices) != 3 || len(snap.Scenes) != 1 {
		t.Fatalf("devices %d scenes %d", len(snap.Devices), len(snap.Scenes))
	}
	if len(snap.Rooms) != 1 || snap.Rooms[0] != "Living room" {
		t.Fatalf("rooms %v", snap.Rooms)
	}
	for _, d := range snap.Devices {
		if d.ID == "light.sofa" && (d.Room != "Living room" || !d.On || !d.Dimmable || d.Brightness == nil || *d.Brightness != 50) {
			t.Fatalf("sofa %+v", d)
		}
		if d.ID == "light.hall" && (d.On || d.Dimmable) {
			t.Fatalf("hall %+v", d)
		}
	}
}

func TestBadToken(t *testing.T) {
	s, _ := newService(t, config.SmartHome{Enabled: true, APIKey: "wrong"})
	if snap := s.Snapshot(context.Background()); snap.Connected || snap.Error == "" {
		t.Fatalf("expected an error: %+v", snap)
	}
}

func TestActions(t *testing.T) {
	s, fake := newService(t, config.SmartHome{Enabled: true, APIKey: "good-token"})
	half := 40.0
	ctx := context.Background()
	for _, a := range []Action{
		{EntityID: "light.sofa", Action: "toggle"},
		{EntityID: "light.sofa", Action: "brightness", Value: &half},
		{EntityID: "scene.movie", Action: "activate"},
		{EntityID: "lock.front", Action: "toggle"},
	} {
		if err := s.Do(ctx, a); err != nil {
			t.Fatalf("%+v: %v", a, err)
		}
	}
	for _, bad := range []Action{
		{EntityID: "light.sofa; rm", Action: "toggle"},
		{EntityID: "sensor.x", Action: "toggle"},
		{EntityID: "light.sofa", Action: "explode"},
	} {
		if err := s.Do(ctx, bad); err == nil {
			t.Fatalf("expected refusal for %+v", bad)
		}
	}
	want := []string{
		`/api/services/light/toggle {"entity_id":"light.sofa"}`,
		`/api/services/light/turn_on {"brightness_pct":40,"entity_id":"light.sofa"}`,
		`/api/services/scene/turn_on {"entity_id":"scene.movie"}`,
		`/api/services/lock/lock {"entity_id":"lock.front"}`,
	}
	if len(fake.calls) != len(want) {
		t.Fatalf("calls %v", fake.calls)
	}
	for i := range want {
		if fake.calls[i] != want[i] {
			t.Fatalf("call %d = %s, want %s", i, fake.calls[i], want[i])
		}
	}
}

func TestCinemaMode(t *testing.T) {
	s, fake := newService(t, config.SmartHome{Enabled: true, APIKey: "good-token", Cinema: config.CinemaMode{
		Enabled: true, DeviceID: "tv-1", OnPlay: "scene.movie", OnPause: "scene.pause", OnStop: "scene.normal",
	}})
	s.OnPlayback("tv-2", true, true)   // other device: ignored
	s.OnPlayback("tv-1", true, true)   // play
	s.OnPlayback("tv-1", true, true)   // unchanged: ignored
	s.OnPlayback("tv-1", false, true)  // pause
	s.OnPlayback("tv-1", false, false) // stop
	deadline := time.Now().Add(3 * time.Second)
	for {
		fake.mu.Lock()
		n := len(fake.calls)
		fake.mu.Unlock()
		if n >= 3 || time.Now().After(deadline) {
			break
		}
		time.Sleep(20 * time.Millisecond)
	}
	fake.mu.Lock()
	defer fake.mu.Unlock()
	got := map[string]bool{}
	for _, c := range fake.calls {
		var body map[string]string
		_ = json.Unmarshal([]byte(c[len("/api/services/scene/turn_on "):]), &body)
		got[body["entity_id"]] = true
	}
	if len(fake.calls) != 3 || !got["scene.movie"] || !got["scene.pause"] || !got["scene.normal"] {
		t.Fatalf("calls %v", fake.calls)
	}
}

func TestNormalizeAddress(t *testing.T) {
	for in, want := range map[string]string{
		"homeassistant.local:8123": "http://homeassistant.local:8123",
		"https://ha.example.com/":  "https://ha.example.com",
		"http://192.168.1.10:8123": "http://192.168.1.10:8123",
	} {
		if got, err := NormalizeAddress(in); err != nil || got != want {
			t.Fatalf("%s: %s %v", in, got, err)
		}
	}
	for _, bad := range []string{"ftp://x", "http://user:pw@x", "http://x/?a=1"} {
		if _, err := NormalizeAddress(bad); err == nil {
			t.Fatalf("accepted %s", bad)
		}
	}
}
