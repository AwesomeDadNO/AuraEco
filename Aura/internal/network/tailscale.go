package network

import (
	"context"
	"crypto/tls"
	"fmt"
	"log"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"tailscale.com/ipn/ipnstate"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"tailscale.com/tsnet"
)

// TailscaleNode embeds an isolated Tailscale WireGuard node inside AuraCore.
type TailscaleNode struct {
	cfg     config.Tailscale
	dataDir string

	mu            sync.Mutex
	srv           *tsnet.Server
	ln            net.Listener
	ip            string
	magic         string
	running       bool
	errStr        string
	guardServices map[int]func(net.Listener)
	httpsCheck    func(context.Context, *tsnet.Server) error
}

func NewTailscaleNode(cfg config.Tailscale, dataDir string) *TailscaleNode {
	if cfg.Hostname == "" {
		cfg.Hostname = "auracore"
	}
	return &TailscaleNode{
		cfg:     cfg,
		dataDir: dataDir,
	}
}

func (n *TailscaleNode) UpdateConfig(ctx context.Context, cfg config.Tailscale, handler http.Handler) error {
	n.mu.Lock()
	previous := n.cfg
	server := n.srv
	check := n.httpsCheck
	n.mu.Unlock()
	if cfg.Hostname == "" {
		cfg.Hostname = "auracore"
	}
	// Validate the HTTPS prerequisites and certificate while the working node remains up.
	if cfg.Enabled && cfg.HTTPS && server != nil {
		if check == nil {
			check = prepareTailnetHTTPS
		}
		if err := check(ctx, server); err != nil {
			return err
		}
	}
	// Switching the web listener must not tear down AuraGuard or the tailnet identity.
	if server != nil && cfg.Enabled && previous.Enabled && cfg.Hostname == previous.Hostname && cfg.AuthKey == previous.AuthKey && cfg.HTTPS != previous.HTTPS {
		var next net.Listener
		var err error
		if cfg.HTTPS {
			next, err = server.ListenTLS("tcp", ":443")
		} else {
			next, err = server.Listen("tcp", ":80")
		}
		if err != nil {
			return err
		}
		n.mu.Lock()
		old := n.ln
		n.cfg = cfg
		n.ln = next
		n.mu.Unlock()
		go func() { _ = (&http.Server{Handler: handler, ReadHeaderTimeout: 10 * time.Second}).Serve(next) }()
		// Retire the previous listener immediately after its replacement is ready.
		if old != nil {
			_ = old.Close()
		}
		return nil
	}
	n.Stop()
	n.mu.Lock()
	n.cfg = cfg
	n.mu.Unlock()
	if err := n.Start(ctx, handler); err != nil {
		n.mu.Lock()
		n.cfg = previous
		n.mu.Unlock()
		if recovery := n.Start(context.WithoutCancel(ctx), handler); recovery != nil {
			return fmt.Errorf("Tailscale change failed: %v; previous connection could not restart: %w", err, recovery)
		}
		return fmt.Errorf("Tailscale change was not applied; previous connection restored: %w", err)
	}
	return nil
}

func tailnetHTTPSDomain(st *ipnstate.Status) (string, error) {
	if st == nil || st.CurrentTailnet == nil || !st.CurrentTailnet.MagicDNSEnabled {
		return "", fmt.Errorf("enable MagicDNS in the Tailscale admin console before enabling HTTPS")
	}
	if len(st.CertDomains) == 0 {
		return "", fmt.Errorf("enable HTTPS certificates in the Tailscale admin console (DNS page) before enabling HTTPS in AuraCore")
	}
	if st.Self == nil {
		return "", fmt.Errorf("Tailscale device identity is not ready")
	}
	name := strings.TrimSuffix(st.Self.DNSName, ".")
	if name == "" || !slices.Contains(st.CertDomains, name) {
		return "", fmt.Errorf("Tailscale HTTPS certificate is not available for this device's MagicDNS name")
	}
	return name, nil
}
func prepareTailnetHTTPS(parent context.Context, server *tsnet.Server) error {
	ctx, cancel := context.WithTimeout(parent, 30*time.Second)
	defer cancel()
	st, err := server.Up(ctx)
	if err != nil {
		return err
	}
	name, err := tailnetHTTPSDomain(st)
	if err != nil {
		return err
	}
	lc, err := server.LocalClient()
	if err != nil {
		return err
	}
	cert, key, err := lc.CertPair(ctx, name)
	if err != nil {
		return fmt.Errorf("could not obtain the Tailscale HTTPS certificate: %w", err)
	}
	defer clear(key)
	if _, err = tls.X509KeyPair(cert, key); err != nil {
		return fmt.Errorf("invalid Tailscale HTTPS certificate: %w", err)
	}
	return nil
}

func (n *TailscaleNode) Start(ctx context.Context, handler http.Handler) error {
	n.mu.Lock()
	if n.running {
		n.mu.Unlock()
		return nil
	}
	if !n.cfg.Enabled || n.cfg.AuthKey == "" {
		n.mu.Unlock()
		return nil
	}

	stateDir := filepath.Join(n.dataDir, "tailscale")
	if err := os.MkdirAll(stateDir, 0o700); err != nil {
		n.mu.Unlock()
		return err
	}

	tsServer := &tsnet.Server{
		Hostname: n.cfg.Hostname,
		Dir:      stateDir,
		AuthKey:  n.cfg.AuthKey,
		Logf:     func(format string, args ...any) { log.Printf("tailscale: "+format, args...) },
	}

	var ln net.Listener
	var err error
	if n.cfg.HTTPS {
		err = prepareTailnetHTTPS(ctx, tsServer)
		if err == nil {
			ln, err = tsServer.ListenTLS("tcp", ":443")
		}
	} else {
		ln, err = tsServer.Listen("tcp", ":80")
	}
	if err != nil {
		_ = tsServer.Close()
		n.errStr = err.Error()
		n.mu.Unlock()
		return fmt.Errorf("tailscale listen: %w", err)
	}

	for port, serve := range n.guardServices {
		listener, err := tsServer.Listen("tcp", fmt.Sprintf(":%d", port))
		if err != nil {
			_ = ln.Close()
			_ = tsServer.Close()
			n.errStr = err.Error()
			n.mu.Unlock()
			return err
		}
		serve(listener)
	}
	n.srv = tsServer
	n.ln = ln
	n.running = true
	n.errStr = ""
	n.ip = ""
	n.magic = ""
	n.mu.Unlock()

	// Poll status in background until IP & MagicDNS are assigned
	go func() {
		for i := 0; i < 20; i++ {
			time.Sleep(1 * time.Second)
			lc, err := tsServer.LocalClient()
			if err != nil {
				continue
			}
			st, err := lc.Status(context.Background())
			if err == nil && st.Self != nil && len(st.Self.TailscaleIPs) > 0 {
				n.mu.Lock()
				n.ip = st.Self.TailscaleIPs[0].String()
				n.magic = strings.TrimRight(st.Self.DNSName, ".")
				n.mu.Unlock()
				log.Printf("Tailscale remote access on %s (MagicDNS: %s)", n.ip, n.magic)
				break
			}
		}
	}()

	go func() {
		httpSrv := &http.Server{Handler: handler, ReadHeaderTimeout: 10 * time.Second}
		_ = httpSrv.Serve(ln)
	}()

	return nil
}

// Address is AuraCore's tailnet URL (MagicDNS name), or "" until the node is up.
func (n *TailscaleNode) Address() string {
	n.mu.Lock()
	defer n.mu.Unlock()
	if !n.running || n.magic == "" {
		return ""
	}
	if n.cfg.HTTPS {
		return "https://" + n.magic
	}
	return "http://" + n.magic
}

func (n *TailscaleNode) Stop() {
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.ln != nil {
		_ = n.ln.Close()
		n.ln = nil
	}
	if n.srv != nil {
		_ = n.srv.Close()
		n.srv = nil
	}
	n.running = false
}

type NodeStatus struct {
	Running  bool   `json:"running"`
	Hostname string `json:"hostname"`
	IP       string `json:"ip,omitempty"`
	MagicDNS string `json:"magic_dns,omitempty"`
	Error    string `json:"error,omitempty"`
}

func (n *TailscaleNode) Status() NodeStatus {
	n.mu.Lock()
	defer n.mu.Unlock()
	return NodeStatus{
		Running:  n.running,
		Hostname: n.cfg.Hostname,
		IP:       n.ip,
		MagicDNS: n.magic,
		Error:    n.errStr,
	}
}
