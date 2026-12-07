package network

import (
	"net"
	"testing"
)

func TestHTTPSCanUseAvailablePortWhenDefaultIsReserved(t *testing.T) {
	occupied, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer occupied.Close()
	if listener, err := ListenHTTPS(occupied.Addr().String(), false); err == nil {
		listener.Close()
		t.Fatal("explicit reserved port accepted")
	}
	listener, err := ListenHTTPS(occupied.Addr().String(), true)
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	if listener.Addr().String() == occupied.Addr().String() {
		t.Fatal("fallback did not select another port")
	}
}
