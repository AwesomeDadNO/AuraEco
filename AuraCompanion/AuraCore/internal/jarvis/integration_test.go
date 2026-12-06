package jarvis

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/x509"
	"encoding/base64"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/guard"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestInstalledWorkerFollowsGuardAndStops(t *testing.T) {
	home := os.Getenv("AURACORE_TEST_JARVIS_HOME")
	if home == "" {
		t.Skip("set AURACORE_TEST_JARVIS_HOME to the installed local worker")
	}
	vault, err := guard.NewVault(make([]byte, 32))
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	data := filepath.Join(t.TempDir(), "state")
	s := New(home, data, vault)
	defer s.Close()
	if err := s.Start(ctx); err != nil {
		t.Fatal(err)
	}
	status := s.Status(ctx)
	if !status.Available || !status.Running || status.Mode != "DRY_RUN" {
		t.Fatalf("unexpected startup %+v", status)
	}
	cancelled, stopRequest := context.WithCancel(ctx)
	stopRequest()
	if _, err := s.Request(cancelled, "STATUS"); err == nil {
		t.Fatal("cancelled dashboard request was accepted")
	}
	if !s.Status(ctx).Available {
		t.Fatal("closing the dashboard killed Jarvis")
	}
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	public, _ := x509.MarshalPKIXPublicKey(&key.PublicKey)
	if _, err := s.Request(ctx, "PAIR", "core-test-box", "AuraBox", "127.0.0.1", base64.StdEncoding.EncodeToString(public)); err != nil {
		t.Fatal(err)
	}
	if status = s.Status(ctx); status.ProtectedDevices != 1 {
		t.Fatalf("pairing was not received: %+v", status)
	}
	if _, err := s.Request(ctx, "EVENT", "pairing_locked", "127.0.0.1", "test"); err != nil {
		t.Fatal(err)
	}
	if status = s.Status(ctx); status.EventCount != 1 {
		t.Fatalf("event was not received: %+v", status)
	}
	if _, err := s.Request(ctx, "ENABLE", "false"); err != nil {
		t.Fatal(err)
	}
	if _, err := s.Request(ctx, "EVENT", "pairing_locked", "127.0.0.1", "test"); err != nil {
		t.Fatal(err)
	}
	if status = s.Status(ctx); status.Running || status.EventCount != 1 {
		t.Fatalf("kill switch failed: %+v", status)
	}
	s.Close()
	reopened := New(home, data, vault)
	defer reopened.Close()
	if err := reopened.Start(ctx); err != nil {
		t.Fatal(err)
	}
	if _, err := reopened.Request(ctx, "EVENT", "pairing_locked", "127.0.0.1", "test"); err != nil {
		t.Fatalf("encrypted memory could not be reopened: %v", err)
	}
}
