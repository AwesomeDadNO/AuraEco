package auraguard

import (
	"crypto"
	"crypto/ecdsa"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"sync"
	"time"
)

const qrLifetime = 2 * time.Minute

var ErrPairing = errors.New("auraguard: invalid, expired or consumed pairing offer")

// PairingOffer is private QR data. Keep its random token out of logs and URLs.
type PairingOffer struct {
	ServerPin [sha256.Size]byte
	Token     [32]byte
}

// PairingProof proves possession of the device identity key on this TLS
// connection. The long-lived signing key stays with the supplied signer.
type PairingProof struct {
	PublicKey [ed25519.PublicKeySize]byte
	Signature [ed25519.SignatureSize]byte
	P256      *P256PairingProof `json:",omitempty"`
}

type QRPairing struct {
	mu       sync.Mutex
	offer    PairingOffer
	expires  time.Time
	registry *DeviceRegistry
	used     bool
}

// BeginQRPairing creates a single-use offer for an authenticated pairing
// endpoint configured with the certificate matching serverPin.
func BeginQRPairing(serverPin [sha256.Size]byte, registry *DeviceRegistry) (*QRPairing, PairingOffer, error) {
	pairing, err := newQRPairing(serverPin, registry, time.Now())
	if err != nil {
		return nil, PairingOffer{}, err
	}
	return pairing, pairing.offer, nil
}

func newQRPairing(serverPin [sha256.Size]byte, registry *DeviceRegistry, now time.Time) (*QRPairing, error) {
	if serverPin == ([sha256.Size]byte{}) || registry == nil {
		return nil, ErrPairing
	}
	pairing := &QRPairing{offer: PairingOffer{ServerPin: serverPin}, expires: now.Add(qrLifetime), registry: registry}
	if _, err := rand.Read(pairing.offer.Token[:]); err != nil {
		return nil, err
	}
	return pairing, nil
}

// PairingClientTLS verifies the QR server before sending any proof. The roots
// must be provisioned through a trusted source, such as the private QR channel.
func PairingClientTLS(roots *x509.CertPool, serverName string, pin [sha256.Size]byte) (*tls.Config, error) {
	if roots == nil || serverName == "" || pin == ([sha256.Size]byte{}) {
		return nil, ErrTLSConfig
	}
	config := hybridTLS()
	config.RootCAs = roots.Clone()
	config.ServerName = serverName
	config.VerifyConnection = verifyPin(pin)
	return config, nil
}

// PairingServerTLS creates a bootstrap listener configuration. Expose only
// the pairing handler on a listener using this configuration.
func PairingServerTLS(cert tls.Certificate) (*tls.Config, error) {
	if len(cert.Certificate) == 0 || cert.PrivateKey == nil {
		return nil, ErrTLSConfig
	}
	config := hybridTLS()
	config.Certificates = []tls.Certificate{cert}
	return config, nil
}

// SignPairing requires the server certificate to pass standard TLS validation
// and match the public key fingerprint from the private QR offer.
func SignPairing(state tls.ConnectionState, offer PairingOffer, signer crypto.Signer) (PairingProof, error) {
	var proof PairingProof
	if len(state.VerifiedChains) == 0 || len(state.PeerCertificates) == 0 ||
		PublicKeyPin(state.PeerCertificates[0]) != offer.ServerPin {
		return proof, ErrPeerPin
	}
	if signer == nil || offer.Token == ([32]byte{}) {
		return proof, ErrPairing
	}
	if key, ok := signer.Public().(*ecdsa.PublicKey); ok {
		return signP256Pairing(state, offer, signer, key)
	}
	key, ok := signer.Public().(ed25519.PublicKey)
	if !ok || len(key) != ed25519.PublicKeySize {
		return proof, ErrPairing
	}
	copy(proof.PublicKey[:], key)
	message, err := pairingMessage(state, offer, proof.PublicKey)
	if err != nil {
		return PairingProof{}, err
	}
	defer clear(message)
	signature, err := signer.Sign(rand.Reader, message, crypto.Hash(0))
	if err != nil {
		return PairingProof{}, err
	}
	if len(signature) != ed25519.SignatureSize {
		return PairingProof{}, ErrPairing
	}
	copy(proof.Signature[:], signature)
	return proof, nil
}

// Claim verifies the proof on the same TLS connection before admitting its key.
func (p *QRPairing) Claim(state tls.ConnectionState, proof PairingProof) error {
	return p.claim(state, proof, time.Now())
}

func (p *QRPairing) claim(state tls.ConnectionState, proof PairingProof, now time.Time) error {
	return p.complete(state, proof, now, nil)
}

func (p *QRPairing) complete(state tls.ConnectionState, proof PairingProof, now time.Time, issue func(crypto.PublicKey) error) error {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.used || !now.Before(p.expires) {
		return ErrPairing
	}
	key, err := proof.verifiedKey(state, p.offer)
	if err != nil {
		return err
	}
	spki, err := x509.MarshalPKIXPublicKey(key)
	if err != nil {
		return err
	}
	if issue != nil {
		if err := issue(key); err != nil {
			return err
		}
	}
	if err := p.registry.Register(sha256.Sum256(spki)); err != nil {
		return err
	}
	p.used = true
	clear(p.offer.Token[:])
	return nil
}

func pairingMessage(state tls.ConnectionState, offer PairingOffer, key [ed25519.PublicKeySize]byte) ([]byte, error) {
	if !state.HandshakeComplete || state.Version != tls.VersionTLS13 || state.DidResume {
		return nil, ErrTLSConfig
	}
	binding, err := state.ExportKeyingMaterial("EXPORTER-AuraGuard-qr-pairing-v1", nil, 32)
	if err != nil {
		return nil, err
	}
	defer clear(binding)
	const domain = "AuraGuard QR pairing v1\x00"
	data := make([]byte, 0, len(domain)+4*32)
	data = append(data, domain...)
	data = append(data, offer.ServerPin[:]...)
	data = append(data, offer.Token[:]...)
	data = append(data, key[:]...)
	return append(data, binding...), nil
}

func (proof PairingProof) verifiedKey(state tls.ConnectionState, offer PairingOffer) (crypto.PublicKey, error) {
	if proof.P256 != nil {
		if proof.PublicKey != ([ed25519.PublicKeySize]byte{}) || proof.Signature != ([ed25519.SignatureSize]byte{}) {
			return nil, ErrPairing
		}
		return proof.P256.verify(state, offer)
	}
	message, err := pairingMessage(state, offer, proof.PublicKey)
	if err != nil {
		return nil, err
	}
	defer clear(message)
	key := ed25519.PublicKey(proof.PublicKey[:])
	if !ed25519.Verify(key, message, proof.Signature[:]) {
		return nil, ErrPairing
	}
	return key, nil
}
