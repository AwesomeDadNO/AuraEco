package auraguard

import (
	"bytes"
	"crypto/tls"
	"errors"
	"testing"
	"time"
)

func TestEpochHandoff(t *testing.T) {
	now := time.Now()
	master := bytes.Repeat([]byte{3}, 32)
	client := newEpochSession(master, false)
	server := newEpochSession(master, true)
	defer client.Close()
	defer server.Close()

	for _, peer := range []*epochSession{client, server} {
		if err := peer.prepare(1, now); err != nil {
			t.Fatal(err)
		}
		if err := peer.activate(1, now); err != nil {
			t.Fatal(err)
		}
	}
	pending, err := client.seal([]byte("old"), nil)
	if err != nil {
		t.Fatal(err)
	}
	if client.rotationDue(now) || !client.rotationDue(now.Add(12*time.Minute)) {
		t.Fatal("unexpected rotation threshold")
	}
	for _, peer := range []*epochSession{client, server} {
		if err := peer.prepare(2, now); err != nil {
			t.Fatal(err)
		}
	}
	if err := client.activate(2, now); err != nil {
		t.Fatal(err)
	}
	current, err := client.seal([]byte("new"), nil)
	if err != nil {
		t.Fatal(err)
	}
	altered := bytes.Clone(current)
	altered[7] = 1
	if _, err := server.open(altered, nil, now); err == nil {
		t.Fatal("accepted edited epoch")
	}
	if got, err := server.open(current, nil, now); err != nil || string(got) != "new" {
		t.Fatalf("prepared epoch: %q %v", got, err)
	}
	if err := server.activate(2, now); err != nil {
		t.Fatal(err)
	}
	if got, err := server.open(pending, nil, now); err != nil || string(got) != "old" {
		t.Fatalf("old in-flight record: %q %v", got, err)
	}
	if _, err := server.open(pending, nil, now); !errors.Is(err, ErrRecordSequence) {
		t.Fatalf("old epoch replay: %v", err)
	}
	if _, err := server.open(pending, nil, now.Add(epochGrace)); !errors.Is(err, ErrEpoch) {
		t.Fatalf("expired epoch: %v", err)
	}
	if err := server.prepare(1, now); !errors.Is(err, ErrEpoch) {
		t.Fatalf("accepted downgrade: %v", err)
	}
	server.Close()
	if _, err := server.open(current, nil, now); !errors.Is(err, ErrSessionExpired) {
		t.Fatalf("closed session: %v", err)
	}
}

func TestEpochRejectsUnauthenticatedTransport(t *testing.T) {
	state := tls.ConnectionState{}
	if _, err := epochSessionFromTLS(state, true); !errors.Is(err, ErrTLSConfig) {
		t.Fatalf("invalid TLS state: %v", err)
	}
}
