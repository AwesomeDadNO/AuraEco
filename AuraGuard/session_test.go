package auraguard

import (
	"bytes"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
	"testing"
	"time"
)

func TestSession(t *testing.T) {
	now := time.Now()
	secret := bytes.Repeat([]byte{0x42}, 64)
	client, err := newSession(secret, false, now)
	if err != nil {
		t.Fatal(err)
	}
	server, err := newSession(secret, true, now)
	if err != nil {
		t.Fatal(err)
	}
	msg := []byte("pause")
	aad := []byte("player")
	out, err := client.Seal(msg, aad)
	if err != nil {
		t.Fatal(err)
	}
	reply, err := server.Seal(msg, aad)
	if err != nil || bytes.Equal(out, reply) {
		t.Fatal("opposite directions must use different keys")
	}
	if _, err := client.Open(out, aad); err == nil {
		t.Fatal("accepted reflection")
	}
	if _, err := server.Open(out, []byte("library")); err == nil {
		t.Fatal("accepted invalid AAD")
	}
	if got, err := server.Open(out, aad); err != nil || !bytes.Equal(got, msg) {
		t.Fatalf("valid packet: %q %v", got, err)
	}
	if _, err := server.Open(out, aad); !errors.Is(err, ErrRecordSequence) {
		t.Fatalf("replay: %v", err)
	}
	client.sent = packetLimit
	if _, err := client.Seal(msg, aad); !errors.Is(err, ErrSessionExpired) {
		t.Fatalf("packet limit: %v", err)
	}
	server.expires = now.Add(-time.Second)
	if _, err := server.Seal(msg, aad); !errors.Is(err, ErrSessionExpired) {
		t.Fatalf("time limit: %v", err)
	}
}

// This fixture was generated independently with Apple CryptoKit.
func TestRecordVector(t *testing.T) {
	data, err := os.ReadFile("testdata/records-v1.json")
	if err != nil {
		t.Fatal(err)
	}
	var fixture map[string]string
	if err := json.Unmarshal(data, &fixture); err != nil {
		t.Fatal(err)
	}
	decode := func(name string) []byte {
		t.Helper()
		value, err := hex.DecodeString(fixture[name])
		if err != nil || len(value) == 0 {
			t.Fatalf("invalid vector field %s: %v", name, err)
		}
		return value
	}
	secret := decode("secret_hex")
	metadata := decode("metadata_hex")
	payload := decode("payload_hex")
	for _, vector := range []struct {
		server bool
		field  string
	}{
		{false, "client_to_server_hex"},
		{true, "server_to_client_hex"},
	} {
		now := time.Now()
		sender, err := newSession(secret, vector.server, now)
		if err != nil {
			t.Fatal(err)
		}
		receiver, err := newSession(secret, !vector.server, now)
		if err != nil {
			t.Fatal(err)
		}
		expected := decode(vector.field)
		if packet, err := sender.Seal(payload, metadata); err != nil || !bytes.Equal(packet, expected) {
			t.Fatalf("%s seal: %x %v", vector.field, packet, err)
		}
		if opened, err := receiver.Open(expected, metadata); err != nil || !bytes.Equal(opened, payload) {
			t.Fatalf("%s open: %x %v", vector.field, opened, err)
		}
	}
}
