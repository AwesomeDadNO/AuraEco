package web

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// fakeTailscale is a tiny Tailscale API: OAuth tokens, a device list and deletes.
type fakeTailscale struct {
	mu      sync.Mutex
	devices []map[string]any
	deleted []string
}

func (f *fakeTailscale) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	f.mu.Lock()
	defer f.mu.Unlock()
	switch {
	case r.URL.Path == "/api/v2/oauth/token":
		_ = json.NewEncoder(w).Encode(map[string]any{"access_token": "at", "expires_in": 3600})
	case r.URL.Path == "/api/v2/tailnet/-/devices":
		_ = json.NewEncoder(w).Encode(map[string]any{"devices": f.devices})
	case r.Method == http.MethodDelete && strings.HasPrefix(r.URL.Path, "/api/v2/device/"):
		id := strings.TrimPrefix(r.URL.Path, "/api/v2/device/")
		f.deleted = append(f.deleted, id)
		kept := f.devices[:0]
		for _, d := range f.devices {
			if d["nodeId"] != id {
				kept = append(kept, d)
			}
		}
		f.devices = kept
	default:
		http.NotFound(w, r)
	}
}

func TestTailnetDeviceControl(t *testing.T) {
	fake := &fakeTailscale{devices: []map[string]any{
		{"nodeId": "nTV1", "name": "aurabox-tv-abc123.tail1.ts.net.", "hostname": "aurabox-tv-abc123", "tags": []string{"tag:aurabox"}, "connectedToControl": true},
		{"nodeId": "nTV2", "name": "aurabox-tv-abc123-1.tail1.ts.net.", "hostname": "aurabox-tv-abc123", "tags": []string{"tag:aurabox"}},
		{"nodeId": "nMac", "name": "aurabox-mac-def456.tail1.ts.net.", "hostname": "aurabox-mac-def456", "tags": []string{"tag:aurabox"}},
		{"nodeId": "nOld", "name": "aurabox-old.tail1.ts.net.", "hostname": "aurabox-old", "tags": []string{"tag:aurabox"}},
		{"nodeId": "nCore", "name": "auracore.tail1.ts.net.", "hostname": "auracore"},
	}}
	api := httptest.NewServer(fake)
	defer api.Close()

	store, err := config.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	_, _ = store.Update(func(c *config.Config) error {
		c.Tailscale = config.Tailscale{OAuthClientID: "cid", OAuthClientSecret: "sec"}
		c.Devices = map[string]config.Device{
			"abc123ff-1": {ID: "abc123ff-1", Name: "AuraBox TV", TailnetHost: "aurabox-tv-abc123"},
			"def456ff-2": {ID: "def456ff-2", Name: "AuraBox Mac", TailnetHost: "aurabox-mac-def456"},
		}
		return nil
	})
	s := &Server{store: store}
	s.tailnet.api = api.URL

	call := func(h http.HandlerFunc, method, id, body string) (int, map[string]any) {
		t.Helper()
		r := httptest.NewRequest(method, "/x", strings.NewReader(body))
		r.SetPathValue("id", id)
		w := httptest.NewRecorder()
		h(w, r)
		var out map[string]any
		_ = json.Unmarshal(w.Body.Bytes(), &out)
		return w.Code, out
	}

	// The list holds only tagged Aura machines, matched to their paired devices (with Tailscale's "-1" clash names).
	_, list := call(s.adminTailnetDevices, "GET", "", "")
	nodes := list["nodes"].([]any)
	if len(nodes) != 4 {
		t.Fatalf("want 4 Aura machines (not AuraCore itself): %v", nodes)
	}
	owners := map[string]any{}
	for _, n := range nodes {
		m := n.(map[string]any)
		owners[m["id"].(string)] = m["device_name"]
	}
	if owners["nTV1"] != "AuraBox TV" || owners["nTV2"] != "AuraBox TV" || owners["nMac"] != "AuraBox Mac" || owners["nOld"] != nil {
		t.Fatalf("owners: %v", owners)
	}

	// AuraCore's own machine (untagged) can never be removed from here.
	if code, _ := call(s.adminTailnetDelete, "DELETE", "nCore", ""); code != http.StatusBadGateway {
		t.Fatalf("deleting an untagged machine must fail, got %d", code)
	}
	// A leftover machine can.
	if code, _ := call(s.adminTailnetDelete, "DELETE", "nOld", ""); code != 200 {
		t.Fatalf("delete leftover: %d", code)
	}

	// Blocking the TV takes both its machines off the tailnet and stops it from getting a new key.
	code, out := call(s.adminDeviceTailnet, "POST", "abc123ff-1", `{"blocked":true}`)
	if code != 200 || out["removed"].(float64) != 2 {
		t.Fatalf("block: %d %v", code, out)
	}
	if !store.Get().Devices["abc123ff-1"].TailnetBlocked {
		t.Fatal("block not saved")
	}
	r := httptest.NewRequest("POST", "/api/v1/tailnet/join", nil).WithContext(context.WithValue(context.Background(), deviceKey, store.Get().Devices["abc123ff-1"]))
	w := httptest.NewRecorder()
	s.tailnetJoin(w, r)
	if w.Code != http.StatusForbidden {
		t.Fatalf("a blocked device must not get a key: %d %s", w.Code, w.Body)
	}
	if code, _ := call(s.adminDeviceTailnet, "POST", "abc123ff-1", `{"blocked":false}`); code != 200 || store.Get().Devices["abc123ff-1"].TailnetBlocked {
		t.Fatal("allow again failed")
	}

	// Removing the Mac unpairs it (its token stops working) and takes it off the tailnet.
	code, out = call(s.adminDeviceRemove, "DELETE", "def456ff-2", "")
	if code != 200 || out["removed"].(float64) != 1 {
		t.Fatalf("remove: %d %v", code, out)
	}
	if _, ok := store.Get().Devices["def456ff-2"]; ok {
		t.Fatal("device still paired")
	}
	if code, _ := call(s.adminDeviceRemove, "DELETE", "nope", ""); code != http.StatusNotFound {
		t.Fatalf("unknown device: %d", code)
	}
	if strings.Join(fake.deleted, ",") != "nOld,nTV1,nTV2,nMac" {
		t.Fatalf("deleted: %v", fake.deleted)
	}
}

func TestTailnetHostNames(t *testing.T) {
	got := tailnetHost(config.Device{ID: "3F2A-91c4-xyz", Name: "AuraBox TV (Stue)"})
	if got != "aurabox-tv-stue-3f2a91" {
		t.Fatalf("host: %s", got)
	}
	if tailnetHost(config.Device{ID: "a1", Name: "!!!"}) != "aurabox-a1" {
		t.Fatal("empty name")
	}
}
