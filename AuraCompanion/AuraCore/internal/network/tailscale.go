package network

import (
	"context"
	"fmt"
	"log"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"tailscale.com/tsnet"
)

// TailscaleNode embeds an isolated Tailscale WireGuard node inside AuraCore.
type TailscaleNode struct {
	cfg     config.Tailscale
	dataDir string

	mu      sync.Mutex
	srv     *tsnet.Server
	ln      net.Listener
	ip      string
	magic   string
	running bool
	errStr  string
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
	n.Stop()
	n.mu.Lock()
	if cfg.Hostname == "" {
		cfg.Hostname = "auracore"
	}
	n.cfg = cfg
	n.mu.Unlock()
	return n.Start(ctx, handler)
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
		ln, err = tsServer.ListenTLS("tcp", ":443")
	} else {
		ln, err = tsServer.Listen("tcp", ":80")
	}
	if err != nil {
		n.errStr = err.Error()
		n.mu.Unlock()
		return fmt.Errorf("tailscale listen: %w", err)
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
				log.Printf("Tailscale fjernadgang aktiv på %s (MagicDNS: %s)", n.ip, n.magic)
				break
			}
		}
	}()

	go func() {
		httpSrv := &http.Server{Handler: handler}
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
