package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/json"
	"path/filepath"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auraconnect"
)

func TestCoreReadOnlyOperation(t *testing.T) {
	store, err := auraconnect.Open(filepath.Join(t.TempDir(), "core.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	if err := seedTestProfiles(store); err != nil {
		t.Fatal(err)
	}
	hub := auraconnect.NewHub(store)
	bindings := profileBindings(t.TempDir())
	pin := sha256.Sum256([]byte("paired test device"))
	if err := bindings.bindPreview(pin); err != nil {
		t.Fatal(err)
	}
	operation := coreReadOnlyOperation(hub, bindings)
	got, err := operation(pin, []byte("core.hello"))
	if err != nil {
		t.Fatal(err)
	}
	var hello auraconnect.Hello
	if err := json.Unmarshal(got, &hello); err != nil || hello.Role != "core" || hello.Protocol != "AuraConnect/1.0" || hello.ActiveProfileID != testProfileID {
		t.Fatalf("unexpected hello: %s %v", got, err)
	}
	got, err = operation(pin, []byte("profile.read"))
	if err != nil || !bytes.Equal(got, []byte(`{"id":"p_guard_preview","name":"AuraGuard Preview"}`)) {
		t.Fatalf("profile response: %s %v", got, err)
	}
	if _, err := operation(sha256.Sum256([]byte("unassigned device")), []byte("profile.read")); err == nil {
		t.Fatal("device without a grant read the profile")
	}
	for _, denied := range []string{"playback.pause", "core.hello\n", "profile.read " + testOtherProfileID, ""} {
		if _, err := operation(pin, []byte(denied)); err == nil {
			t.Fatalf("accepted unsupported operation %q", denied)
		}
	}
}
