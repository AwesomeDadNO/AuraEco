package auraguard

import (
	"crypto"
	"crypto/ecdsa"
	"crypto/ed25519"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
)

const maxP256SignatureSize = 72

// P256PairingProof carries a canonical DER SubjectPublicKeyInfo and an ASN.1
// ECDSA signature. The device's key remains with the caller-supplied signer.
type P256PairingProof struct {
	SPKI      []byte
	Signature []byte
}

func supportedDevicePublicKey(key crypto.PublicKey) bool {
	switch value := key.(type) {
	case ed25519.PublicKey:
		return len(value) == ed25519.PublicKeySize
	case *ecdsa.PublicKey:
		return value != nil && value.Curve == elliptic.P256() && value.X != nil &&
			value.Y != nil && value.Curve.IsOnCurve(value.X, value.Y)
	default:
		return false
	}
}

func signP256Pairing(state tls.ConnectionState, offer PairingOffer, signer crypto.Signer, key *ecdsa.PublicKey) (PairingProof, error) {
	if !supportedDevicePublicKey(key) {
		return PairingProof{}, ErrPairing
	}
	spki, err := x509.MarshalPKIXPublicKey(key)
	if err != nil {
		return PairingProof{}, err
	}
	digest, err := p256PairingDigest(state, offer, spki)
	if err != nil {
		return PairingProof{}, err
	}
	defer clear(digest[:])
	signature, err := signer.Sign(rand.Reader, digest[:], crypto.SHA256)
	if err != nil {
		return PairingProof{}, err
	}
	if len(signature) == 0 || len(signature) > maxP256SignatureSize {
		return PairingProof{}, ErrPairing
	}
	return PairingProof{P256: &P256PairingProof{SPKI: spki, Signature: signature}}, nil
}

func (proof *P256PairingProof) verify(state tls.ConnectionState, offer PairingOffer) (crypto.PublicKey, error) {
	if len(proof.SPKI) == 0 || len(proof.SPKI) > 128 ||
		len(proof.Signature) == 0 || len(proof.Signature) > maxP256SignatureSize {
		return nil, ErrPairing
	}
	parsed, err := x509.ParsePKIXPublicKey(proof.SPKI)
	if err != nil {
		return nil, ErrPairing
	}
	key, ok := parsed.(*ecdsa.PublicKey)
	if !ok || !supportedDevicePublicKey(key) {
		return nil, ErrPairing
	}
	digest, err := p256PairingDigest(state, offer, proof.SPKI)
	if err != nil {
		return nil, err
	}
	defer clear(digest[:])
	if !ecdsa.VerifyASN1(key, digest[:], proof.Signature) {
		return nil, ErrPairing
	}
	return key, nil
}

func p256PairingDigest(state tls.ConnectionState, offer PairingOffer, spki []byte) ([sha256.Size]byte, error) {
	var digest [sha256.Size]byte
	// The fixed-length SHA-256 fingerprint binds the complete public key
	// encoding to the token, server identity and this TLS connection.
	message, err := pairingMessage(state, offer, sha256.Sum256(spki))
	if err != nil {
		return digest, err
	}
	defer clear(message)
	const domain = "AuraGuard QR pairing ECDSA P-256 v1\x00"
	input := append([]byte(domain), message...)
	defer clear(input)
	return sha256.Sum256(input), nil
}
