package liveguard

import (
	"os"
	"path/filepath"
	"testing"
)

func TestGuardPolicyIsExplicitPrivateAndPersistent(t *testing.T) {
	dir := t.TempDir()
	endpoint := &DeviceHTTPS{linkFile: filepath.Join(dir, "device-links.json")}
	if !endpoint.EnabledFor("phone") {
		t.Fatal("Guard must default to on")
	}
	if err := endpoint.SetEnabled("phone", false); err != nil {
		t.Fatal(err)
	}
	policy, err := loadGuardPolicy(filepath.Join(dir, "device-policy.json"))
	if err != nil {
		t.Fatal(err)
	}
	other := &DeviceHTTPS{linkFile: endpoint.linkFile, paused: policy}
	if other.EnabledFor("phone") || !other.EnabledFor("other") {
		t.Fatal("paused policy leaked or was not saved")
	}
	info, err := os.Stat(filepath.Join(dir, "device-policy.json"))
	if err != nil || info.Mode().Perm()&0077 != 0 {
		t.Fatal("policy must be private")
	}
	if err := other.SetEnabled("phone", true); err != nil {
		t.Fatal(err)
	}
	policy, err = loadGuardPolicy(filepath.Join(dir, "device-policy.json"))
	if err != nil || len(policy) != 0 {
		t.Fatal("enable was not persisted")
	}
	if err := other.SetEnabled("", false); err == nil {
		t.Fatal("empty identity accepted")
	}
}
