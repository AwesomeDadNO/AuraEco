package web

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"auraguard"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

func codeTestServer(t *testing.T) (*Server, *httptest.Server) {
	t.Helper()
	s, _ := securityServer(t)
	_, err := s.store.Update(func(c *config.Config) error { c.ServerID = "core-fixture"; return nil })
	if err != nil {
		t.Fatal(err)
	}
	s.SetTLSStatus(8990, base64.StdEncoding.EncodeToString(make([]byte, 32)), "")
	mux := http.NewServeMux()
	mux.HandleFunc("POST /api/v1/link/code/start", s.codePairStart)
	mux.HandleFunc("POST /api/v1/link/code/finish", s.codePairFinish)
	server := httptest.NewServer(mux)
	t.Cleanup(server.Close)
	return s, server
}
func TestSixDigitCodeAuthenticatesHTTPSIdentityOverUntrustedBootstrap(t *testing.T) {
	s, server := codeTestServer(t)
	code, err := s.devices.NewAdminCode()
	if err != nil {
		t.Fatal(err)
	}
	identity, err := auraguard.VerifyPairingCode(context.Background(), server.URL, code.Code)
	if err != nil || identity.Pin != s.TLSPin || identity.ServerID != s.store.Get().ServerID || !strings.HasPrefix(identity.Address, "https://") {
		t.Fatalf("bootstrap failed: %v", err)
	}
	if !s.devices.PairingCodeActive(code.Code) {
		t.Fatal("identity verification prematurely consumed claim code")
	}
	wrong := "000000"
	if code.Code == wrong {
		wrong = "000001"
	}
	if _, err := auraguard.VerifyPairingCode(context.Background(), server.URL, wrong); err == nil {
		t.Fatal("wrong code authenticated server")
	}
}
func TestCodeExchangeRejectsReplayCancellationAndPendingFlood(t *testing.T) {
	s, _ := codeTestServer(t)
	code, _ := s.devices.NewAdminCode()
	start := func() auraguard.CodeChallenge {
		w := httptest.NewRecorder()
		r := httptest.NewRequest("POST", "http://core.local/api/v1/link/code/start", strings.NewReader("{}"))
		r.RemoteAddr = "192.168.1.8:1234"
		s.codePairStart(w, r)
		if w.Code != 200 {
			t.Fatalf("start status %d", w.Code)
		}
		var ch auraguard.CodeChallenge
		if err := json.Unmarshal(w.Body.Bytes(), &ch); err != nil {
			t.Fatal(err)
		}
		return ch
	}
	finish := func(answer auraguard.CodeAnswer) int {
		body, _ := json.Marshal(answer)
		w := httptest.NewRecorder()
		r := httptest.NewRequest("POST", "http://core.local/api/v1/link/code/finish", strings.NewReader(string(body)))
		r.RemoteAddr = "192.168.1.8:1234"
		s.codePairFinish(w, r)
		return w.Code
	}
	ch := start()
	_, answer, _ := auraguard.AnswerCodePairing(code.Code, ch)
	if finish(answer) != 200 || finish(answer) != 403 {
		t.Fatal("code-exchange replay not rejected")
	}
	ch = start()
	_, answer, _ = auraguard.AnswerCodePairing(code.Code, ch)
	s.devices.CancelCodes()
	if finish(answer) != 403 {
		t.Fatal("cancelled code accepted")
	}
	_, _ = s.devices.NewAdminCode()
	for range 4 {
		start()
	}
	w := httptest.NewRecorder()
	r := httptest.NewRequest("POST", "http://core.local/api/v1/link/code/start", strings.NewReader("{}"))
	r.RemoteAddr = "192.168.1.8:1234"
	s.codePairStart(w, r)
	if w.Code != 429 {
		t.Fatalf("pending flood status %d", w.Code)
	}
}
func TestEnableHTTPSAndPairingQRRemainAvailable(t *testing.T) {
	s, _ := securityServer(t)
	s.EnableHTTPS = func() error {
		s.SetTLSStatus(23456, base64.StdEncoding.EncodeToString(make([]byte, 32)), "")
		return nil
	}
	w := httptest.NewRecorder()
	r := httptest.NewRequest("PUT", "http://localhost/api/v1/security", strings.NewReader(`{"enable_https":true}`))
	s.putSecurity(w, r)
	if w.Code != 200 {
		t.Fatalf("enable HTTPS status %d", w.Code)
	}
	code, _ := s.devices.NewAdminCode()
	w = httptest.NewRecorder()
	r = httptest.NewRequest("POST", "http://core.local/api/v1/devices/code", nil)
	s.writePairingCode(w, r, &code)
	var result map[string]any
	_ = json.Unmarshal(w.Body.Bytes(), &result)
	if result["qr_png"] == nil || result["pairing_payload"] == nil {
		t.Fatal("pairing QR was omitted")
	}
}

func TestCodeBootstrapAcceptsInvitationsFromDifferentCreators(t *testing.T) {
	s, server := codeTestServer(t)
	first, err := s.devices.NewAdminCode()
	if err != nil {
		t.Fatal(err)
	}
	// Another creator's live code must not invalidate the administrator's invitation.
	_, err = s.devices.NewCode("other-creator")
	if err != nil {
		t.Fatal(err)
	}
	if _, err = auraguard.VerifyPairingCode(context.Background(), server.URL, first.Code); err != nil {
		t.Fatalf("earlier valid invitation rejected: %v", err)
	}
}
