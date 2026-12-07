package network

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestDeviceKeysMintsSingleUseTaggedKeys(t *testing.T) {
	tokens, keys := 0, 0
	var asked map[string]any
	api := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/api/v2/oauth/token":
			_ = r.ParseForm()
			if r.Form.Get("client_id") != "cid" || r.Form.Get("client_secret") != "sec" || r.Form.Get("grant_type") != "client_credentials" {
				w.WriteHeader(http.StatusUnauthorized)
				return
			}
			tokens++
			_ = json.NewEncoder(w).Encode(map[string]any{"access_token": "at", "expires_in": 3600})
		case "/api/v2/tailnet/-/keys":
			if r.Header.Get("Authorization") != "Bearer at" {
				w.WriteHeader(http.StatusUnauthorized)
				return
			}
			keys++
			_ = json.NewDecoder(r.Body).Decode(&asked)
			_ = json.NewEncoder(w).Encode(map[string]any{"key": "tskey-auth-kTEST-abc"})
		default:
			http.NotFound(w, r)
		}
	}))
	defer api.Close()

	k := &DeviceKeys{ClientID: "cid", ClientSecret: "sec", Tag: "tag:desktop", API: api.URL}
	if err := k.Check(context.Background()); err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 2; i++ {
		key, err := k.Mint(context.Background(), "Aura AuraBox TV (stue)!")
		if err != nil || key != "tskey-auth-kTEST-abc" {
			t.Fatalf("mint: %q %v", key, err)
		}
	}
	if tokens != 1 || keys != 2 {
		t.Fatalf("token cached once, two keys: tokens=%d keys=%d", tokens, keys)
	}
	create := asked["capabilities"].(map[string]any)["devices"].(map[string]any)["create"].(map[string]any)
	if create["reusable"] != false || create["preauthorized"] != true || create["ephemeral"] != false {
		t.Fatalf("key must be single-use and pre-approved: %v", create)
	}
	if tags := create["tags"].([]any); len(tags) != 1 || tags[0] != "tag:desktop" {
		t.Fatalf("tags: %v", tags)
	}
	if asked["expirySeconds"].(float64) != 600 || asked["description"] != "Aura AuraBox TV stue" {
		t.Fatalf("expiry/description: %v", asked)
	}

	bad := &DeviceKeys{ClientID: "cid", ClientSecret: "wrong", Tag: "tag:desktop", API: api.URL}
	if err := bad.Check(context.Background()); err == nil || !strings.Contains(err.Error(), "not accepted") {
		t.Fatalf("wrong secret should fail: %v", err)
	}
	if _, err := (&DeviceKeys{ClientID: "cid", ClientSecret: "sec", Tag: "aurabox", API: api.URL}).Mint(context.Background(), "x"); err == nil {
		t.Fatal("a tag without the tag: prefix must be refused")
	}
	if _, err := (&DeviceKeys{Tag: "tag:desktop"}).Mint(context.Background(), "x"); err != ErrNoOAuth {
		t.Fatalf("no client: %v", err)
	}
}

func TestDeviceKeysRejectLegacyAppTags(t *testing.T) {
	for _, tag := range []string{"tag:auraamp", "tag:aurabox", "tag:aurahome", "tag:auraremote"} {
		keys := DeviceKeys{Tag: tag}
		if err := keys.Check(context.Background()); err == nil || err == ErrNoOAuth {
			t.Errorf("OAuth check did not reject the legacy tag %q: %v", tag, err)
		}
		if _, err := keys.Mint(context.Background(), "fixture"); err == nil || err == ErrNoOAuth {
			t.Errorf("key mint did not reject the legacy tag %q: %v", tag, err)
		}
	}
}
