package network

import "net"

// ListenHTTPS binds the TCP socket that the caller wraps in TLS. When the default
// port is reserved (common on Windows), an available port is advertised instead.
func ListenHTTPS(address string, allowAvailablePort bool) (net.Listener, error) {
	listener, err := net.Listen("tcp", address)
	if err == nil || !allowAvailablePort {
		return listener, err
	}
	host, _, parseErr := net.SplitHostPort(address)
	if parseErr != nil {
		return nil, err
	}
	return net.Listen("tcp", net.JoinHostPort(host, "0"))
}
