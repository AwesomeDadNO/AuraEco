package aurasync

import (
	"crypto/sha256"
	"encoding/hex"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"testing"
)

func TestHashedTokenIsAccepted(t *testing.T) {
	sum := sha256.Sum256([]byte("secret-token"))
	svc, err := New(filepath.Join(t.TempDir(), "sync.db"), func() Config {
		return Config{Enabled: true, Tokens: map[string]string{"sha256:" + hex.EncodeToString(sum[:]): "p_anna"}}
	}, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer svc.Close()
	var got string
	h := svc.authorize(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		got, _ = r.Context().Value(profileContextKey{}).(string)
	}))
	for token, want := range map[string]string{"secret-token": "p_anna", "wrong": ""} {
		got = ""
		r := httptest.NewRequest("GET", "/api/v1/sync/state", nil)
		r.Header.Set("Authorization", "Bearer "+token)
		h.ServeHTTP(httptest.NewRecorder(), r)
		if got != want {
			t.Errorf("token %q: profile %q, want %q", token, got, want)
		}
	}
}
