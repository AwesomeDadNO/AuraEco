package auraguard

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"time"
)

func loopbackDialTarget(address string) (string, error) {
	parsed, err := netip.ParseAddrPort(address)
	if err != nil || !parsed.Addr().IsLoopback() || parsed.Port() == 0 {
		return "", errors.New("auraguard: dial route must be an explicit loopback TCP endpoint")
	}
	return parsed.String(), nil
}

// UseLoopbackDial routes encrypted TLS bytes through a local tsnet forwarder.
// Call before making requests. TLS server-name, certificate and suite checks are unchanged.
func (c *DeviceHTTP) UseLoopbackDial(address string) error {
	target, err := loopbackDialTarget(address)
	if err != nil {
		return err
	}
	if c == nil || c.transport == nil {
		return errors.New("auraguard: device transport unavailable")
	}
	dialer := &net.Dialer{Timeout: 5 * time.Second, KeepAlive: 30 * time.Second}
	c.transport.DialContext = func(ctx context.Context, network, _ string) (net.Conn, error) {
		return dialer.DialContext(ctx, network, target)
	}
	return nil
}
