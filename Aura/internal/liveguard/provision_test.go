package liveguard

import (
	"os"
	"path/filepath"
	"testing"

	"auraguard"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/guard"
)

func TestProvisionKeepsServerIdentityAndSealsKeys(t *testing.T) {
	vault, err := guard.NewVault(make([]byte, 32))
	if err != nil {
		t.Fatal(err)
	}
	dir := filepath.Join(t.TempDir(), "auraguard")
	if err := Provision(dir, vault, "192.168.10.2:19446"); err != nil {
		t.Fatal(err)
	}
	server, err := loadIdentity(dir, "server", vault)
	if err != nil {
		t.Fatal(err)
	}
	if err := server.Leaf.VerifyHostname("192.168.10.2"); err != nil {
		t.Fatal(err)
	}
	for _, name := range []string{"server", "device-ca"} {
		if _, err := os.Stat(filepath.Join(dir, name+".key")); !os.IsNotExist(err) {
			t.Fatal("unexpected unsealed key file")
		}
		value, err := os.ReadFile(filepath.Join(dir, name+".sealed"))
		if err != nil || !guard.IsSealed(string(value)) {
			t.Fatal("expected a sealed key")
		}
	}
	if _, err := loadIdentity(dir, "server", nil); err == nil {
		t.Fatal("expected key vault to be required")
	}
	if err := Provision(dir, vault, "192.168.10.2:19446"); err != nil {
		t.Fatal(err)
	}
	reopened, err := loadIdentity(dir, "server", vault)
	if err != nil {
		t.Fatal(err)
	}
	if auraguard.PublicKeyPin(server.Leaf) != auraguard.PublicKeyPin(reopened.Leaf) {
		t.Fatal("server identity changed on restart")
	}
	if _, _, err := loadTLS(dir, vault); err != nil {
		t.Fatal(err)
	}
	if _, err := loadLinks(filepath.Join(dir, "device-links.json")); err != nil {
		t.Fatal(err)
	}
}
