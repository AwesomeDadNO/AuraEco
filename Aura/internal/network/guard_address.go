package network

import "net/netip"

// GuardPrivateHost prefers a LAN interface; public and wildcard binds are never selected.
func GuardPrivateHost(addresses []string) string {
	tailnet := ""
	for _, raw := range addresses {
		prefix, err := netip.ParsePrefix(raw)
		if err != nil {
			continue
		}
		ip := prefix.Addr().Unmap()
		if ip.IsLoopback() || ip.IsUnspecified() || !ip.Is4() {
			continue
		}
		if ip.IsPrivate() {
			return ip.String()
		}
		if netip.MustParsePrefix("100.64.0.0/10").Contains(ip) {
			tailnet = ip.String()
		}
	}
	if tailnet != "" {
		return tailnet
	}
	return "127.0.0.1"
}
