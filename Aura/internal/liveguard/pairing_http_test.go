package liveguard

import (
	"crypto/tls"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestPairingQuarantinesRepeatedInvalidProofs(t *testing.T) {
	p := &PairingHTTPS{}
	claim := func(address string) int {
		r := httptest.NewRequest(http.MethodPost, "https://core/pair", strings.NewReader("{} trailing"))
		r.RemoteAddr = address
		w := httptest.NewRecorder()
		p.claim(w, r)
		return w.Code
	}
	for i := 0; i < 3; i++ {
		if got := claim("192.168.1.10:1234"); got != http.StatusBadRequest {
			t.Fatalf("attempt %d: %d", i, got)
		}
	}
	if got := claim("192.168.1.10:5678"); got != http.StatusTooManyRequests {
		t.Fatalf("quarantined IP changed port: %d", got)
	}
	if got := claim("192.168.1.11:1234"); got != http.StatusBadRequest {
		t.Fatalf("unrelated IP blocked: %d", got)
	}
}

func TestPairingQuarantineExpiresAndBoundsMemory(t *testing.T) {
	p := &PairingHTTPS{failures: map[string]pairingFailures{"old": {count: 3, expires: time.Now().Add(-time.Second)}}}
	if !p.allowPairingPeer("old") {
		t.Fatal("expired quarantine remains")
	}
	for i := 0; i < 4096; i++ {
		p.recordPairingResult(string(rune(i+1)), false)
	}
	if p.allowPairingPeer("new peer") {
		t.Fatal("unbounded peer admission")
	}
	p.recordPairingResult("new peer", false)
	if len(p.failures) != 4096 {
		t.Fatalf("unbounded failures: %d", len(p.failures))
	}
	p.recordPairingResult(string(rune(1)), true)
	if !p.allowPairingPeer("new peer") {
		t.Fatal("successful peer did not release state")
	}
}

type pairingTestConn struct{ net.Conn }

func (pairingTestConn) RemoteAddr() net.Addr {
	return &net.TCPAddr{IP: net.ParseIP("192.168.1.20"), Port: 1234}
}
func TestPairingQuarantinesFailedTLSHandshakes(t *testing.T) {
	p := &PairingHTTPS{}
	for i := 0; i < 3; i++ {
		client, server := net.Pipe()
		conn := tls.Server(pairingTestConn{server}, &tls.Config{MinVersion: tls.VersionTLS13})
		p.observeConnection(conn, http.StateClosed)
		server.Close()
		client.Close()
	}
	if p.allowPairingPeer("192.168.1.20") {
		t.Fatal("failed TLS handshakes bypass quarantine")
	}
}

func TestPairingQuarantineEmitsOneSecurityEvent(t *testing.T) {
	endpoint := &DeviceHTTPS{}
	count := 0
	endpoint.SetSecurityObserver(func(kind, from, detail string) {
		count++
		if kind != "pairing_quarantined" || from != "192.168.1.5" {
			t.Fatalf("unexpected event %s %s", kind, from)
		}
	})
	p := &PairingHTTPS{endpoint: endpoint}
	for i := 0; i < 8; i++ {
		p.recordPairingResult("192.168.1.5", false)
	}
	if count != 1 {
		t.Fatalf("quarantine emitted %d events", count)
	}
}
