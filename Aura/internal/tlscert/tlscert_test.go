package tlscert

import (
	"crypto/tls"
	"crypto/x509"
	"errors"
	"io"
	"net"
	"net/http"
	"testing"
)

func TestPinSurvivesRestartAndPinnedClientConnects(t *testing.T) {
	dir := t.TempDir()
	m, err := Open(dir, "Test")
	if err != nil {
		t.Fatal(err)
	}
	again, err := Open(dir, "Test")
	if err != nil || again.Pin() != m.Pin() {
		t.Fatalf("pin changed after restart: %v", err)
	}
	ln, err := tls.Listen("tcp", "127.0.0.1:0", m.TLSConfig())
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	go http.Serve(ln, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { io.WriteString(w, "ok") }))

	client := func(pin string) *http.Client {
		return &http.Client{Transport: &http.Transport{TLSClientConfig: &tls.Config{
			InsecureSkipVerify: true, // the pin below is the check, as the Aura apps do it
			VerifyPeerCertificate: func(raw [][]byte, _ [][]*x509.Certificate) error {
				c, err := x509.ParseCertificate(raw[0])
				if err != nil || PinOf(c) != pin {
					return errors.New("pin mismatch")
				}
				return nil
			}}}}
	}
	url := "https://" + ln.Addr().String() + "/"
	if r, err := client(m.Pin()).Get(url); err != nil || r.StatusCode != 200 {
		t.Fatalf("pinned client: %v", err)
	}
	if _, err := client("AAAA").Get(url); err == nil {
		t.Fatal("a wrong pin was accepted")
	}
	// The certificate covers this machine's loopback address, so ordinary verification of the name works too.
	c, _ := m.current()
	if err := c.Leaf.VerifyHostname("127.0.0.1"); err != nil {
		t.Fatal(err)
	}
	if ip := net.ParseIP("127.0.0.1"); !c.Leaf.IPAddresses[0].Equal(ip) && c.Leaf.VerifyHostname("localhost") != nil {
		t.Fatal("localhost not covered")
	}
}
