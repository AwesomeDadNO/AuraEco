package home

import (
	"context"
	"encoding/json"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

func TestDirigeraPairingAndControl(t *testing.T) {
	var mu sync.Mutex
	pressed := false
	var patches []string
	handler := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		defer mu.Unlock()
		switch {
		case r.URL.Path == "/v1/oauth/authorize":
			if r.URL.Query().Get("code_challenge_method") != "S256" || r.URL.Query().Get("code_challenge") == "" {
				w.WriteHeader(http.StatusBadRequest)
				return
			}
			_ = json.NewEncoder(w).Encode(map[string]string{"code": "c1"})
		case r.URL.Path == "/v1/oauth/token":
			_ = r.ParseForm()
			if !pressed || r.Form.Get("code") != "c1" || r.Form.Get("code_verifier") == "" {
				w.WriteHeader(http.StatusForbidden)
				return
			}
			_ = json.NewEncoder(w).Encode(map[string]string{"access_token": "tok"})
		case r.Header.Get("Authorization") != "Bearer tok":
			w.WriteHeader(http.StatusUnauthorized)
		case r.URL.Path == "/v1/devices":
			_ = json.NewEncoder(w).Encode([]map[string]any{
				{"id": "lamp-1", "deviceType": "light", "isReachable": true, "room": map[string]any{"name": "Stue"},
					"attributes": map[string]any{"customName": "Gulvlampe", "isOn": true, "lightLevel": 60}},
				{"id": "blind-1", "deviceType": "blinds", "isReachable": true, "attributes": map[string]any{"customName": "Gardin", "blindsCurrentLevel": 100}},
				{"id": "env-1", "deviceType": "environmentSensor", "isReachable": true, "attributes": map[string]any{"customName": "Vindstyrka", "currentTemperature": 21, "currentRH": 40}},
				{"id": "hub", "deviceType": "gateway", "isReachable": true, "attributes": map[string]any{"customName": "Hub"}},
			})
		case r.URL.Path == "/v1/scenes":
			_ = json.NewEncoder(w).Encode([]map[string]any{{"id": "sc-1", "info": map[string]any{"name": "Kveld"}}})
		case r.Method == http.MethodPatch:
			b, _ := io.ReadAll(r.Body)
			patches = append(patches, r.URL.Path+" "+string(b))
		case r.Method == http.MethodPost && strings.HasSuffix(r.URL.Path, "/trigger"):
			patches = append(patches, "trigger "+r.URL.Path)
		default:
			http.NotFound(w, r)
		}
	})
	srv := httptest.NewTLSServer(handler)
	defer srv.Close()
	dirigeraPortForTest = srv.Listener.Addr().(*net.TCPAddr).Port
	defer func() { dirigeraPortForTest = 8443 }()

	store, err := config.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	s := New(store)
	ctx := context.Background()
	if err := s.StartDirigera(ctx, "127.0.0.1"); err != nil {
		t.Fatal(err)
	}
	if done, _, err := s.FinishDirigera(ctx); done || err != nil {
		t.Fatalf("before the button: %v %v", done, err)
	}
	mu.Lock()
	pressed = true
	mu.Unlock()
	done, n, err := s.FinishDirigera(ctx)
	if !done || err != nil || n != 4 {
		t.Fatalf("after the button: %v %d %v", done, n, err)
	}
	c := store.Get().SmartHome.Dirigera
	if c.Token != "tok" || len(c.Fingerprint) != 64 {
		t.Fatalf("saved: %+v", c)
	}

	snap := Snapshot{}
	s.dirigeraPart(ctx, c, &snap)
	by := map[string]Device{}
	for _, d := range snap.Devices {
		by[d.ID] = d
	}
	if l := by["ikea:lamp-1"]; l.Kind != "light" || !l.On || *l.Brightness != 60 || l.Room != "Stue" {
		t.Fatalf("lamp: %+v", l)
	}
	if b := by["ikea:blind-1"]; b.Kind != "cover" || b.On {
		t.Fatalf("blind (fully closed): %+v", b)
	}
	if e := by["ikea:env-1:temperature"]; *e.Value != 21 || by["ikea:env-1:humidity"].Unit != "%" {
		t.Fatalf("sensor: %+v", e)
	}
	if _, ok := by["ikea:hub"]; ok || len(snap.Scenes) != 1 || snap.Scenes[0].Name != "Kveld" {
		t.Fatalf("gateway listed or scene missing: %+v", snap.Scenes)
	}

	pct := 30.0
	for _, a := range []Action{{EntityID: "ikea:lamp-1", Action: "toggle"}, {EntityID: "ikea:lamp-1", Action: "brightness", Value: &pct},
		{EntityID: "ikea:blind-1", Action: "toggle"}, {EntityID: "ikea:scene:sc-1", Action: "activate"}} {
		if err := s.Do(ctx, a); err != nil {
			t.Fatalf("%+v: %v", a, err)
		}
	}
	mu.Lock()
	got := strings.Join(patches, " | ")
	mu.Unlock()
	want := `/v1/devices/lamp-1 [{"attributes":{"isOn":false}}] | /v1/devices/lamp-1 [{"attributes":{"isOn":true}}] | /v1/devices/lamp-1 [{"attributes":{"lightLevel":30}}] | ` +
		`/v1/devices/blind-1 [{"attributes":{"blindsTargetLevel":0}}] | trigger /v1/scenes/sc-1/trigger`
	if got != want {
		t.Fatalf("calls:\n%s\nwant\n%s", got, want)
	}

	// Another hub (another certificate) at the same address is refused.
	_, _ = store.Update(func(cfg *config.Config) error {
		cfg.SmartHome.Dirigera.Fingerprint = strings.Repeat("0", 64)
		return nil
	})
	snap = Snapshot{}
	s.dirigeraPart(ctx, store.Get().SmartHome.Dirigera, &snap)
	if snap.Dirigera.Connected || !strings.Contains(snap.Dirigera.Error, "certificate") {
		t.Fatalf("changed certificate accepted: %+v", snap.Dirigera)
	}
}
