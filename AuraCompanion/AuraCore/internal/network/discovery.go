package network

import (
	"fmt"
	"net"
	"strings"
	"sync"
)

const DiscoveryPort = 47132

// DiscoveryListener listens on UDP 47132 for AuraConnect probes.
type DiscoveryListener struct {
	port       int
	identityFn func() (serverID, serverName string, httpPort int)

	mu   sync.Mutex
	conn *net.UDPConn
}

func ListenDiscovery(port int, identityFn func() (string, string, int)) (*DiscoveryListener, error) {
	conn, err := net.ListenUDP("udp", &net.UDPAddr{Port: port})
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
		n, addr, err := d.conn.ReadFromUDP(buf)
		if err != nil {
			return
		}
		msg := strings.TrimSpace(string(buf[:n]))
		if strings.HasPrefix(msg, "AURA-DISCOVER") {
			serverID, serverName, httpPort := d.identityFn()
			reply := fmt.Sprintf("AURA-HERE|1|%s|%s|CORE|%d", serverID, serverName, httpPort)
			_, _ = d.conn.WriteToUDP([]byte(reply), addr)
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
