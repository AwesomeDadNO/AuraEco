package web

import (
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"net/http"
	"strings"
	"testing"
)

func TestProfileDispatchPersistsAndEnforcesGrants(t *testing.T) {
	s, h, _, phone := connectServer(t)
	_, err := s.store.Update(func(c *config.Config) error {
		d := c.Devices["phone-1"]
		d.SyncProfiles = []string{"p_child"}
		d.CanManageProfiles = false
		c.Devices["phone-1"] = d
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	dispatch := func(profile string) int {
		body := `{"senderId":"forged","targetId":"core","module":"media","action":"watchlist","payload":{"profileId":"` + profile + `","mediaId":"tmdb:movie:42","mediaType":"movie","saved":true}}`
		return send(h, "POST", "/api/auraconnect/dispatch", "192.168.1.20:5000", "192.168.1.2:8989", body, "Authorization", "Bearer "+phone).Code
	}
	if got := dispatch("p_child"); got != http.StatusAccepted {
		t.Fatalf("allowed dispatch: %d", got)
	}
	if got := dispatch("p_admin"); got != http.StatusForbidden {
		t.Fatalf("cross-profile dispatch: %d", got)
	}
	w := send(h, "GET", "/api/v1/profiles/p_child/state", "192.168.1.20:5000", "192.168.1.2:8989", "", "Authorization", "Bearer "+phone)
	if w.Code != 200 || !strings.Contains(w.Body.String(), "tmdb:movie:42") {
		t.Fatalf("profile read: %d %s", w.Code, w.Body.String())
	}
	w = send(h, "GET", "/api/v1/profiles/p_admin/state", "192.168.1.20:5000", "192.168.1.2:8989", "", "Authorization", "Bearer "+phone)
	if w.Code != http.StatusForbidden {
		t.Fatalf("cross-profile read: %d", w.Code)
	}
}
