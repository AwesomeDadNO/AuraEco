package network

import (
	"context"
	"fmt"
	"net"
	"net/url"
	"strconv"
	"strings"
	"sync"
)

const DiscoveryPort = 47132

// DiscoveryListener listens on UDP 47132 for AuraConnect and AMC probes.
type DiscoveryListener struct {
	port           int
	identityFn     func() (serverID, serverName string, httpPort int)
	tailnetAddress func() string

	mu   sync.Mutex
	conn net.PacketConn
}

func ListenDiscovery(port int, identityFn func() (string, string, int), tailnetAddress ...func() string) (*DiscoveryListener, error) {
	var endpoint func() string
	if len(tailnetAddress) > 0 {
		endpoint = tailnetAddress[0]
	}
	lc := net.ListenConfig{Control: reuseAddr}
	conn, err := lc.ListenPacket(context.Background(), "udp4", ":"+strconv.Itoa(port))
	if err != nil {
		return nil, err
	}
	return &DiscoveryListener{
		port:           port,
		identityFn:     identityFn,
		tailnetAddress: endpoint,
		conn:           conn,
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
			if msg == "AURA-DISCOVER|1|tailscale" && d.tailnetAddress != nil {
				if endpoint := DiscoveryTailnetAddress(d.tailnetAddress()); endpoint != "" {
					replyCore += "|" + endpoint
				}
			}
			_, _ = d.conn.WriteTo([]byte(replyCore), addr)
			replyServer := fmt.Sprintf("AURA-HERE|1|%s|%s|SERVER|%d", serverID, serverName, httpPort)
			_, _ = d.conn.WriteTo([]byte(replyServer), addr)
		}
	}
}

// DiscoveryTailnetAddress validates the public endpoint before using it in discovery and pairing.
func DiscoveryTailnetAddress(raw string) string {
	u, err := url.Parse(raw)
	if err != nil || u.Hostname() == "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" ||
		(u.Scheme != "http" && u.Scheme != "https") || (u.Path != "" && u.Path != "/") || strings.ContainsAny(raw, "|\r\n") {
		return ""
	}
	host := strings.ToLower(strings.TrimSuffix(u.Hostname(), "."))
	ip := net.ParseIP(host)
	if !strings.HasSuffix(host, ".ts.net") && (ip == nil || !isTailnetDiscoveryIP(ip)) {
		return ""
	}
	return u.String()
}

func isTailnetDiscoveryIP(ip net.IP) bool {
	v4 := ip.To4()
	if v4 != nil {
		return v4[0] == 100 && v4[1]&0xc0 == 0x40
	}
	v6 := ip.To16()
	return v6 != nil && v6[0] == 0xfd && v6[1] == 0x7a && v6[2] == 0x11 && v6[3] == 0x5c && v6[4] == 0xa1 && v6[5] == 0xe0
}

func (d *DiscoveryListener) Close() error {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.conn != nil {
		return d.conn.Close()
	}
	return nil
}
