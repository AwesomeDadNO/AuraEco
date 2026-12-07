package network

import (
	"context"
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestManagedClientTagsExcludeCoreEvenIfLegacyDefaultChanged(t *testing.T) {
	deleted := false
	api := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		if r.URL.Path == "/api/v2/oauth/token" {
			w.Write([]byte(`{"access_token":"fixture","expires_in":3600}`))
			return
		}
		if r.Method == "DELETE" {
			deleted = true
			w.WriteHeader(204)
			return
		}
		w.Write([]byte(`{"devices":[{"id":"core","tags":["tag:auracore"]},{"id":"box","tags":["tag:aurabox"]},{"id":"amp","tags":["tag:auraamp"]}]}`))
	}))
	defer api.Close()
	keys := DeviceKeys{ClientID: "fixture", ClientSecret: "fixture", Tag: "tag:auracore", ManagedTags: []string{"tag:aurabox", "tag:auraamp"}, API: api.URL}
	nodes, err := keys.Devices(context.Background())
	if err != nil || len(nodes) != 2 {
		t.Fatalf("client scope: %d %v", len(nodes), err)
	}
	if keys.Delete(context.Background(), "core") == nil || deleted {
		t.Fatal("client management can remove Core")
	}
}

func TestDevicesRetainsManagedDeviceTypeAndLegacyTags(t *testing.T) {
	api := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		if r.URL.Path == "/api/v2/oauth/token" {
			w.Write([]byte(`{"access_token":"fixture","expires_in":3600}`))
			return
		}
		w.Write([]byte(`{"devices":[{"nodeId":"core","tags":["tag:auracore"]},{"nodeId":"desk","tags":["tag:desktop"]},{"nodeId":"phone","tags":["tag:mobile"]},{"nodeId":"tab","tags":["tag:tablet"]},{"nodeId":"legacy","tags":["tag:auraamp"]}]}`))
	}))
	defer api.Close()
	keys := DeviceKeys{ClientID: "fixture", ClientSecret: "fixture", Tag: "tag:desktop", ManagedTags: []string{"tag:desktop", "tag:mobile", "tag:tablet", "tag:aurabox", "tag:auraamp"}, API: api.URL}
	nodes, err := keys.Devices(context.Background())
	if err != nil || len(nodes) != 4 {
		t.Fatalf("managed device list: %d %v", len(nodes), err)
	}
	got := map[string][]string{}
	for _, node := range nodes {
		got[node.ID] = node.Tags
	}
	for id, want := range map[string]string{"desk": "tag:desktop", "phone": "tag:mobile", "tab": "tag:tablet", "legacy": "tag:auraamp"} {
		if len(got[id]) != 1 || got[id][0] != want {
			t.Errorf("tags for %s: %v, want %s", id, got[id], want)
		}
	}
	if _, included := got["core"]; included {
		t.Fatal("tag:auracore must remain outside client device listing")
	}
}
