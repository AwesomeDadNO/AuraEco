package web

import (
	"net/http"
	"path/filepath"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/database"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/guard"
)

func TestDeviceProfileAccess(t *testing.T) {
	s, h, tv, phone := connectServer(t)
	db, err := database.Open(filepath.Join(t.TempDir(), "core.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	s.db = db
	s.guard, err = guard.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	if err := s.db.SaveUserProfile(t.Context(), database.UserProfile{ProfileID: "p_family", Name: "Family"}); err != nil {
		t.Fatal(err)
	}
	check := func(method, path, token, body string, want int, headers ...string) string {
		t.Helper()
		w := photoRequest(h, method, path, token, []byte(body), headers...)
		if w.Code != want {
			t.Fatalf("%s %s returned %d, expected %d: %s", method, path, w.Code, want, w.Body.String())
		}
		return w.Body.String()
	}
	change := func(body string, want int) {
		t.Helper()
		check(http.MethodPut, "/api/v1/admin/devices/tv-1/profiles", "", body, want,
			"Cookie", "auracore_session="+s.sessions.Create(), "X-Aura-Profile-Management", "1")
	}

	check(http.MethodGet, "/api/auraconnect/hello", tv, "", http.StatusOK)
	check(http.MethodGet, "/api/auraconnect/snapshot", tv, "", http.StatusOK)
	check(http.MethodGet, "/api/v1/photos", tv, "", http.StatusForbidden, "X-Profile-ID", "p_family")

	change(`{"profiles":["p_family"],"manage_profiles":true}`, http.StatusOK)
	check(http.MethodGet, "/api/v1/photos", tv, "", http.StatusOK, "X-Profile-ID", "p_family")
	check(http.MethodGet, "/api/v1/photos", phone, "", http.StatusForbidden, "X-Profile-ID", "p_family")

	change(`{"profiles":[],"manage_profiles":false}`, http.StatusOK)
	check(http.MethodGet, "/api/v1/photos", tv, "", http.StatusForbidden)

	_, err = s.store.Update(func(c *config.Config) error {
		c.Security.RequireTLS = true
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	check(http.MethodGet, "/api/auraconnect/snapshot", phone, "", http.StatusUpgradeRequired)
	check(http.MethodGet, "/api/v1/photos", phone, "", http.StatusUpgradeRequired)
}
