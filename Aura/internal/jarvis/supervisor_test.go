package jarvis

import (
	"context"
	"os"
	"path/filepath"
	"testing"
)

func TestMissingInstallationIsReportedWithoutClaimingProtection(t *testing.T) {
	s := New(filepath.Join(t.TempDir(), "missing"), t.TempDir(), nil)
	defer s.Close()
	if err := s.Start(context.Background()); err == nil {
		t.Fatal("missing worker accepted")
	}
	status := s.Status(context.Background())
	if status.Installed || status.Running || status.Available {
		t.Fatalf("false protection claim: %+v", status)
	}
}

func TestMissingVaultCannotStartWorker(t *testing.T) {
	home := t.TempDir()
	os.Mkdir(filepath.Join(home, "lib"), 0700)
	s := New(home, t.TempDir(), nil)
	defer s.Close()
	if err := s.Start(context.Background()); err == nil {
		t.Fatal("missing vault accepted")
	}
}
