package auraguard

import (
	"crypto/ed25519"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"testing"
)

func TestTransportPolicy(t *testing.T) {
	config := hybridTLS()
	if config.MinVersion != tls.VersionTLS13 || config.MaxVersion != tls.VersionTLS13 ||
		len(config.CurvePreferences) != 1 || config.CurvePreferences[0] != tls.X25519MLKEM768 ||
		!config.SessionTicketsDisabled {
		t.Fatal("unexpected transport policy")
	}
	cert := &x509.Certificate{RawSubjectPublicKeyInfo: []byte("test SPKI")}
	check := verifyPin(PublicKeyPin(cert))
	if err := check(tls.ConnectionState{PeerCertificates: []*x509.Certificate{cert}}); err != nil {
		t.Fatal(err)
	}
	if err := check(tls.ConnectionState{}); !errors.Is(err, ErrPeerPin) {
		t.Fatalf("missing peer: %v", err)
	}
	cert.RawSubjectPublicKeyInfo = []byte("different SPKI")
	if err := check(tls.ConnectionState{PeerCertificates: []*x509.Certificate{cert}}); !errors.Is(err, ErrPeerPin) {
		t.Fatalf("wrong pin: %v", err)
	}
}

func TestManifestSignature(t *testing.T) {
	pub, priv, err := ed25519.GenerateKey(nil)
	if err != nil {
		t.Fatal(err)
	}
	payload := []byte(`{"version":1}`)
	message := append([]byte("AuraStore manifest v1\x00"), payload...)
	sig := ed25519.Sign(priv, message)
	if err := VerifyManifest(pub, payload, sig); err != nil {
		t.Fatal(err)
	}
	for _, bad := range [][]byte{nil, []byte(`{"version":2}`)} {
		if err := VerifyManifest(pub, bad, sig); !errors.Is(err, ErrManifestSignature) {
			t.Fatalf("modified payload: %v", err)
		}
	}
	if err := VerifyManifest(nil, payload, sig); !errors.Is(err, ErrManifestSignature) {
		t.Fatalf("missing key: %v", err)
	}
}
