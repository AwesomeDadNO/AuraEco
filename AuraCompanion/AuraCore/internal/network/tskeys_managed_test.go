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
