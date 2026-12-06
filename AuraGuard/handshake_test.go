package auraguard

import (
	"crypto/ed25519"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"math/big"
	"net"
	"testing"
	"time"
)

func testCertificate(t *testing.T, name string, usage x509.ExtKeyUsage) (tls.Certificate, *x509.CertPool) {
	t.Helper()
	pub, priv, err := ed25519.GenerateKey(nil)
	if err != nil {
		t.Fatal(err)
	}
	template := &x509.Certificate{
		SerialNumber: big.NewInt(1), DNSNames: []string{name},
		NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour),
		KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{usage},
	}
	der, err := x509.CreateCertificate(rand.Reader, template, template, pub, priv)
	if err != nil {
		t.Fatal(err)
	}
	leaf, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatal(err)
	}
	roots := x509.NewCertPool()
	roots.AddCert(leaf)
	return tls.Certificate{Certificate: [][]byte{der}, PrivateKey: priv, Leaf: leaf}, roots
}

func TestHybridHandshake(t *testing.T) {
	const host = "core.example"
	serverCert, roots := testCertificate(t, host, x509.ExtKeyUsageServerAuth)
	clientCert, clientRoots := testCertificate(t, "device.example", x509.ExtKeyUsageClientAuth)
	revoked := errors.New("revoked device")
	for _, name := range []string{"valid", "wrong pin", "wrong host", "missing client", "classical only", "revoked client"} {
		t.Run(name, func(t *testing.T) {
			serverConfig, err := ServerTLS(serverCert, clientRoots, func(*x509.Certificate) error {
				if name == "revoked client" {
					return revoked
				}
				return nil
			})
			if err != nil {
				t.Fatal(err)
			}
			clientConfig, err := ClientTLS(clientCert, roots, host, PublicKeyPin(serverCert.Leaf))
			if err != nil {
				t.Fatal(err)
			}
			switch name {
			case "wrong pin":
				clientConfig.VerifyConnection = verifyPin(PublicKeyPin(clientCert.Leaf))
			case "wrong host":
				clientConfig.ServerName = "other.example"
			case "missing client":
				clientConfig.Certificates = nil
			case "classical only":
				clientConfig.CurvePreferences = []tls.CurveID{tls.X25519}
			}
			a, b := net.Pipe()
			defer a.Close()
			defer b.Close()
			deadline := time.Now().Add(3 * time.Second)
			_ = a.SetDeadline(deadline)
			_ = b.SetDeadline(deadline)
			serverResult := make(chan error, 1)
			serverState := make(chan tls.ConnectionState, 1)
			go func() {
				defer b.Close()
				server := tls.Server(b, serverConfig)
				serverResult <- server.Handshake()
				serverState <- server.ConnectionState()
			}()
			client := tls.Client(a, clientConfig)
			clientErr := client.Handshake()
			if clientErr == nil && (name == "missing client" || name == "revoked client") {
				var discard [1]byte
				_, clientErr = client.Read(discard[:])
			}
			serverErr := <-serverResult
			if name == "valid" {
				if clientErr != nil || serverErr != nil {
					t.Fatalf("valid connection: client=%v server=%v", clientErr, serverErr)
				}
				testTLSExportedEpoch(t, client.ConnectionState(), <-serverState)
			} else if serverErr == nil || clientErr == nil {
				t.Fatalf("server accepted %s", name)
			}
			if name == "revoked client" && !errors.Is(serverErr, revoked) {
				t.Fatalf("expected revocation error, got %v", serverErr)
			}
			if name == "wrong pin" && !errors.Is(clientErr, ErrPeerPin) {
				t.Fatalf("expected pin error, got %v", clientErr)
			}
		})
	}
}

func testTLSExportedEpoch(t *testing.T, clientState, serverState tls.ConnectionState) {
	t.Helper()
	client, err := epochSessionFromTLS(clientState, false)
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()
	server, err := epochSessionFromTLS(serverState, true)
	if err != nil {
		t.Fatal(err)
	}
	defer server.Close()
	now := time.Now()
	for _, peer := range []*epochSession{client, server} {
		if err := peer.prepare(1, now); err != nil {
			t.Fatal(err)
		}
		if err := peer.activate(1, now); err != nil {
			t.Fatal(err)
		}
	}
	record, err := client.seal([]byte("tls bound"), nil)
	if err != nil {
		t.Fatal(err)
	}
	if opened, err := server.open(record, nil, now); err != nil || string(opened) != "tls bound" {
		t.Fatalf("record bound to shared TLS handshake: %q %v", opened, err)
	}
}
