package web

import (
	"net/http"
	"path/filepath"
	"strings"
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
	check(http.MethodGet, "/api/v1/sync/state", tv, "", http.StatusOK)
	check(http.MethodGet, "/api/v1/sync/state", tv, "", http.StatusForbidden, "X-Profile-ID", "p_family")
	check(http.MethodGet, "/api/v1/sync/profile/p_family/state", tv, "", http.StatusForbidden)
	check(http.MethodGet, "/api/v1/photos", tv, "", http.StatusForbidden, "X-Profile-ID", "p_family")
	check(http.MethodGet, "/api/v1/sync/manage/profiles", tv, "", http.StatusForbidden)
	change(`{"profiles":["p_family"],"manage_profiles":true}`, http.StatusOK)
	if result := check(http.MethodGet, "/api/v1/sync/watchlist", tv, "", http.StatusOK); !strings.Contains(result, `"profile_id":"p_family"`) {
		t.Fatalf("device default did not follow its grant: %s", result)
	}
	check(http.MethodGet, "/api/v1/sync/profile/p_family/state", tv, "", http.StatusOK)
	check(http.MethodGet, "/api/v1/sync/profile/p_family/state?profile_id=p_admin", tv, "", http.StatusBadRequest)
	check(http.MethodGet, "/api/v1/photos", tv, "", http.StatusOK, "X-Profile-ID", "p_family")
	check(http.MethodGet, "/api/v1/sync/manage/profiles", tv, "", http.StatusOK)
	check(http.MethodGet, "/api/v1/photos", phone, "", http.StatusForbidden, "X-Profile-ID", "p_family")
	change(`{"profiles":[],"manage_profiles":false}`, http.StatusOK)
	check(http.MethodGet, "/api/v1/sync/state", tv, "", http.StatusForbidden)
	check(http.MethodGet, "/api/v1/photos", tv, "", http.StatusForbidden)
	_, err = s.store.Update(func(c *config.Config) error {
		c.Security.RequireTLS = true
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	check(http.MethodGet, "/api/v1/sync/state", phone, "", http.StatusUpgradeRequired)
	check(http.MethodGet, "/api/v1/photos", phone, "", http.StatusUpgradeRequired)
}
