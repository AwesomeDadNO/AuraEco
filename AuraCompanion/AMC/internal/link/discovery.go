package link

import (
	"context"
	"net"
	"strconv"
	"strings"
	"sync"
	"time"
)

// AuraCortex discovery (TcpTransport in coretex.kt): apps broadcast PROBE to
// UDP port 47132 (AuraConnect's 47131 + 1) and every Aura device answers with
// HERE + fields "1|deviceId|name|TYPE|tcpPort". AMC answers with type SERVER
// and its HTTP port. Apps that predate the SERVER type skip the reply, so
// AMC never shows up as a TV or phone to pair with over AuraConnect.
const (
	DiscoveryPort = 47132
	probe         = "AURA-DISCOVER|1"
	here          = "AURA-HERE|"
	DeviceType    = "SERVER"
)

// Identity is what AMC announces.
type Identity func() (serverID, name string, httpPort int)

// Discovery answers AuraCortex discovery probes on the home network.
type Discovery struct {
	conn     net.PacketConn
	identity Identity
	mu       sync.Mutex
	window   time.Time
	count    int
}

// ListenDiscovery binds the UDP port (shared with other Aura apps on the
// same machine where the OS allows it).
func ListenDiscovery(port int, identity Identity) (*Discovery, error) {
	lc := net.ListenConfig{Control: reuseAddr}
	conn, err := lc.ListenPacket(context.Background(), "udp4", ":"+strconv.Itoa(port))
	if err != nil {
		return nil, err
	}
	return &Discovery{conn: conn, identity: identity}, nil
}

// Addr is the bound address.
func (d *Discovery) Addr() net.Addr { return d.conn.LocalAddr() }

// Serve answers probes until Close.
func (d *Discovery) Serve() error {
	buf := make([]byte, 256)
	for {
		n, from, err := d.conn.ReadFrom(buf)
		if err != nil {
			return err
		}
		if string(buf[:n]) != probe {
			continue
		}
		ua, ok := from.(*net.UDPAddr)
		if !ok || !isLocal(ua.IP) || !d.allow() {
			continue
		}
		id, name, port := d.identity()
		reply := here + joinFields("1", id, name, DeviceType, strconv.Itoa(port))
		d.conn.WriteTo([]byte(reply), from)
	}
}

func (d *Discovery) Close() error { return d.conn.Close() }

// allow limits replies to 20 per second, like coretex.
func (d *Discovery) allow() bool {
	d.mu.Lock()
	defer d.mu.Unlock()
	now := time.Now()
	if now.Sub(d.window) > time.Second {
		d.window, d.count = now, 0
	}
	d.count++
	return d.count <= 20
}

// joinFields matches ConnectCodec.joinFields in coretex.kt.
func joinFields(fields ...string) string {
	r := strings.NewReplacer("%", "%25", "|", "%7C", "\n", "%0A", "\r", "%0D")
	out := make([]string, len(fields))
	for i, f := range fields {
		out[i] = r.Replace(f)
	}
	return strings.Join(out, "|")
}

// isLocal matches AuraGuard.isLocalAddress: private, loopback and link-local only.
func isLocal(ip net.IP) bool {
	return ip.IsPrivate() || ip.IsLoopback() || ip.IsLinkLocalUnicast()
}

// LANAddresses lists this machine's private IPv4 addresses, for showing
// the server address on the admin page.
func LANAddresses() []string {
	var out []string
	ifaces, err := net.Interfaces()
	if err != nil {
		return nil
	}
	for _, ifc := range ifaces {
		if ifc.Flags&net.FlagUp == 0 || ifc.Flags&net.FlagLoopback != 0 {
			continue
		}
		addrs, _ := ifc.Addrs()
		for _, a := range addrs {
			if ipn, ok := a.(*net.IPNet); ok {
				if v4 := ipn.IP.To4(); v4 != nil && v4.IsPrivate() {
					out = append(out, v4.String())
				}
			}
		}
	}
	return out
}
