// Package tlscert gives AuraCore its own TLS certificate for HTTPS on the home network.
//
// The private key is made once and kept, so the key's fingerprint (the "pin") never changes: Aura devices save
// it when they pair and from then on only talk to the server holding that key. The certificate itself names the
// machine's host names and current IP addresses and is renewed, with the same key, when they change or when it
// gets old. It is self-signed: browsers warn about it, Aura apps trust it through the pin.
package tlscert

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/pem"
	"errors"
	"fmt"
	"math/big"
	"net"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"time"
)

// Manager holds the key and the current certificate.
type Manager struct {
	key  *ecdsa.PrivateKey
	pin  string
	name string

	mu      sync.Mutex
	cert    *tls.Certificate
	sans    string // the names and addresses the current certificate covers
	expires time.Time
	checked time.Time
}

// Sealer keeps the private key encrypted on disk (AuraGuard's vault).
type Sealer interface {
	Seal(plain []byte, purpose string) string
	Open(sealed, purpose string) ([]byte, error)
}

const sealedMark = "aura1:" // the vault's mark; a key file without it is plain PEM (from before AuraGuard)

// Open loads the key from dir (making it the first time). name is the server's name, used in the certificate.
func Open(dir, name string) (*Manager, error) { return OpenSealed(dir, name, nil) }

// OpenSealed is Open with the key encrypted by sealer. A plain key from an older version is encrypted in place.
func OpenSealed(dir, name string, sealer Sealer) (*Manager, error) {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, err
	}
	path := filepath.Join(dir, "key.pem")
	var key *ecdsa.PrivateKey
	if b, err := os.ReadFile(path); err == nil {
		sealed := strings.HasPrefix(string(b), sealedMark)
		if sealed {
			if sealer == nil {
				return nil, errors.New("tls key: encrypted, and AuraGuard is not open")
			}
			if b, err = sealer.Open(strings.TrimSpace(string(b)), "tls-key"); err != nil {
				return nil, fmt.Errorf("tls key: %w", err)
			}
		}
		block, _ := pem.Decode(b)
		if block == nil {
			return nil, errors.New("tls key: not a PEM file")
		}
		k, err := x509.ParseECPrivateKey(block.Bytes)
		if err != nil {
			return nil, err
		}
		key = k
		if !sealed && sealer != nil {
			if err := writeKey(path, b, sealer); err != nil {
				return nil, err
			}
		}
	} else {
		k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		if err != nil {
			return nil, err
		}
		der, err := x509.MarshalECPrivateKey(k)
		if err != nil {
			return nil, err
		}
		if err := writeKey(path, pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: der}), sealer); err != nil {
			return nil, err
		}
		key = k
	}
	spki, err := x509.MarshalPKIXPublicKey(&key.PublicKey)
	if err != nil {
		return nil, err
	}
	sum := sha256.Sum256(spki)
	m := &Manager{key: key, pin: base64.StdEncoding.EncodeToString(sum[:]), name: name}
	if _, err := m.current(); err != nil {
		return nil, err
	}
	return m, nil
}

// Pin is the base64 SHA-256 of the public key (SubjectPublicKeyInfo): what Aura devices remember.
func (m *Manager) Pin() string { return m.pin }

// PinOf computes the pin of a certificate, for checks and tests.
func PinOf(cert *x509.Certificate) string {
	sum := sha256.Sum256(cert.RawSubjectPublicKeyInfo)
	return base64.StdEncoding.EncodeToString(sum[:])
}

// names lists what the certificate should cover: localhost, the host name, and every address of this machine.
func names() (dns []string, ips []net.IP) {
	dns = []string{"localhost"}
	if h, err := os.Hostname(); err == nil && h != "" {
		h = strings.TrimSuffix(strings.ToLower(h), ".local")
		dns = append(dns, h, h+".local")
	}
	ips = []net.IP{net.IPv4(127, 0, 0, 1), net.IPv6loopback}
	if addrs, err := net.InterfaceAddrs(); err == nil {
		for _, a := range addrs {
			if n, ok := a.(*net.IPNet); ok && !n.IP.IsLoopback() && !n.IP.IsLinkLocalUnicast() {
				ips = append(ips, n.IP)
			}
		}
	}
	slices.SortFunc(ips, func(a, b net.IP) int { return strings.Compare(a.String(), b.String()) })
	ips = slices.CompactFunc(ips, func(a, b net.IP) bool { return a.Equal(b) })
	return dns, ips
}

func sansKey(dns []string, ips []net.IP) string {
	var b strings.Builder
	for _, d := range dns {
		b.WriteString(d + ",")
	}
	for _, ip := range ips {
		b.WriteString(ip.String() + ",")
	}
	return b.String()
}

// current returns the certificate, renewing it (same key) when the machine's names or addresses changed or
// when it is close to expiring. The check runs at most once a minute.
func (m *Manager) current() (*tls.Certificate, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.cert != nil && time.Since(m.checked) < time.Minute {
		return m.cert, nil
	}
	m.checked = time.Now()
	dns, ips := names()
	key := sansKey(dns, ips)
	if m.cert != nil && key == m.sans && time.Until(m.expires) > 30*24*time.Hour {
		return m.cert, nil
	}
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 127))
	if err != nil {
		return nil, err
	}
	now := time.Now()
	tmpl := &x509.Certificate{
		SerialNumber:          serial,
		Subject:               pkix.Name{CommonName: m.name, Organization: []string{"AuraCore"}},
		NotBefore:             now.Add(-time.Hour),
		NotAfter:              now.AddDate(2, 0, 0),
		KeyUsage:              x509.KeyUsageDigitalSignature,
		ExtKeyUsage:           []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		BasicConstraintsValid: true,
		DNSNames:              dns,
		IPAddresses:           ips,
	}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, tmpl, &m.key.PublicKey, m.key)
	if err != nil {
		return nil, err
	}
	leaf, err := x509.ParseCertificate(der)
	if err != nil {
		return nil, err
	}
	m.cert = &tls.Certificate{Certificate: [][]byte{der}, PrivateKey: m.key, Leaf: leaf}
	m.sans, m.expires = key, tmpl.NotAfter
	return m.cert, nil
}

// TLSConfig is the server configuration: TLS 1.2 or newer, the current certificate.
func (m *Manager) TLSConfig() *tls.Config {
	return &tls.Config{
		MinVersion:     tls.VersionTLS12,
		GetCertificate: func(*tls.ClientHelloInfo) (*tls.Certificate, error) { return m.current() },
	}
}

// writeKey stores the key's PEM, encrypted when there is a sealer, replacing the file in one step.
func writeKey(path string, pemBytes []byte, sealer Sealer) error {
	out := pemBytes
	if sealer != nil {
		out = []byte(sealer.Seal(pemBytes, "tls-key") + "\n")
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, out, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, path)
}
