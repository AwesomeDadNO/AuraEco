package web

import (
	"encoding/json"
	"net/http"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/database"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/energy"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"
)

func TestDNSFilterModule(t *testing.T) {
	s, _ := securityServer(t)
	db, err := database.Open(filepath.Join(t.TempDir(), "auracore.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	s.db, s.home, s.energy = db, home.New(s.store), energy.New(s.store)
	// No downloads and no port 53 in a test: no lists, a free port.
	raw := json.RawMessage(`{"listen":"127.0.0.1:0","upstreams":["127.0.0.1:1"],"lists":[]}`)
	if err := s.store.SaveModuleSettings("dns", nil, raw); err != nil {
		t.Fatal(err)
	}
	s.startCore()
	if s.kernel == nil {
		t.Fatal("the core did not start")
	}
	mux := http.NewServeMux()
	s.registerCoreRoutes(mux)
	s.registerSecurityRoutes(mux)
	h := securityHeaders(mux)
	admin := func(method, path, body string) (int, string) {
		w := send(h, method, path, "127.0.0.1:1", "localhost:8989", body, "Content-Type", "application/json")
		return w.Code, w.Body.String()
	}

	if code, _ := admin("GET", "/api/v1/dns", ""); code != 404 {
		t.Fatalf("the filter is off on a new install, got %d", code)
	}
	if code, out := admin("PUT", "/api/v1/modules/dns", `{"enabled":true}`); code != 200 {
		t.Fatalf("switch on: %d %s", code, out)
	}
	if w := send(h, "GET", "/api/v1/dns", "192.168.1.20:1", "core:8989", ""); w.Code != 401 {
		t.Fatalf("the filter is admin only: %d", w.Code)
	}
	deadline := time.Now().Add(3 * time.Second)
	for s.dnsFilter().Status().Listening == "" && time.Now().Before(deadline) {
		time.Sleep(20 * time.Millisecond)
	}
	code, out := admin("GET", "/api/v1/dns", "")
	if code != 200 || !strings.Contains(out, `"listening":"127.0.0.1:0"`) {
		t.Fatalf("status: %d %s", code, out)
	}

	cfg := `{"listen":"127.0.0.1:0","upstreams":["127.0.0.1:1"],"lists":[],"block":[" https://Tracker.Example/ads ",""],"allow":[]}`
	if code, out := admin("PUT", "/api/v1/dns/settings", cfg); code != 200 || !strings.Contains(out, `"block":["tracker.example"]`) {
		t.Fatalf("save: %d %s", code, out)
	}
	if code, _ := admin("PUT", "/api/v1/dns/settings", `{"upstreams":["dns.example"]}`); code != 400 {
		t.Fatalf("a bad upstream was saved: %d", code)
	}
	if code, out := admin("GET", "/api/v1/dns/check?name=x.tracker.example", ""); code != 200 || !strings.Contains(out, `"blocked":true`) || !strings.Contains(out, `"list":"custom"`) {
		t.Fatalf("check: %d %s", code, out)
	}
	if code, out := admin("PUT", "/api/v1/dns/devices", `{"ip":"192.168.1.50","name":"Kid tablet","mode":"strict"}`); code != 200 || !strings.Contains(out, `"mode":"strict"`) {
		t.Fatalf("device: %d %s", code, out)
	}
	if code, _ := admin("PUT", "/api/v1/dns/devices", `{"ip":"nope","mode":"strict"}`); code != 400 {
		t.Fatalf("a bad address was saved: %d", code)
	}
	// Kept: the settings survive (as the module's own settings).
	_, saved := s.store.ModuleSettings("dns")
	if !strings.Contains(string(saved), "Kid tablet") || !strings.Contains(string(saved), "tracker.example") {
		t.Fatalf("not stored: %s", saved)
	}
	if code, out := admin("GET", "/api/v1/security", ""); code != 200 || !strings.Contains(out, `"id":"dns"`) {
		t.Fatalf("security page: %d %s", code, out)
	}
	if code, out := admin("GET", "/api/v1/dns/queries", ""); code != 200 || !strings.Contains(out, `"queries":[]`) {
		t.Fatalf("queries: %d %s", code, out)
	}
	if code, _ := admin("PUT", "/api/v1/modules/dns", `{"enabled":false}`); code != 200 {
		t.Fatal("switch off")
	}
	deadline = time.Now().Add(3 * time.Second)
	for s.dnsFilter().Status().Listening != "" && time.Now().Before(deadline) {
		time.Sleep(20 * time.Millisecond)
	}
	if st := s.dnsFilter().Status(); st.Listening != "" {
		t.Fatalf("still answering after the switch went off: %+v", st)
	}
}
