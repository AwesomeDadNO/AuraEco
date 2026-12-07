package liveguard

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"encoding/pem"
	"errors"
	"math/big"
	"net"
	"os"
	"path/filepath"
	"time"

	"auraguard"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/tlscert"
)

// Provision initializes the optional AuraGuard listeners without regenerating
// an existing identity. Private keys are stored only as vault ciphertext.
func Provision(directory string, vault tlscert.Sealer, addresses ...string) error {
	if vault == nil {
		return errors.New("AuraGuard requires the server vault")
	}
	hosts := []net.IP{net.IPv4(127, 0, 0, 1), net.IPv6loopback}
	for _, address := range addresses {
		if address == "" {
			continue
		}
		if err := requireLocalBind(address); err != nil {
			return err
		}
		host, _, _ := net.SplitHostPort(address)
		if parsed := net.ParseIP(host); parsed != nil {
			hosts = append(hosts, parsed)
		}
	}
	if _, err := os.Lstat(directory); err == nil {
		return nil
	} else if !errors.Is(err, os.ErrNotExist) {
		return err
	}
	staging, err := os.MkdirTemp(filepath.Dir(directory), ".auraguard-init-")
	if err != nil {
		return err
	}
	defer os.RemoveAll(staging)
	if err := auraguard.ProtectPrivateDirectory(staging); err != nil {
		return err
	}
	names := []string{"localhost"}
	if hostname, err := os.Hostname(); err == nil && hostname != "" && hostname != "localhost" {
		names = append(names, hostname)
	}
	now := time.Now()
	server := &x509.Certificate{
		NotBefore: now.Add(-time.Minute), NotAfter: now.AddDate(3, 0, 0), DNSNames: names, IPAddresses: hosts,
		KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
	}
	ca := &x509.Certificate{
		NotBefore: now.Add(-time.Minute), NotAfter: now.AddDate(3, 0, 0), IsCA: true, BasicConstraintsValid: true,
		KeyUsage: x509.KeyUsageCertSign, MaxPathLenZero: true,
	}
	if err := createIdentity(staging, "server", server, vault); err != nil {
		return err
	}
	if err := createIdentity(staging, "device-ca", ca, vault); err != nil {
		return err
	}
	if err := os.Mkdir(filepath.Join(staging, "registry"), 0700); err != nil {
		return err
	}
	if err := os.WriteFile(filepath.Join(staging, "device-links.json"), []byte("{}"), 0600); err != nil {
		return err
	}
	return os.Rename(staging, directory)
}

func createIdentity(dir, name string, template *x509.Certificate, vault tlscert.Sealer) error {
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 126))
	if err != nil {
		return err
	}
	template.SerialNumber = serial.Add(serial, big.NewInt(1))
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return err
	}
	cert, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		return err
	}
	der, err := x509.MarshalPKCS8PrivateKey(key)
	if err != nil {
		return err
	}
	defer clear(der)
	sealed := vault.Seal(der, "auraguard/"+name)
	if err := os.WriteFile(filepath.Join(dir, name+".sealed"), []byte(sealed), 0600); err != nil {
		return err
	}
	return os.WriteFile(filepath.Join(dir, name+".pem"), pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: cert}), 0600)
}

func loadIdentity(dir, name string, vault tlscert.Sealer) (tls.Certificate, error) {
	sealed := filepath.Join(dir, name+".sealed")
	if err := privateFile(sealed, 64<<10); err != nil {
		if !errors.Is(err, os.ErrNotExist) {
			return tls.Certificate{}, err
		}
		key := filepath.Join(dir, name+".key")
		if err := privateFile(key, 64<<10); err != nil {
			return tls.Certificate{}, err
		}
		return tls.LoadX509KeyPair(filepath.Join(dir, name+".pem"), key)
	}
	if vault == nil {
		return tls.Certificate{}, errors.New("AuraGuard identity requires the server vault")
	}
	data, err := os.ReadFile(sealed)
	if err != nil {
		return tls.Certificate{}, err
	}
	der, err := vault.Open(string(data), "auraguard/"+name)
	if err != nil {
		return tls.Certificate{}, err
	}
	defer clear(der)
	key := pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: der})
	defer clear(key)
	chain, err := os.ReadFile(filepath.Join(dir, name+".pem"))
	if err != nil {
		return tls.Certificate{}, err
	}
	return tls.X509KeyPair(chain, key)
}
