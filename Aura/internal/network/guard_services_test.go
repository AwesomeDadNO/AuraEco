package network

import (
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"net"
	"testing"
)

func TestGuardServiceRegistrationRejectsReservedAndDuplicatePorts(t *testing.T) {
	node := NewTailscaleNode(config.Tailscale{}, t.TempDir())
	serve := func(net.Listener) {}
	for _, port := range []int{-1, 0, 80, 443, 65536} {
		if err := node.RegisterGuardService(port, serve); err == nil {
			t.Fatalf("accepted invalid port %d", port)
		}
	}
	if err := node.RegisterGuardService(9443, serve); err != nil {
		t.Fatal(err)
	}
	if err := node.RegisterGuardService(9443, serve); err == nil {
		t.Fatal("replaced a registered service")
	}
	if err := node.RegisterGuardService(9444, nil); err == nil {
		t.Fatal("accepted nil service")
	}
}
