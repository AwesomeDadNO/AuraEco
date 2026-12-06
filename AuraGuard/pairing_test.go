package auraguard

import (
	"bytes"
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

func TestQRPairing(t *testing.T) {
	t.Run("Ed25519", func(t *testing.T) {
		_, signer, err := ed25519.GenerateKey(nil)
		if err != nil {
			t.Fatal(err)
		}
		testQRPairing(t, signer)
	})
	t.Run("P256", func(t *testing.T) {
		signer, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		if err != nil {
			t.Fatal(err)
		}
		testQRPairing(t, signer)
	})
}

func testQRPairing(t *testing.T, signer crypto.Signer) {
	t.Helper()
	const host = "core.example"
	cert, roots := testCertificate(t, host, x509.ExtKeyUsageServerAuth)
	registry := new(DeviceRegistry)
	now := time.Now()
	pairing, err := newQRPairing(PublicKeyPin(cert.Leaf), registry, now)
	if err != nil {
		t.Fatal(err)
	}
	offer := pairing.offer
	serverConfig, err := PairingServerTLS(cert)
	if err != nil {
		t.Fatal(err)
	}
	clientConfig, err := PairingClientTLS(roots, host, offer.ServerPin)
	if err != nil {
		t.Fatal(err)
	}

	a, b := net.Pipe()
	defer a.Close()
	defer b.Close()
	_ = a.SetDeadline(now.Add(3 * time.Second))
	_ = b.SetDeadline(now.Add(3 * time.Second))
	client, server := tls.Client(a, clientConfig), tls.Server(b, serverConfig)
	result := make(chan error, 1)
	go func() { result <- server.Handshake() }()
	if err := client.Handshake(); err != nil {
		t.Fatal(err)
	}
	if err := <-result; err != nil {
		t.Fatal(err)
	}

	wrong := offer
	wrong.ServerPin[0] ^= 1
	if _, err := SignPairing(client.ConnectionState(), wrong, signer); !errors.Is(err, ErrPeerPin) {
		t.Fatalf("incorrect server identity: %v", err)
	}
	proof, err := SignPairing(client.ConnectionState(), offer, signer)
	if err != nil {
		t.Fatal(err)
	}
	invalid := proof
	if proof.P256 == nil {
		invalid.Signature[0] ^= 1
	} else {
		tampered := *proof.P256
		tampered.Signature = bytes.Clone(tampered.Signature)
		tampered.Signature[0] ^= 1
		invalid.P256 = &tampered
		mixed := proof
		mixed.Signature[0] = 1
		if err := pairing.claim(server.ConnectionState(), mixed, now); !errors.Is(err, ErrPairing) {
			t.Fatalf("mixed algorithms: %v", err)
		}
	}
	if err := pairing.claim(server.ConnectionState(), invalid, now); !errors.Is(err, ErrPairing) {
		t.Fatalf("incorrect proof: %v", err)
	}
	if err := pairing.claim(server.ConnectionState(), proof, now.Add(qrLifetime)); !errors.Is(err, ErrPairing) {
		t.Fatalf("expired code: %v", err)
	}
	c, d := net.Pipe()
	defer c.Close()
	defer d.Close()
	_ = c.SetDeadline(now.Add(3 * time.Second))
	_ = d.SetDeadline(now.Add(3 * time.Second))
	other := tls.Server(d, serverConfig)
	go func() { result <- other.Handshake() }()
	if err := tls.Client(c, clientConfig).Handshake(); err != nil {
		t.Fatal(err)
	}
	if err := <-result; err != nil {
		t.Fatal(err)
	}
	if err := pairing.claim(other.ConnectionState(), proof, now); !errors.Is(err, ErrPairing) {
		t.Fatalf("proof replay on another TLS connection: %v", err)
	}
	ca, caSigner := testDeviceCA(t, now)
	if der, err := pairing.ClaimCertificate(server.ConnectionState(), proof, ca, signer); err == nil || der != nil {
		t.Fatal("issued a certificate with the wrong CA signer")
	}
	der, err := pairing.ClaimCertificate(server.ConnectionState(), proof, ca, caSigner)
	if err != nil {
		t.Fatal(err)
	}
	deviceRoots := x509.NewCertPool()
	deviceRoots.AddCert(ca)
	deviceCert := tls.Certificate{Certificate: [][]byte{der}, PrivateKey: signer}
	pairedClient, err := ClientTLS(deviceCert, roots, host, offer.ServerPin)
	if err != nil {
		t.Fatal(err)
	}
	pairedServer, err := ServerTLS(cert, deviceRoots, registry.Authorize)
	if err != nil {
		t.Fatal(err)
	}
	runPairedHandshake(t, pairedClient, pairedServer)
	spki, err := x509.MarshalPKIXPublicKey(signer.Public())
	if err != nil {
		t.Fatal(err)
	}
	if err := registry.Authorize(&x509.Certificate{RawSubjectPublicKeyInfo: spki}); err != nil {
		t.Fatal(err)
	}
	if err := pairing.claim(server.ConnectionState(), proof, now); !errors.Is(err, ErrPairing) {
		t.Fatalf("reused code: %v", err)
	}
}

func runPairedHandshake(t *testing.T, clientConfig, serverConfig *tls.Config) {
	t.Helper()
	a, b := net.Pipe()
	defer a.Close()
	defer b.Close()
	deadline := time.Now().Add(3 * time.Second)
	_ = a.SetDeadline(deadline)
	_ = b.SetDeadline(deadline)
	result := make(chan error, 1)
	go func() {
		defer b.Close()
		result <- tls.Server(b, serverConfig).Handshake()
	}()
	if err := tls.Client(a, clientConfig).Handshake(); err != nil {
		t.Fatal(err)
	}
	if err := <-result; err != nil {
		t.Fatal(err)
	}
}
