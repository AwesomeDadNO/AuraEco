package web

import (
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/guard"
)

func securityServer(t *testing.T) (*Server, http.Handler) {
	t.Helper()
	store, err := config.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	hash, salt, iter, _ := auth.HashPassword("riktig-passord")
	_, _ = store.Update(func(c *config.Config) error {
		c.SetupComplete = true
		c.Admin = &config.Admin{Username: "admin", PasswordHash: hash, Salt: salt, Iterations: iter}
		return nil
	})
	s := &Server{store: store, devices: auth.NewDeviceManager(store), sessions: auth.NewSessions(time.Hour), guard: guard.New(), seen: newDeviceSeen()}
	mux := http.NewServeMux()
	mux.Handle("GET /api/v1/settings", s.requireAdmin(s.getSettings))
	mux.Handle("PUT /api/v1/settings", s.requireAdmin(s.putSettings))
	mux.HandleFunc("POST /api/v1/login", s.login)
	mux.HandleFunc("POST /api/v1/link/claim", s.linkClaim)
	mux.HandleFunc("GET /{$}", s.serveIndex)
	return s, securityHeaders(mux)
}

func send(h http.Handler, method, path, remote, host, body string, hdr ...string) *httptest.ResponseRecorder {
	r := httptest.NewRequest(method, path, strings.NewReader(body))
	r.RemoteAddr, r.Host = remote, host
	for i := 0; i+1 < len(hdr); i += 2 {
		r.Header.Set(hdr[i], hdr[i+1])
	}
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	return w
}

func TestOnlyThisMachineIsTrustedWithoutPassword(t *testing.T) {
	_, h := securityServer(t)
	cases := []struct {
		name, remote, host string
		hdr                []string
		want               int
	}{
		{"this machine, localhost", "127.0.0.1:50000", "localhost:8989", nil, 200},
		{"this machine, ::1", "[::1]:50000", "[::1]:8989", nil, 200},
		{"another device pretending to be localhost", "192.168.1.50:50000", "localhost:8989", nil, 401},
		{"another device", "192.168.1.50:50000", "192.168.1.10:8989", nil, 401},
		{"DNS rebinding: a web page's name pointing at this machine", "127.0.0.1:50000", "evil.example:8989", nil, 401},
		{"a web page on another site", "127.0.0.1:50000", "localhost:8989", []string{"Sec-Fetch-Site", "cross-site", "Origin", "http://evil.example"}, 401},
	}
	for _, c := range cases {
		if w := send(h, "GET", "/api/v1/settings", c.remote, c.host, "", c.hdr...); w.Code != c.want {
			t.Errorf("%s: %d, want %d", c.name, w.Code, c.want)
		}
	}
	// A change from another site is refused even with a valid session.
	if w := send(h, "PUT", "/api/v1/settings", "127.0.0.1:50000", "localhost:8989", "{}", "Origin", "http://evil.example"); w.Code != 401 {
		t.Errorf("cross-site change: %d", w.Code)
	}
}

func TestLoginAndPairingLockOut(t *testing.T) {
	s, h := securityServer(t)
	from := "192.168.1.66:4000"
	for i := 0; i < 5; i++ {
		if w := send(h, "POST", "/api/v1/login", from, "core:8989", `{"username":"admin","password":"feil"}`); w.Code != 401 {
			t.Fatalf("wrong password %d: %d", i, w.Code)
		}
	}
	if w := send(h, "POST", "/api/v1/login", from, "core:8989", `{"username":"admin","password":"riktig-passord"}`); w.Code != http.StatusTooManyRequests {
		t.Fatalf("locked out, right password: %d", w.Code)
	}
	// Another address is not affected.
	if w := send(h, "POST", "/api/v1/login", "192.168.1.67:4000", "core:8989", `{"username":"admin","password":"riktig-passord"}`); w.Code != 200 {
		t.Fatalf("other address: %d %s", w.Code, w.Body)
	}

	code, _ := s.devices.NewCode("admin")
	for i := 0; i < 8; i++ {
		send(h, "POST", "/api/v1/link/claim", from, "core:8989", `{"code":"000000","device_id":"x","name":"x","type":"TV"}`)
	}
	if w := send(h, "POST", "/api/v1/link/claim", from, "core:8989", `{"code":"`+code.Code+`","device_id":"x","name":"x","type":"TV"}`); w.Code != http.StatusTooManyRequests {
		t.Fatalf("pairing after 8 wrong codes: %d", w.Code)
	}
	// Wrong codes from many addresses cancel the open code.
	code, _ = s.devices.NewCode("admin")
	for i := 0; i < 30; i++ {
		send(h, "POST", "/api/v1/link/claim", "10.0.0."+string(rune('1'+i%9))+":1", "core:8989", `{"code":"000001","device_id":"x","name":"x","type":"TV"}`)
	}
	if w := send(h, "POST", "/api/v1/link/claim", "192.168.1.99:1", "core:8989", `{"code":"`+code.Code+`","device_id":"y","name":"y","type":"TV"}`); w.Code != http.StatusForbidden {
		t.Fatalf("code should be cancelled: %d", w.Code)
	}
	kinds := map[string]bool{}
	for _, e := range s.guard.Recent() {
		kinds[e.Kind] = true
	}
	for _, k := range []string{"login_failed", "login_locked", "pairing_failed", "pairing_locked", "codes_cancelled"} {
		if !kinds[k] {
			t.Errorf("no %s event", k)
		}
	}
}

func TestSecurityHeaders(t *testing.T) {
	_, h := securityServer(t)
	w := send(h, "GET", "/", "127.0.0.1:1", "localhost:8989", "")
	for k, want := range map[string]string{"X-Content-Type-Options": "nosniff", "X-Frame-Options": "DENY", "Referrer-Policy": "no-referrer"} {
		if got := w.Header().Get(k); got != want {
			t.Errorf("%s: %q", k, got)
		}
	}
	if csp := w.Header().Get("Content-Security-Policy"); !strings.Contains(csp, "frame-ancestors 'none'") || !strings.Contains(csp, "script-src 'self'") {
		t.Errorf("admin page policy: %q", csp)
	}
}

func TestOnlyEncryptedConnections(t *testing.T) {
	s, _ := securityServer(t)
	s.TLSPort, s.TLSPin = 8990, "pin"
	code, _ := s.devices.NewCode("admin")
	token, _, err := s.devices.ClaimCode(code.Code, "tv-1", "Stue", "TV")
	if err != nil {
		t.Fatal(err)
	}
	mux := http.NewServeMux()
	mux.Handle("GET /api/v1/link/me", s.requireDevice(s.linkMe))
	get := func(remote string) int {
		r := httptest.NewRequest("GET", "/api/v1/link/me", nil)
		r.RemoteAddr = remote
		r.Header.Set("Authorization", "Bearer "+token)
		w := httptest.NewRecorder()
		mux.ServeHTTP(w, r)
		return w.Code
	}
	if c := get("192.168.1.20:4000"); c != 200 {
		t.Fatalf("plain HTTP while allowed: %d", c)
	}
	if enc, plain, _ := s.seen.counts(); enc != 0 || plain != 1 {
		t.Fatalf("seen: %d encrypted, %d plain", enc, plain)
	}
	_, _ = s.store.Update(func(c *config.Config) error { c.Security.RequireTLS = true; return nil })
	if c := get("192.168.1.20:4000"); c != http.StatusUpgradeRequired {
		t.Fatalf("plain HTTP when only encrypted is allowed: %d", c)
	}
	if c := get("100.101.102.103:4000"); c != 200 { // Tailscale is encrypted
		t.Fatalf("over Tailscale: %d", c)
	}
}
