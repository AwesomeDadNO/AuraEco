package web

import (
	"encoding/json"
	"net/http"
	"strings"
	"testing"
)

// app is an Aura app talking to AMC with its own token (no cookies).
func (h *harness) app(method, path, token string, body any) (int, map[string]any) {
	h.t.Helper()
	var rd *strings.Reader
	if body != nil {
		b, _ := json.Marshal(body)
		rd = strings.NewReader(string(b))
	} else {
		rd = strings.NewReader("")
	}
	req, _ := http.NewRequest(method, h.ts.URL+path, rd)
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		h.t.Fatal(err)
	}
	defer resp.Body.Close()
	var out map[string]any
	json.NewDecoder(resp.Body).Decode(&out)
	return resp.StatusCode, out
}

func TestPairPhoneThenPhoneInvitesTV(t *testing.T) {
	h := newHarness(t)
	h.setupAdmin()
	h.srv.Link().EnsureIdentity()

	// Public info lets an app confirm it found AMC.
	_, info := h.app("GET", "/api/link/info", "", nil)
	if info["type"] != "SERVER" || !strings.HasPrefix(info["server_id"].(string), "amc-") {
		t.Fatalf("info %v", info)
	}

	// Admin opens a code on the AMC page.
	code, out := h.do("POST", "/api/devices/code", map[string]string{})
	if code != 200 {
		t.Fatalf("admin code: %d %v", code, out)
	}
	adminCode := out["code"].(map[string]any)["code"].(string)

	// Wrong code is refused.
	if code, out := h.app("POST", "/api/link/claim", "", map[string]string{"code": "000000", "device_id": "phone-1", "name": "Pixel", "type": "PHONE"}); code != 403 || out["error"] != "wrong_code" {
		t.Fatalf("wrong code: %d %v", code, out)
	}

	// The phone pairs.
	code, out = h.app("POST", "/api/link/claim", "", map[string]string{"code": adminCode, "device_id": "phone-1", "name": "Pixel", "type": "PHONE"})
	if code != 200 {
		t.Fatalf("claim: %d %v", code, out)
	}
	phoneToken := out["token"].(string)
	if dev := out["device"].(map[string]any); dev["can_invite"] != true {
		t.Fatalf("phone device %v", dev)
	}

	// The admin page sees it, with the code marked as used.
	_, list := h.do("GET", "/api/devices", nil)
	if c := list["code"].(map[string]any); c["claimed_name"] != "Pixel" {
		t.Fatalf("code view %v", c)
	}
	if devs := list["devices"].([]any); len(devs) != 1 || devs[0].(map[string]any)["paired_via_name"] != "Admin-siden" {
		t.Fatalf("devices %v", devs)
	}
	if b, _ := json.Marshal(list); strings.Contains(string(b), phoneToken) {
		t.Fatal("token leaked to admin page")
	}

	// The phone asks for a code for the TV...
	code, out = h.app("POST", "/api/link/invite", phoneToken, nil)
	if code != 200 {
		t.Fatalf("invite: %d %v", code, out)
	}
	tvCode := out["code"].(string)

	// ...and the TV pairs with it.
	code, out = h.app("POST", "/api/link/claim", "", map[string]string{"code": tvCode, "device_id": "tv-1", "name": "Stue-TV", "type": "TV"})
	if code != 200 {
		t.Fatalf("tv claim: %d %v", code, out)
	}
	tvToken := out["token"].(string)

	code, out = h.app("GET", "/api/link/me", tvToken, nil)
	if code != 200 || out["device"].(map[string]any)["name"] != "Stue-TV" {
		t.Fatalf("me: %d %v", code, out)
	}
	_, list = h.do("GET", "/api/devices", nil)
	var tv map[string]any
	for _, d := range list["devices"].([]any) {
		if d.(map[string]any)["id"] == "tv-1" {
			tv = d.(map[string]any)
		}
	}
	if tv["paired_via_name"] != "Pixel" || tv["can_invite"] != false || tv["last_seen"] == nil {
		t.Fatalf("tv view %v", tv)
	}

	// A TV cannot invite until the admin allows it.
	if code, out := h.app("POST", "/api/link/invite", tvToken, nil); code != 403 || out["error"] != "not_allowed" {
		t.Fatalf("tv invite: %d %v", code, out)
	}
	h.do("POST", "/api/devices/tv-1/invite", map[string]bool{"can_invite": true})
	if code, _ := h.app("POST", "/api/link/invite", tvToken, nil); code != 200 {
		t.Fatalf("allowed tv invite: %d", code)
	}

	// The admin removes the TV: its token stops working.
	h.do("POST", "/api/devices/tv-1/remove", map[string]string{})
	if code, out := h.app("GET", "/api/link/me", tvToken, nil); code != 401 || out["error"] != "unpaired" {
		t.Fatalf("removed tv: %d %v", code, out)
	}

	// The phone unpairs itself.
	if code, _ := h.app("DELETE", "/api/link/me", phoneToken, nil); code != 200 {
		t.Fatalf("forget: %d", code)
	}
	if code, _ := h.app("GET", "/api/link/me", phoneToken, nil); code != 401 {
		t.Fatalf("forgotten phone: %d", code)
	}
}

func TestLinkAPIGuards(t *testing.T) {
	h := newHarness(t)
	if code, _ := h.app("GET", "/api/link/me", "", nil); code != 401 {
		t.Fatalf("no token: %d", code)
	}
	if code, _ := h.app("GET", "/api/link/me", "amc_nope", nil); code != 401 {
		t.Fatalf("bad token: %d", code)
	}
	// Admin endpoints need the admin session, not a device token.
	if code, _ := h.app("GET", "/api/devices", "amc_nope", nil); code != 401 {
		t.Fatalf("devices without admin: %d", code)
	}
	if code, out := h.app("POST", "/api/link/claim", "", map[string]string{"code": "123456", "device_id": "x y", "name": "n", "type": "PHONE"}); code != 400 || out["error"] != "bad_device" {
		t.Fatalf("bad device: %d %v", code, out)
	}
	// Repeated wrong codes from one address are slowed down.
	var last int
	for i := 0; i < 11; i++ {
		last, _ = h.app("POST", "/api/link/claim", "", map[string]string{"code": "000000", "device_id": "p", "name": "n", "type": "PHONE"})
	}
	if last != 429 {
		t.Fatalf("no rate limit: %d", last)
	}
}

func TestServerNameSetting(t *testing.T) {
	h := newHarness(t)
	h.setupAdmin()
	h.srv.Link().EnsureIdentity()
	dir := t.TempDir()
	if code, out := h.do("PUT", "/api/settings", map[string]any{"server_name": "  ", "music_dir": dir}); code != 400 || out["errors"].(map[string]any)["server_name"] == nil {
		t.Fatalf("empty name: %d %v", code, out)
	}
	if code, _ := h.do("PUT", "/api/settings", map[string]any{"server_name": "Musikk i kjelleren", "music_dir": dir}); code != 200 {
		t.Fatalf("save: %d", code)
	}
	if _, info := h.app("GET", "/api/link/info", "", nil); info["server_name"] != "Musikk i kjelleren" {
		t.Fatalf("info %v", info)
	}
	// Omitting the name leaves it unchanged.
	h.do("PUT", "/api/settings", map[string]any{"music_dir": dir})
	if h.srv.store.Get().ServerName != "Musikk i kjelleren" {
		t.Fatal("name cleared")
	}
}
