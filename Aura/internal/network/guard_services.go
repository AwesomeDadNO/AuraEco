package network

import (
	"errors"
	"fmt"
	"net"
)

// RegisterGuardService preserves the Guard TLS handler on a separate tailnet socket.
// Only internal startup code registers services; no request can select a target.
func (n *TailscaleNode) RegisterGuardService(port int, serve func(net.Listener)) error {
	if port < 1 || port > 65535 || port == 80 || port == 443 || serve == nil {
		return errors.New("invalid AuraGuard service")
	}
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.guardServices == nil {
		n.guardServices = map[int]func(net.Listener){}
	}
	if _, exists := n.guardServices[port]; exists {
		return errors.New("AuraGuard service already registered")
	}
	if n.srv != nil {
		listener, err := n.srv.Listen("tcp", fmt.Sprintf(":%d", port))
		if err != nil {
			return err
		}
		serve(listener)
	}
	n.guardServices[port] = serve
	return nil
}
