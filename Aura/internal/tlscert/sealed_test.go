package tlscert

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// box is a stand-in for AuraGuard's vault.
type box struct{}

func (box) Seal(plain []byte, purpose string) string { return "aura1:" + purpose + ":" + string(plain) }
func (box) Open(sealed, purpose string) ([]byte, error) {
	return []byte(strings.TrimPrefix(sealed, "aura1:"+purpose+":")), nil
}

func TestKeyIsEncryptedAndKeepsItsPin(t *testing.T) {
	dir := t.TempDir()
	plain, err := Open(dir, "Test") // a key from before AuraGuard
	if err != nil {
		t.Fatal(err)
	}
	sealed, err := OpenSealed(dir, "Test", box{})
	if err != nil || sealed.Pin() != plain.Pin() {
		t.Fatalf("pin changed when the key was encrypted: %v", err)
	}
	b, _ := os.ReadFile(filepath.Join(dir, "key.pem"))
	if !strings.HasPrefix(string(b), "aura1:tls-key:") {
		t.Fatalf("key not encrypted on disk: %.40q", b)
	}
	again, err := OpenSealed(dir, "Test", box{})
	if err != nil || again.Pin() != plain.Pin() {
		t.Fatalf("encrypted key not read back: %v", err)
	}
	if _, err := Open(dir, "Test"); err == nil {
		t.Fatal("an encrypted key was read without the vault")
	}
}
