package auraguard

import (
	"crypto"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"math/big"
	"time"
)

const deviceCertificateLifetime = 24 * time.Hour

var ErrDeviceIssuer = errors.New("auraguard: invalid or expired device certificate issuer")

// ClaimCertificate validates the QR proof and issues a client-only certificate
// for exactly the proved key. The certificate is returned only after the
// fingerprint has been admitted to the registry.
func (p *QRPairing) ClaimCertificate(state tls.ConnectionState, proof PairingProof, issuer *x509.Certificate, signer crypto.Signer) ([]byte, error) {
	now := time.Now()
	var der []byte
	err := p.complete(state, proof, now, func(publicKey crypto.PublicKey) error {
		var err error
		der, err = issueDeviceCertificate(issuer, signer, publicKey, now)
		return err
	})
	if err != nil {
		return nil, err
	}
	return der, nil
}

func issueDeviceCertificate(issuer *x509.Certificate, signer crypto.Signer, publicKey crypto.PublicKey, now time.Time) ([]byte, error) {
	if issuer == nil || signer == nil || !issuer.IsCA || !issuer.BasicConstraintsValid ||
		issuer.KeyUsage&x509.KeyUsageCertSign == 0 ||
		now.Before(issuer.NotBefore) || !now.Before(issuer.NotAfter) ||
		!supportedDevicePublicKey(publicKey) {
		return nil, ErrDeviceIssuer
	}
	// Generate a nonzero serial that fits within a positive ASN.1 integer.
	limit := new(big.Int).Lsh(big.NewInt(1), 127)
	serial, err := rand.Int(rand.Reader, limit.Sub(limit, big.NewInt(1)))
	if err != nil {
		return nil, err
	}
	serial.Add(serial, big.NewInt(1))
	expires := now.Add(deviceCertificateLifetime)
	if issuer.NotAfter.Before(expires) {
		expires = issuer.NotAfter
	}
	template := &x509.Certificate{
		SerialNumber:          serial,
		NotBefore:             now.Add(-time.Minute),
		NotAfter:              expires,
		BasicConstraintsValid: true,
		KeyUsage:              x509.KeyUsageDigitalSignature,
		ExtKeyUsage:           []x509.ExtKeyUsage{x509.ExtKeyUsageClientAuth},
	}
	if template.NotBefore.Before(issuer.NotBefore) {
		template.NotBefore = issuer.NotBefore
	}
	return x509.CreateCertificate(rand.Reader, template, issuer, publicKey, signer)
}
