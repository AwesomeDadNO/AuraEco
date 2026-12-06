package auraguard

import (
	"bytes"
	"testing"
)

func TestCodePairingAuthenticatesIdentityWithoutSendingCode(t *testing.T) {
	server, challenge, err := NewCodePairing("123456")
	if err != nil {
		t.Fatal(err)
	}
	client, request, err := AnswerCodePairing("123456", challenge)
	if err != nil {
		t.Fatal(err)
	}
	reply, err := server.Finish(request, []byte(`{"pin":"confirmed"}`))
	if err != nil {
		t.Fatal(err)
	}
	identity, err := client.Open(reply)
	if err != nil || !bytes.Equal(identity, []byte(`{"pin":"confirmed"}`)) {
		t.Fatalf("identity: %s, %v", identity, err)
	}
	if _, err = server.Finish(request, nil); err == nil {
		t.Fatal("replayed code exchange accepted")
	}
}
func TestCodePairingRejectsWrongCodeAndTampering(t *testing.T) {
	server, challenge, _ := NewCodePairing("123456")
	_, bad, _ := AnswerCodePairing("654321", challenge)
	if _, err := server.Finish(bad, nil); err == nil {
		t.Fatal("wrong code accepted")
	}
	server, challenge, _ = NewCodePairing("123456")
	client, request, _ := AnswerCodePairing("123456", challenge)
	reply, _ := server.Finish(request, []byte("identity"))
	reply.Sealed[0] ^= 1
	if _, err := client.Open(reply); err == nil {
		t.Fatal("tampered identity accepted")
	}
}
