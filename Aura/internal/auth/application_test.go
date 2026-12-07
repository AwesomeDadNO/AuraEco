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
	_, dev, err := mgr.ClaimCode(code.Code, "phone", "Amp", "PHONE", "tag:auraamp")
	if err != nil || dev.Application != "auraamp" || dev.Type != "PHONE" {
		t.Fatal("application claim failed")
	}
	if store.Get().Devices["phone"].Application != "auraamp" {
		t.Fatal("application not persisted")
	}
	code, err = mgr.NewAdminCode()
	if err != nil {
		t.Fatal(err)
	}
	_, desktop, err := mgr.ClaimCode(code.Code, "amp-win", "Amp Windows", "AMP", "tag:auraamp", "Windows")
	if err != nil || desktop.Platform != "Windows" {
		t.Fatalf("platform claim = %+v, %v", desktop, err)
	}
	if tag, ok := config.TailnetDeviceTag(desktop); !ok || tag != "tag:desktop" {
		t.Fatalf("platform-aware app tag = %q, %v", tag, ok)
	}
}

func TestSiblingRegistrationUsesIndependentCredentialsWithoutElevatingPermissions(t *testing.T) {
	store, err := config.Open(filepath.Join(t.TempDir(), "core.json"))
	if err != nil {
		t.Fatal(err)
	}
	mgr := NewDeviceManager(store)
	code, err := mgr.NewAdminCode()
	if err != nil {
		t.Fatal(err)
	}
	sourceToken, source, err := mgr.ClaimCode(code.Code, "box", "Box", "PHONE", "aurabox")
	if err != nil {
		t.Fatal(err)
	}
	_, err = store.Update(func(c *config.Config) error {
		source.CanDownload, source.CanManageProfiles, source.TailnetBlocked = false, true, true
		source.SyncProfiles = []string{"family"}
		c.Devices[source.ID] = source
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	token, amp, err := mgr.RegisterSibling(source, "amp", "auraamp", "Amp")
	if err != nil {
		t.Fatal(err)
	}
	if token == sourceToken || amp.PairedVia != source.ID || amp.TailnetOwner != source.ID || amp.Type != source.Type || amp.CanDownload ||
		amp.CanManageProfiles || !amp.TailnetBlocked || len(amp.SyncProfiles) != 1 || amp.SyncProfiles[0] != "family" {
		t.Fatal("sibling credentials or permissions are invalid")
	}
	if authenticated, ok := mgr.AuthenticateToken(token); !ok || authenticated.ID != amp.ID {
		t.Fatal("sibling token does not authenticate its own identity")
	}
	if _, _, err := mgr.RegisterSibling(source, "old-amp", "tag:auraamp", "Old Amp"); err == nil {
		t.Fatal("accepted a legacy Tailscale tag as a new app identity")
	}
	if _, _, err := mgr.RegisterSibling(source, "amp", "auraamp", "Replacement"); err == nil {
		t.Fatal("overwrote an existing device")
	}
	if _, _, err := mgr.RegisterSibling(source, "core", "auracore", "Core"); err == nil {
		t.Fatal("accepted the reserved server identity")
	}
	source.TokenHash = "revoked"
	if _, _, err := mgr.RegisterSibling(source, "remote", "auraremote", "Remote"); err == nil {
		t.Fatal("accepted a stale sponsor credential")
	}
}
