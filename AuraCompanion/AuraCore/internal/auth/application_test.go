package auth

import (
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"path/filepath"
	"testing"
)

func TestClaimBindsValidatedApplicationAndRetainsHardwareType(t *testing.T) {
	store, err := config.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	mgr := NewDeviceManager(store)
	code, err := mgr.NewAdminCode()
	if err != nil {
		t.Fatal(err)
	}
	if _, _, err := mgr.ClaimCode(code.Code, "phone", "Amp", "PHONE", "tag:untrusted"); err == nil {
		t.Fatal("arbitrary tag accepted")
	}
	_, dev, err := mgr.ClaimCode(code.Code, "phone", "Amp", "PHONE", "auraamp")
	if err != nil || dev.Application != "auraamp" || dev.Type != "PHONE" {
		t.Fatal("application claim failed")
	}
	if store.Get().Devices["phone"].Application != "auraamp" {
		t.Fatal("application not persisted")
	}
}
