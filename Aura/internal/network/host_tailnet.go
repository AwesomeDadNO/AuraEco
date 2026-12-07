package network

import (
	"context"
	"net"
	"net/netip"
	"strconv"
	"sync/atomic"
	"time"

	"tailscale.com/client/local"
)

// WatchHostTailnet advertises the ordinary listener only when the host's local
// Tailscale daemon reports a running node with an address that listener accepts.
func WatchHostTailnet(ctx context.Context, listener *net.TCPAddr) func() string {
	var endpoint atomic.Pointer[string]
	client := new(local.Client)
	go func() {
		ticker := time.NewTicker(30 * time.Second)
		defer ticker.Stop()
		for {
			probe, cancel := context.WithTimeout(ctx, time.Second)
			status, err := client.StatusWithoutPeers(probe)
			cancel()
			value := ""
			if err == nil && status.BackendState == "Running" {
				value = hostTailnetEndpoint(listener, status.TailscaleIPs)
			}
			endpoint.Store(&value)
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
			}
		}
	}()
	return func() string {
		if value := endpoint.Load(); value != nil {
			return *value
		}
		return ""
	}
}

func hostTailnetEndpoint(listener *net.TCPAddr, ips []netip.Addr) string {
	for _, ip := range ips {
		if listener.IP.IsUnspecified() {
			if listener.IP.To4() != nil && !ip.Is4() {
				continue
			}
		} else if !listener.IP.Equal(net.IP(ip.AsSlice())) {
			continue
		}
		if endpoint := DiscoveryTailnetAddress("http://" + net.JoinHostPort(ip.String(), strconv.Itoa(listener.Port))); endpoint != "" {
			return endpoint
		}
	}
	return ""
}
