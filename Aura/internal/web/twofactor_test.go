package web

import (
	"encoding/json"
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
)

func TestTwoFactorLogin(t *testing.T) {
	s, _ := securityServer(t)
	mux := http.NewServeMux()
	mux.HandleFunc("POST /api/v1/login", s.login)
	mux.Handle("GET /api/v1/settings", s.requireAdmin(s.getSettings))
	mux.Handle("POST /api/v1/admin/2fa/start", s.requireAdmin(s.twoFactorStart))
	mux.Handle("POST /api/v1/admin/2fa/confirm", s.requireAdmin(s.twoFactorConfirm))
	mux.Handle("POST /api/v1/admin/2fa/off", s.requireAdmin(s.twoFactorOff))
	h := securityHeaders(mux)
	local := func(method, path, body string) (int, string) {
		w := send(h, method, path, "127.0.0.1:1", "localhost:8989", body, "Content-Type", "application/json")
		return w.Code, w.Body.String()
	}
	login := func(from, code string) (int, string) {
		body, _ := json.Marshal(map[string]string{"username": "admin", "password": "riktig-passord", "code": code})
		w := send(h, "POST", "/api/v1/login", from+":1", "core:8989", string(body), "Content-Type", "application/json")
		return w.Code, w.Body.String()
	}

	// Turn it on: a secret, then the first code confirms it.
	code, out := local("POST", "/api/v1/admin/2fa/start", "")
	var start struct{ Secret, URI string }
	_ = json.Unmarshal([]byte(out), &start)
	if code != 200 || start.Secret == "" || !strings.HasPrefix(start.URI, "otpauth://totp/") {
		t.Fatalf("start: %d %s", code, out)
	}
	if code, _ := local("POST", "/api/v1/admin/2fa/confirm", `{"code":"000000"}`); code != 400 {
		t.Fatalf("a wrong first code turned it on: %d", code)
	}
	now, _ := auth.TOTPCode(start.Secret, auth.TOTPCounter(time.Now()))
	code, out = local("POST", "/api/v1/admin/2fa/confirm", `{"code":"`+now+`"}`)
	var conf struct {
		Recovery []string `json:"recovery_codes"`
	}
	_ = json.Unmarshal([]byte(out), &conf)
	if code != 200 || len(conf.Recovery) != recoveryCodeCount {
		t.Fatalf("confirm: %d %s", code, out)
	}

	// The settings never show the secret or the password hash.
	_, out = local("GET", "/api/v1/settings", "")
	if strings.Contains(out, start.Secret) || strings.Contains(out, "password_hash") || !strings.Contains(out, `"two_factor":true`) {
		t.Fatalf("settings show too much: %s", out)
	}

	// The password alone is not enough; the code that confirmed it cannot be used again.
	if code, out := login("192.168.1.30", ""); code != 401 || !strings.Contains(out, "code_needed") {
		t.Fatalf("no code: %d %s", code, out)
	}
	if code, _ := login("192.168.1.30", now); code != 401 {
		t.Fatalf("a used code logged in again: %d", code)
	}
	// A recovery code works once.
	if code, out := login("192.168.1.31", strings.ToLower(conf.Recovery[0])); code != 200 {
		t.Fatalf("recovery code: %d %s", code, out)
	}
	if code, _ := login("192.168.1.32", conf.Recovery[0]); code != 401 {
		t.Fatal("a recovery code worked twice")
	}
	if n := len(s.store.Get().Admin.RecoveryCodes); n != recoveryCodeCount-1 {
		t.Fatalf("%d recovery codes left", n)
	}
	// Wrong codes lock the address out like wrong passwords.
	for range 5 {
		login("192.168.1.33", "111111")
	}
	if code, _ := login("192.168.1.33", "111111"); code != http.StatusTooManyRequests {
		t.Fatalf("no lock-out after wrong codes: %d", code)
	}

	// Turning it off needs the password.
	if code, _ := local("POST", "/api/v1/admin/2fa/off", `{"password":"feil"}`); code != 403 {
		t.Fatalf("turned off with a wrong password: %d", code)
	}
	if code, _ := local("POST", "/api/v1/admin/2fa/off", `{"password":"riktig-passord"}`); code != 200 {
		t.Fatal("could not turn it off")
	}
	if code, _ := login("192.168.1.34", ""); code != 200 {
		t.Fatalf("password alone should work again: %d", code)
	}
}
