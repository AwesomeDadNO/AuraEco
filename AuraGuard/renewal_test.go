package auraguard

import (
	"crypto"
	"crypto/ecdsa"
	"crypto/ed25519"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"net"
	"testing"
	"time"
)

func TestRenewDeviceCertificate(t *testing.T) {
	t.Run("Ed25519", func(t *testing.T) {
		_, signer, err := ed25519.GenerateKey(nil)
		if err != nil {
			t.Fatal(err)
		}
		testRenewDeviceCertificate(t, signer)
	})
	t.Run("P256", func(t *testing.T) {
		signer, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		if err != nil {
			t.Fatal(err)
		}
		testRenewDeviceCertificate(t, signer)
	})
}

func testRenewDeviceCertificate(t *testing.T, private crypto.Signer) {
	t.Helper()
	const host = "core.example"
	now := time.Now().Truncate(time.Second)
	ca, caSigner := testDeviceCA(t, now.Add(-23*time.Hour))
	serverCert, serverRoots := testCertificate(t, host, x509.ExtKeyUsageServerAuth)
	oldDER, err := issueDeviceCertificate(ca, caSigner, private.Public(), now.Add(-23*time.Hour))
	if err != nil {
		t.Fatal(err)
	}
	oldCert, err := x509.ParseCertificate(oldDER)
	if err != nil {
		t.Fatal(err)
	}
	registry := new(DeviceRegistry)
	pin := PublicKeyPin(oldCert)
	if err := registry.Register(pin); err != nil {
		t.Fatal(err)
	}
	deviceRoots := x509.NewCertPool()
	deviceRoots.AddCert(ca)
	serverConfig, err := ServerTLS(serverCert, deviceRoots, registry.Authorize)
	if err != nil {
		t.Fatal(err)
	}
	clientConfig, err := ClientTLS(tls.Certificate{Certificate: [][]byte{oldDER}, PrivateKey: private},
		serverRoots, host, PublicKeyPin(serverCert.Leaf))
	if err != nil {
		t.Fatal(err)
	}
	a, b := net.Pipe()
	defer a.Close()
	defer b.Close()
	deadline := time.Now().Add(3 * time.Second)
	_ = a.SetDeadline(deadline)
	_ = b.SetDeadline(deadline)
	client, server := tls.Client(a, clientConfig), tls.Server(b, serverConfig)
	result := make(chan error, 1)
	go func() { result <- server.Handshake() }()
	if err := client.Handshake(); err != nil {
		t.Fatal(err)
	}
	if err := <-result; err != nil {
		t.Fatal(err)
	}
	if _, err := registry.RenewCertificate(server, ca, caSigner); !errors.Is(err, ErrTLSConfig) {
		t.Fatalf("untracked connection: %v", err)
	}
	cleanup, err := registry.Track(server)
	if err != nil {
		t.Fatal(err)
	}
	defer cleanup()

	der, err := registry.RenewCertificate(server, ca, caSigner)
	if err != nil {
		t.Fatal(err)
	}
	renewed, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatal(err)
	}
	if PublicKeyPin(renewed) != pin || !renewed.NotAfter.After(oldCert.NotAfter) {
		t.Fatal("renewal changed the identity or did not extend expiry")
	}
	clientConfig.Certificates[0].Certificate = [][]byte{der}
	runPairedHandshake(t, clientConfig, serverConfig)
	if _, err := registry.renewCertificate(server, ca, caSigner, oldCert.NotAfter); !errors.Is(err, ErrDeviceCertificateExpired) {
		t.Fatalf("expired certificate: %v", err)
	}
	if err := registry.Revoke(pin); err != nil {
		t.Fatal(err)
	}
	if _, err := registry.RenewCertificate(server, ca, caSigner); !errors.Is(err, ErrRevokedDevice) {
		t.Fatalf("revoked certificate: %v", err)
	}
}
