//go:build go1.27

package main

import "testing"

func TestHybridSignaturesRequireBothAlgorithms(t *testing.T) {
	payload := []byte("AuraGuard Jarvis patch")
	sig, err := signPayload(payload)
	if err != nil {
		t.Fatal(err)
	}
	if len(sig) != 3373 {
		t.Fatalf("signature size %d; ML-DSA-65 must not be replaced by a digest", len(sig))
	}
	if !verifyPayload(payload, sig) {
		t.Fatal("valid signature rejected")
	}
	for _, offset := range []int{0, 63, 64, 3372} {
		changed := append([]byte(nil), sig...)
		changed[offset] ^= 1
		if verifyPayload(payload, changed) {
			t.Fatalf("tampering accepted at %d", offset)
		}
	}
	if verifyPayload([]byte("different patch"), sig) {
		t.Fatal("signature accepted for different message")
	}
	if verifyPayload(payload, make([]byte, 128)) {
		t.Fatal("legacy hash-tag signature accepted")
	}
}
