package auraguard

import (
	"bytes"
	"crypto/x509"
	"net"
	"testing"
)

func TestRecordTransportRotatesBetweenMessages(t *testing.T) {
	const host = "core.example"
	registry := new(DeviceRegistry)
	serverCert, roots := testCertificate(t, host, x509.ExtKeyUsageServerAuth)
	deviceCert, deviceRoots := testCertificate(t, "device.example", x509.ExtKeyUsageClientAuth)
	if err := registry.Register(PublicKeyPin(deviceCert.Leaf)); err != nil {
		t.Fatal(err)
	}
	serverTLS, err := ServerTLS(serverCert, deviceRoots, registry.Authorize)
	if err != nil {
		t.Fatal(err)
	}
	clientTLS, err := ClientTLS(deviceCert, roots, host, PublicKeyPin(serverCert.Leaf))
	if err != nil {
		t.Fatal(err)
	}
	left, right := net.Pipe()
	defer left.Close()
	defer right.Close()
	result := make(chan error, 1)
	go func() {
		result <- ServeRecordTransport(right, serverTLS, registry, 3, func(payload []byte) ([]byte, error) {
			return append([]byte("echo:"), payload...), nil
		})
	}()
	client, err := OpenRecordTransport(left, clientTLS)
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()
	for i := byte(0); i < 10; i++ {
		got, err := client.Exchange([]byte{i})
		if err != nil || !bytes.Equal(got, append([]byte("echo:"), i)) {
			t.Fatalf("message %d: %x %v", i, got, err)
		}
	}
	if client.Generation() != 4 {
		t.Fatalf("got epoch %d, want 4", client.Generation())
	}
	if err := registry.Revoke(PublicKeyPin(deviceCert.Leaf)); err != nil {
		t.Fatal(err)
	}
	if _, err := client.Exchange([]byte("revoked")); err == nil {
		t.Fatal("revoked connection still answered")
	}
	<-result
}
