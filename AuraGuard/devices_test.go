package auraguard

import (
	"crypto/tls"
	"crypto/x509"
	"errors"
	"net"
	"testing"
	"time"
)

func TestDeviceRevocationClosesLiveTLS(t *testing.T) {
	const host = "core.example"
	registry := new(DeviceRegistry)
	serverCert, serverRoots := testCertificate(t, host, x509.ExtKeyUsageServerAuth)
	clientCert, clientRoots := testCertificate(t, "device.example", x509.ExtKeyUsageClientAuth)
	pin := PublicKeyPin(clientCert.Leaf)
	if err := registry.Authorize(clientCert.Leaf); !errors.Is(err, ErrUnpairedDevice) {
		t.Fatalf("unregistered device: %v", err)
	}
	if err := registry.Register(pin); err != nil {
		t.Fatal(err)
	}
	serverConfig, err := ServerTLS(serverCert, clientRoots, registry.Authorize)
	if err != nil {
		t.Fatal(err)
	}
	clientConfig, err := ClientTLS(clientCert, serverRoots, host, PublicKeyPin(serverCert.Leaf))
	if err != nil {
		t.Fatal(err)
	}
	a, b := net.Pipe()
	defer a.Close()
	defer b.Close()
	deadline := time.Now().Add(3 * time.Second)
	_ = a.SetDeadline(deadline)
	_ = b.SetDeadline(deadline)
	client, server := tls.Client(a, clientConfig), tls.Server(b, serverConfig)
	result := make(chan error, 1)
	go func() { result <- server.Handshake() }()
	if err := client.Handshake(); err != nil {
		t.Fatal(err)
	}
	if err := <-result; err != nil {
		t.Fatal(err)
	}
	cleanup, err := registry.Track(server)
	if err != nil {
		t.Fatal(err)
	}
	defer cleanup()
	if err := registry.Revoke(pin); err != nil {
		t.Fatal(err)
	}
	if _, err := client.Read(make([]byte, 1)); err == nil {
		t.Fatal("connection remained open")
	} else if failure, ok := err.(net.Error); ok && failure.Timeout() {
		t.Fatalf("connection timed out instead of closing: %v", err)
	}
	if err := registry.Authorize(clientCert.Leaf); !errors.Is(err, ErrRevokedDevice) {
		t.Fatalf("future handshake authorization: %v", err)
	}
	if err := registry.Register(pin); !errors.Is(err, ErrRevokedDevice) {
		t.Fatalf("revoked key was readmitted: %v", err)
	}
	if _, err := registry.Track(server); !errors.Is(err, ErrRevokedDevice) {
		t.Fatalf("late connection registration: %v", err)
	}
	retryClient, retryServer := net.Pipe()
	defer retryClient.Close()
	defer retryServer.Close()
	deadline = time.Now().Add(3 * time.Second)
	_ = retryClient.SetDeadline(deadline)
	_ = retryServer.SetDeadline(deadline)
	go func() { result <- tls.Server(retryServer, serverConfig).Handshake() }()
	retry := tls.Client(retryClient, clientConfig)
	if err := retry.Handshake(); err == nil {
		_, err = retry.Read(make([]byte, 1))
		if err == nil {
			t.Fatal("revoked client received application data")
		}
	}
	if err := <-result; !errors.Is(err, ErrRevokedDevice) {
		t.Fatalf("new TLS handshake: %v", err)
	}

}
