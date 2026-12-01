package home

import (
	"context"
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

func startFakeShelly(t *testing.T, handler http.HandlerFunc) {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewUnstartedServer(handler)
	srv.Listener = ln
	srv.Start()
	t.Cleanup(srv.Close)
	shellyPortForTest = ln.Addr().(*net.TCPAddr).Port
	t.Cleanup(func() { shellyPortForTest = 80 })
}

func TestShellyGen1And2(t *testing.T) {
	ctx := context.Background()
	for _, gen := range []int{1, 2} {
		var mu sync.Mutex
		var calls []string
		startFakeShelly(t, func(w http.ResponseWriter, r *http.Request) {
			mu.Lock()
			defer mu.Unlock()
			if r.URL.Path != "/shelly" && r.URL.Path != "/status" && r.URL.Path != "/rpc/Shelly.GetStatus" {
				calls = append(calls, r.URL.RequestURI())
				_, _ = w.Write([]byte(`{}`))
				return
			}
			var v any
			switch {
			case r.URL.Path == "/shelly" && gen == 1:
				v = map[string]any{"type": "SHSW-25", "mac": "A4CF12F4E6B1", "auth": false}
			case r.URL.Path == "/shelly":
				v = map[string]any{"gen": 2, "model": "SNSW-102P16EU", "name": "Kjøkken", "mac": "A8032ABE54DC"}
			case r.URL.Path == "/status":
				v = map[string]any{"mode": "relay", "relays": []map[string]any{{"ison": true}, {"ison": false}},
					"meters": []map[string]any{{"power": 41.5}, {"power": 0}}}
			default:
				v = map[string]any{"switch:0": map[string]any{"output": true, "apower": 12.0}, "light:0": map[string]any{"output": true, "brightness": 40},
					"cover:0": map[string]any{"state": "closed", "current_pos": 0}, "sys": map[string]any{"uptime": 1}}
			}
			_ = json.NewEncoder(w).Encode(v)
		})
		store, err := config.Open(filepath.Join(t.TempDir(), "config.json"))
		if err != nil {
			t.Fatal(err)
		}
		s := New(store)
		found, err := s.scanShellyAt(ctx, []string{"127.0.0.1", "127.0.0.9"})
		if err != nil || len(found) != 1 {
			t.Fatalf("gen %d scan: %v %v", gen, found, err)
		}
		snap := Snapshot{}
		s.shellyPart(ctx, store.Get().SmartHome.Shelly, &snap)
		by := map[string]Device{}
		for _, d := range snap.Devices {
			by[d.ID] = d
		}
		if gen == 1 {
			r0, r1 := by["shelly:a4cf12f4e6b1:relay:0"], by["shelly:a4cf12f4e6b1:relay:1"]
			if !r0.On || r1.On || *r0.Value != 41.5 || r0.Name != "Shelly SHSW-25 1" {
				t.Fatalf("gen1: %+v %+v", r0, r1)
			}
			for _, a := range []Action{{EntityID: r0.ID, Action: "off"}, {EntityID: r1.ID, Action: "toggle"}} {
				if err := s.Do(ctx, a); err != nil {
					t.Fatal(err)
				}
			}
			if strings.Join(calls, " ") != "/relay/0?turn=off /relay/1?turn=toggle" {
				t.Fatalf("gen1 calls: %v", calls)
			}
		} else {
			sw, li, co := by["shelly:a8032abe54dc:switch:0"], by["shelly:a8032abe54dc:light:0"], by["shelly:a8032abe54dc:cover:0"]
			if !sw.On || sw.Kind != "switch" || li.Kind != "light" || *li.Brightness != 40 || co.Kind != "cover" || co.On || !strings.HasPrefix(sw.Name, "Kjøkken") {
				t.Fatalf("gen2: %+v %+v %+v", sw, li, co)
			}
			pct := 75.0
			for _, a := range []Action{{EntityID: sw.ID, Action: "off"}, {EntityID: li.ID, Action: "brightness", Value: &pct}, {EntityID: co.ID, Action: "toggle"}} {
				if err := s.Do(ctx, a); err != nil {
					t.Fatal(err)
				}
			}
			if strings.Join(calls, " ") != "/rpc/Switch.Set?id=0&on=false /rpc/Light.Set?id=0&on=true&brightness=75 /rpc/Cover.Open?id=0" {
				t.Fatalf("gen2 calls: %v", calls)
			}
		}
		for _, bad := range []string{"shelly:../x", "shelly:a4cf12f4e6b1:relay:0/../../x", "shelly:ffffffffffff:relay:0"} {
			if err := s.Do(ctx, Action{EntityID: bad, Action: "on"}); err != ErrBadArgs {
				t.Fatalf("%s: %v", bad, err)
			}
		}
		if err := s.UpdateShelly(found[0].MAC, "Gang", "Gang"); err != nil || store.Get().SmartHome.Shelly[0].Room != "Gang" {
			t.Fatal("rename")
		}
		// A new scan keeps the name and room.
		if _, err := s.scanShellyAt(ctx, []string{"127.0.0.1"}); err != nil || store.Get().SmartHome.Shelly[0].Name != "Gang" {
			t.Fatal("rescan lost the name")
		}
	}
}
