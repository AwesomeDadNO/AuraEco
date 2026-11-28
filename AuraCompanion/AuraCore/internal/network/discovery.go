package network

import (
	"context"
	"fmt"
	"net"
	"strconv"
	"strings"
	"sync"
)

const DiscoveryPort = 47132

// DiscoveryListener listens on UDP 47132 for AuraConnect and AMC probes.
type DiscoveryListener struct {
	port       int
	identityFn func() (serverID, serverName string, httpPort int)

	mu   sync.Mutex
	conn net.PacketConn
}

func ListenDiscovery(port int, identityFn func() (string, string, int)) (*DiscoveryListener, error) {
	lc := net.ListenConfig{Control: reuseAddr}
	conn, err := lc.ListenPacket(context.Background(), "udp4", ":"+strconv.Itoa(port))
	if err != nil {
		return nil, err
	}
	return &DiscoveryListener{
		port:       port,
		identityFn: identityFn,
		conn:       conn,
	}, nil
}

func (d *DiscoveryListener) Serve() {
	buf := make([]byte, 1024)
	for {
		n, addr, err := d.conn.ReadFrom(buf)
		if err != nil {
			return
		}
		msg := strings.TrimSpace(string(buf[:n]))
		if strings.HasPrefix(msg, "AURA-DISCOVER") || strings.HasPrefix(msg, "AMC-DISCOVER") {
			serverID, serverName, httpPort := d.identityFn()
			replyCore := fmt.Sprintf("AURA-HERE|1|%s|%s|CORE|%d", serverID, serverName, httpPort)
			_, _ = d.conn.WriteTo([]byte(replyCore), addr)
			replyServer := fmt.Sprintf("AURA-HERE|1|%s|%s|SERVER|%d", serverID, serverName, httpPort)
			_, _ = d.conn.WriteTo([]byte(replyServer), addr)
		}
	}
}

func (d *DiscoveryListener) Close() error {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.conn != nil {
		return d.conn.Close()
	}
	return nil
}
