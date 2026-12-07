package config

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// rot is a stand-in for AuraGuard's vault: enough to see what is written and that it comes back.
type rot struct{}

func (rot) SealString(plain, purpose string) (string, error) {
	return sealedPrefix + purpose + "|" + strings.ToUpper(plain), nil
}
func (rot) OpenString(sealed, purpose string) (string, error) {
	return strings.ToLower(strings.TrimPrefix(sealed, sealedPrefix+purpose+"|")), nil
}

func TestSecretsAreEncryptedOnDisk(t *testing.T) {
	path := filepath.Join(t.TempDir(), "config.json")
	// Settings from before encryption: the token is plain on disk.
	if err := os.WriteFile(path, []byte(`{"server_name":"Hjemme","energy":{"tibber_token":"abc"},"smarthome":{"hue":{"username":"huekey"}}}`), 0o600); err != nil {
		t.Fatal(err)
	}
	s, err := OpenSealed(path, rot{})
	if err != nil {
		t.Fatal(err)
	}
	if c := s.Get(); c.Energy.TibberToken != "abc" || c.SmartHome.Hue.Username != "huekey" {
		t.Fatalf("in memory: %+v", c.Energy)
	}
	disk, _ := os.ReadFile(path)
	if strings.Contains(string(disk), `"abc"`) || !strings.Contains(string(disk), "config:Energy.TibberToken|ABC") ||
		!strings.Contains(string(disk), "config:SmartHome.Hue.Username|HUEKEY") || !strings.Contains(string(disk), "Hjemme") {
		t.Fatalf("on disk:\n%s", disk)
	}
	if _, err := s.Update(func(c *Config) error {
		c.Admin = &Admin{Username: "arnfinn"}
		c.Tailscale.AuthKey = "tskey"
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	if s.Get().Tailscale.AuthKey != "tskey" {
		t.Fatal("the settings in memory must stay plain")
	}
	s2, err := OpenSealed(path, rot{})
	if err != nil {
		t.Fatal(err)
	}
	if c := s2.Get(); c.Tailscale.AuthKey != "tskey" || c.Energy.TibberToken != "abc" || c.Admin.Username != "arnfinn" {
		t.Fatalf("read back: %+v", c.Tailscale)
	}
}

func TestSyncTokensAreStoredAsHashes(t *testing.T) {
	path := filepath.Join(t.TempDir(), "config.json")
	if err := os.WriteFile(path, []byte(`{"aurasync":{"enabled":true,"tokens":{"secret-token":"p_anna"}}}`), 0o600); err != nil {
		t.Fatal(err)
	}
	s, err := OpenSealed(path, rot{})
	if err != nil {
		t.Fatal(err)
	}
	if got := s.Get().AuraSync.Tokens[HashToken("secret-token")]; got != "p_anna" {
		t.Fatalf("in memory: %v", s.Get().AuraSync.Tokens)
	}
	disk, _ := os.ReadFile(path)
	if strings.Contains(string(disk), "secret-token") || !strings.Contains(string(disk), TokenHashPrefix) {
		t.Fatalf("on disk:\n%s", disk)
	}
}
