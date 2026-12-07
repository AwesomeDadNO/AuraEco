package main

import (
	"bytes"
	"crypto/sha256"
	"path/filepath"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auraconnect"
)

func TestPlaybackControlScope(t *testing.T) {
	store, err := auraconnect.Open(filepath.Join(t.TempDir(), "core.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	hub := auraconnect.NewHub(store)
	bindings := profileBindings(t.TempDir())
	first := sha256.Sum256([]byte("first paired test device"))
	second := sha256.Sum256([]byte("second paired test device"))
	for _, pin := range [][32]byte{first, second} {
		if err := bindings.bindPreview(pin); err != nil {
			t.Fatal(err)
		}
	}
	if _, err := coreTestOperation(hub, bindings, nil)(first, []byte(testPlaybackPause)); err == nil {
		t.Fatal("pause was enabled by default")
	}
	operation := coreTestOperation(hub, bindings, new(testPlayback))
	if _, err := operation([32]byte{}, []byte(testPlaybackPause)); err == nil {
		t.Fatal("unassigned device controlled a receiver")
	}
	if _, err := operation(first, []byte(testPlaybackPause+" "+testReceiverID(second))); err == nil {
		t.Fatal("device selected another receiver")
	}
	for _, test := range []struct {
		pin  [32]byte
		cmd  string
		want []byte
	}{
		{first, testPlaybackState, []byte(`{"playing":true}`)},
		{first, testPlaybackPause, []byte(`{"playing":false}`)},
		{first, testPlaybackPause, []byte(`{"playing":false}`)},
		{second, testPlaybackState, []byte(`{"playing":true}`)},
	} {
		result, err := operation(test.pin, []byte(test.cmd))
		if err != nil || !bytes.Equal(result, test.want) {
			t.Fatalf("%s: %s %v", test.cmd, result, err)
		}
	}
}
