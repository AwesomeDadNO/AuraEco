package auraguard

import (
	"crypto/x509"
	"errors"
	"os"
	"path/filepath"
	"testing"
)

func TestDeviceRegistryRestarts(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "private")
	if err := os.Mkdir(dir, 0700); err != nil {
		t.Fatal(err)
	}
	registry, err := OpenDeviceRegistry(dir)
	if err != nil {
		t.Fatal(err)
	}
	trusted := &x509.Certificate{RawSubjectPublicKeyInfo: []byte("trusted")}
	revoked := &x509.Certificate{RawSubjectPublicKeyInfo: []byte("revoked")}
	for _, cert := range []*x509.Certificate{trusted, revoked} {
		if err := registry.Register(PublicKeyPin(cert)); err != nil {
			t.Fatal(err)
		}
	}
	if err := registry.Revoke(PublicKeyPin(revoked)); err != nil {
		t.Fatal(err)
	}
	reopened, err := OpenDeviceRegistry(dir)
	if err != nil {
		t.Fatal(err)
	}
	if err := reopened.Authorize(trusted); err != nil {
		t.Fatal(err)
	}
	if err := reopened.Register(PublicKeyPin(revoked)); !errors.Is(err, ErrRevokedDevice) {
		t.Fatalf("reopened registry readmitted revoked key: %v", err)
	}
}

func TestDeviceRegistryRejectsInvalidState(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "private")
	if err := os.Mkdir(dir, 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "damaged.device"), nil, 0600); err != nil {
		t.Fatal(err)
	}
	if _, err := OpenDeviceRegistry(dir); err == nil {
		t.Fatal("opened damaged registry")
	}
}

func TestStoreWriteFailure(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "registry")
	if err := os.Mkdir(dir, 0700); err != nil {
		t.Fatal(err)
	}
	registry, err := OpenDeviceRegistry(dir)
	if err != nil {
		t.Fatal(err)
	}
	cert := &x509.Certificate{RawSubjectPublicKeyInfo: []byte("existing")}
	pin := PublicKeyPin(cert)
	if err := registry.Register(pin); err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(dir, dir+".offline"); err != nil {
		t.Fatal(err)
	}
	newPin := PublicKeyPin(&x509.Certificate{RawSubjectPublicKeyInfo: []byte("new")})
	if err := registry.Register(newPin); err == nil {
		t.Fatal("admitted a device without persistence")
	}
	if err := registry.Revoke(pin); err == nil {
		t.Fatal("reported durable revocation with unavailable storage")
	}
	if err := registry.Authorize(cert); !errors.Is(err, ErrRevokedDevice) {
		t.Fatalf("failed write restored access in memory: %v", err)
	}
}
