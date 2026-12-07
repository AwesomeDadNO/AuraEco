package network

import (
	"net"
	"net/netip"
	"testing"
	"time"
)

func TestDiscoveryTailnetAddress(t *testing.T) {
	for _, endpoint := range []string{"https://core.test.ts.net", "http://100.64.2.3", "https://[fd7a:115c:a1e0::1]:9443"} {
		if got := DiscoveryTailnetAddress(endpoint); got != endpoint {
			t.Errorf("valid endpoint %q became %q", endpoint, got)
		}
	}
	for _, endpoint := range []string{"", "https://example.org", "http://100.128.0.1", "https://user@core.test.ts.net", "http://core.test.ts.net|extra"} {
		if got := DiscoveryTailnetAddress(endpoint); got != "" {
			t.Errorf("invalid endpoint %q accepted as %q", endpoint, got)
		}
	}
}

func TestHostTailnetAdvertisementUsesListenerBinding(t *testing.T) {
	ips := []netip.Addr{netip.MustParseAddr("100.99.100.101")}
	if got := hostTailnetEndpoint(&net.TCPAddr{IP: net.IPv4zero, Port: 8989}, ips); got != "http://100.99.100.101:8989" {
		t.Fatalf("unexpected wildcard endpoint: %q", got)
	}
	if got := hostTailnetEndpoint(&net.TCPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 8989}, ips); got != "" {
		t.Fatalf("loopback-only listener was advertised as %q", got)
	}
}

func TestDiscoveryAdvertisesTailnetOnlyToCapableClients(t *testing.T) {
	listener, err := ListenDiscovery(0, func() (string, string, int) { return "id", "Core", 8989 },
		func() string { return "https://core.example.ts.net" })
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	go listener.Serve()
	target := &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: listener.conn.LocalAddr().(*net.UDPAddr).Port}
	client, err := net.DialUDP("udp4", nil, target)
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()
	for _, test := range []struct{ probe, reply string }{
		{"AURA-DISCOVER|1", "AURA-HERE|1|id|Core|CORE|8989"},
		{"AURA-DISCOVER|1|tailscale", "AURA-HERE|1|id|Core|CORE|8989|https://core.example.ts.net"},
	} {
		if err := client.SetDeadline(time.Now().Add(2 * time.Second)); err != nil {
			t.Fatal(err)
		}
		if _, err := client.Write([]byte(test.probe)); err != nil {
			t.Fatal(err)
		}
		buf := make([]byte, 1024)
		n, err := client.Read(buf)
		if err != nil {
			t.Fatal(err)
		}
		if got := string(buf[:n]); got != test.reply {
			t.Fatalf("got %q, want %q", got, test.reply)
		}
		if _, err := client.Read(buf); err != nil {
			t.Fatal(err)
		} // AMC compatibility response.
	}
}
