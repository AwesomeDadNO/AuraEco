package auraguard

import (
	"crypto"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"time"
)

var ErrDeviceCertificateExpired = errors.New("auraguard: device certificate is outside its validity period")

// RenewCertificate issues a new client certificate for the verified key on a
// tracked, unrevoked TLS connection. An expired certificate requires enrollment.
func (r *DeviceRegistry) RenewCertificate(conn *tls.Conn, issuer *x509.Certificate, signer crypto.Signer) ([]byte, error) {
	return r.renewCertificate(conn, issuer, signer, time.Now())
}

func (r *DeviceRegistry) renewCertificate(conn *tls.Conn, issuer *x509.Certificate, signer crypto.Signer, now time.Time) ([]byte, error) {
	if conn == nil {
		return nil, ErrTLSConfig
	}
	state := conn.ConnectionState()
	if !state.HandshakeComplete || state.Version != tls.VersionTLS13 || state.DidResume ||
		len(state.VerifiedChains) == 0 || len(state.PeerCertificates) == 0 {
		return nil, ErrTLSConfig
	}
	leaf := state.PeerCertificates[0]
	if now.Before(leaf.NotBefore) || !now.Before(leaf.NotAfter) {
		return nil, ErrDeviceCertificateExpired
	}
	pin := PublicKeyPin(leaf)
	if err := r.authorizeRenewal(pin, conn); err != nil {
		return nil, err
	}
	if issuer == nil || !supportedDevicePublicKey(leaf.PublicKey) || leaf.CheckSignatureFrom(issuer) != nil {
		return nil, ErrDeviceIssuer
	}
	der, err := issueDeviceCertificate(issuer, signer, leaf.PublicKey, now)
	if err != nil {
		return nil, err
	}
	// Do not hold the registry lock during signing, which may call a hardware
	// signer. Recheck admission before returning the resulting certificate.
	if err := r.authorizeRenewal(pin, conn); err != nil {
		return nil, err
	}
	return der, nil
}

func (r *DeviceRegistry) authorizeRenewal(pin [32]byte, conn *tls.Conn) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	device, err := r.admitted(pin)
	if err != nil {
		return err
	}
	if _, ok := device.active[conn]; !ok {
		return ErrTLSConfig
	}
	return nil
}
