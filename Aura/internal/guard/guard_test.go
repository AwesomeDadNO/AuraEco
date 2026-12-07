package guard

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestVaultSealsForOnePurpose(t *testing.T) {
	g, err := Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	v := g.Vault()
	sealed := v.Seal([]byte("tibber-token"), "config:Energy.TibberToken")
	if !IsSealed(sealed) || strings.Contains(sealed, "tibber") {
		t.Fatalf("sealed: %q", sealed)
	}
	if again := v.Seal([]byte("tibber-token"), "config:Energy.TibberToken"); again == sealed {
		t.Fatal("the same value must not seal to the same text")
	}
	if b, err := v.Open(sealed, "config:Energy.TibberToken"); err != nil || string(b) != "tibber-token" {
		t.Fatalf("open: %q %v", b, err)
	}
	if _, err := v.Open(sealed, "config:Admin.Password"); err == nil {
		t.Fatal("a value moved to another setting must not open")
	}
	if _, err := v.Open(sealed[:len(sealed)-2]+"AA", "config:Energy.TibberToken"); err == nil {
		t.Fatal("a changed value must not open")
	}
}

func TestKeyIsKeptAndComesBackFromABackup(t *testing.T) {
	dir := t.TempDir()
	g1, err := Open(dir)
	if err != nil {
		t.Fatal(err)
	}
	sealed := g1.Vault().Seal([]byte("secret"), "x")
	if st, err := os.Stat(filepath.Join(dir, KeyFile)); err != nil || st.Mode().Perm()&0o077 != 0 {
		t.Fatalf("key file: %v %v", st, err)
	}
	g2, err := Open(dir)
	if err != nil {
		t.Fatal(err)
	}
	if b, err := g2.Vault().Open(sealed, "x"); err != nil || string(b) != "secret" {
		t.Fatalf("after a restart: %q %v", b, err)
	}
	// A new server restored from a backup gets the key file from it.
	other := t.TempDir()
	if err := os.WriteFile(filepath.Join(other, KeyFile), g1.Vault().KeyFileForBackup(), 0o600); err != nil {
		t.Fatal(err)
	}
	g3, err := Open(other)
	if err != nil {
		t.Fatal(err)
	}
	if b, err := g3.Vault().Open(sealed, "x"); err != nil || string(b) != "secret" {
		t.Fatalf("restored key: %q %v", b, err)
	}
	if err := os.WriteFile(filepath.Join(other, KeyFile), []byte("{"), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := Open(other); err == nil {
		t.Fatal("a damaged key file must stop AuraGuard, not be replaced")
	}
}

func TestLockOutGrows(t *testing.T) {
	g := New()
	var events []string
	g.OnEvent(func(kind, _, _ string) { events = append(events, kind) })
	for i := 0; i < 4; i++ {
		if g.Fail("login:1.2.3.4", 5, time.Minute) {
			t.Fatal("locked too early")
		}
	}
	if !g.Fail("login:1.2.3.4", 5, time.Minute) || g.LockedFor("login:1.2.3.4") < 59*time.Second {
		t.Fatal("five wrong passwords must lock the address out")
	}
	g.Succeed("login:1.2.3.4")
	if g.LockedFor("login:1.2.3.4") != 0 {
		t.Fatal("a good login clears the lock-out")
	}
	g.Record("login_failed", "1.2.3.4", "")
	if len(g.Recent()) != 1 || len(events) != 1 {
		t.Fatal("security events are kept and handed on")
	}
}
