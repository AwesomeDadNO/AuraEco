package auth

import (
	"path/filepath"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

func TestPasswordHashing(t *testing.T) {
	password := "SecretP@ssw0rd123"
	hash, salt, iter, err := HashPassword(password)
	if err != nil {
		t.Fatalf("HashPassword failed: %v", err)
	}

	if !VerifyPassword(password, hash, salt, iter) {
		t.Error("expected password verification to succeed")
	}

	if VerifyPassword("WrongPassword", hash, salt, iter) {
		t.Error("expected wrong password to fail verification")
	}
}

func TestDeviceManagerPairing(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "config.json")
	store, _ := config.Open(path)

	mgr := NewDeviceManager(store)
	c, err := mgr.NewCode("admin")
	if err != nil {
		t.Fatalf("NewCode error: %v", err)
	}

	token, dev, err := mgr.ClaimCode(c.Code, "phone-1", "My Phone", "PHONE")
	if err != nil {
		t.Fatalf("ClaimCode error: %v", err)
	}

	if dev.Name != "My Phone" || !dev.CanRemote {
		t.Errorf("device claim mismatch: %+v", dev)
	}

	authDev, ok := mgr.AuthenticateToken(token)
	if !ok || authDev.ID != "phone-1" {
		t.Errorf("AuthenticateToken failed: got %+v", authDev)
	}
}
