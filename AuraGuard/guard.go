// Package auraguard provides defensive transport and manifest verification primitives.
package auraguard

import (
	"crypto/ed25519"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"errors"
)

var (
	ErrPeerPin           = errors.New("auraguard: peer public key does not match the configured pin")
	ErrManifestSignature = errors.New("auraguard: invalid manifest signature")
	ErrTLSConfig         = errors.New("auraguard: TLS requires a local certificate and explicit trust roots")
)

func hybridTLS() *tls.Config {
	return &tls.Config{
		MinVersion:             tls.VersionTLS13,
		MaxVersion:             tls.VersionTLS13,
		CurvePreferences:       []tls.CurveID{tls.X25519MLKEM768},
		SessionTicketsDisabled: true,
	}
}

// PublicKeyPin hashes a certificate's DER-encoded SubjectPublicKeyInfo.
func PublicKeyPin(cert *x509.Certificate) [sha256.Size]byte {
	return sha256.Sum256(cert.RawSubjectPublicKeyInfo)
}

func verifyPin(expected [sha256.Size]byte) func(tls.ConnectionState) error {
	return func(state tls.ConnectionState) error {
		if len(state.PeerCertificates) == 0 || PublicKeyPin(state.PeerCertificates[0]) != expected {
			return ErrPeerPin
		}
		return nil
	}
}

// ClientTLS requires normal certificate and hostname verification plus a pin
// obtained through authenticated pairing.
func ClientTLS(cert tls.Certificate, roots *x509.CertPool, serverName string, pin [sha256.Size]byte) (*tls.Config, error) {
	if len(cert.Certificate) == 0 || cert.PrivateKey == nil || roots == nil ||
		serverName == "" || pin == ([sha256.Size]byte{}) {
		return nil, ErrTLSConfig
	}
	config := hybridTLS()
	config.Certificates = []tls.Certificate{cert}
	config.RootCAs = roots.Clone()
	config.ServerName = serverName
	config.VerifyConnection = verifyPin(pin)
	return config, nil
}

// ServerTLS requires an issued client certificate and an active device check.
// authorize must check the verified leaf against the active device registry.
func ServerTLS(cert tls.Certificate, clientRoots *x509.CertPool, authorize func(*x509.Certificate) error) (*tls.Config, error) {
	if len(cert.Certificate) == 0 || cert.PrivateKey == nil || clientRoots == nil || authorize == nil {
		return nil, ErrTLSConfig
	}
	config := hybridTLS()
	config.Certificates = []tls.Certificate{cert}
	config.ClientCAs = clientRoots.Clone()
	config.ClientAuth = tls.RequireAndVerifyClientCert
	config.VerifyConnection = func(state tls.ConnectionState) error {
		return authorize(state.PeerCertificates[0])
	}
	return config, nil
}

const manifestContext = "AuraStore manifest v1\x00"

// VerifyManifest verifies the exact manifest bytes before parsing.
// The caller must supply a trusted signing key and bound the download size.
func VerifyManifest(key ed25519.PublicKey, payload, signature []byte) error {
	if len(key) != ed25519.PublicKeySize || len(signature) != ed25519.SignatureSize || len(payload) == 0 {
		return ErrManifestSignature
	}
	message := append([]byte(manifestContext), payload...)
	if !ed25519.Verify(key, message, signature) {
		return ErrManifestSignature
	}
	return nil
}
