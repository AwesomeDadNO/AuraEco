package main

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/http/httputil"
	"net/netip"
	"net/url"
	"os"
	"regexp"
	"runtime"
	"strconv"
	"strings"
	"sync/atomic"
	"time"

	"tailscale.com/tsnet"
)

type config struct {
	ProtocolVersion int
	TCPPorts        []int
	Address         string
	AuthKey         string
	StateDir        string
	Hostname        string   // device name on the tailnet, e.g. "aurabox-tv"
	DNS             []string // the system's DNS servers (Android): Go cannot read them there by itself
}

var hostnameChars = regexp.MustCompile(`[^a-z0-9-]+`)

func cleanHostname(name string) string {
	h := strings.Trim(hostnameChars.ReplaceAllString(strings.ToLower(name), "-"), "-")
	if len(h) > 63 {
		h = strings.Trim(h[:63], "-")
	}
	if h == "" {
		return "aurabox"
	}
	return h
}

// useDNS points Go's resolver at the given servers (then public ones). Needed on Android, where there is
// no /etc/resolv.conf and Go would otherwise ask 127.0.0.1.
func useDNS(servers []string) {
	_, androidProperties := os.Stat("/dev/__properties__")
	configureDNS(servers, runtime.GOOS == "android" || androidProperties == nil)
}
func configureDNS(servers []string, android bool) {
	// Upstream androiddns follows Android network changes and Private DNS.
	if android && net.DefaultResolver.Dial != nil {
		return
	}
	var list []string
	for _, s := range servers {
		if ip, err := netip.ParseAddr(strings.TrimSpace(s)); err == nil {
			list = append(list, net.JoinHostPort(ip.String(), "53"))
		}
	}
	if len(list) == 0 && !noResolvConf() {
		return
	}
	list = append(list, "1.1.1.1:53", "8.8.8.8:53")
	net.DefaultResolver = &net.Resolver{PreferGo: true, Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
		var d net.Dialer
		var last error
		for _, server := range list {
			c, err := d.DialContext(ctx, network, server)
			if err == nil {
				return c, nil
			}
			last = err
		}
		return nil, last
	}}
}

func noResolvConf() bool {
	_, err := os.Stat("/etc/resolv.conf")
	return err != nil
}

func allowedHost(host string) bool {
	if strings.HasSuffix(host, ".ts.net") {
		return true
	}
	ip, err := netip.ParseAddr(host)
	return err == nil && (netip.MustParsePrefix("100.64.0.0/10").Contains(ip) ||
		netip.MustParsePrefix("fd7a:115c:a1e0::/48").Contains(ip))
}

func run() error {
	var cfg config
	input := json.NewDecoder(os.Stdin)
	if err := input.Decode(&cfg); err != nil {
		return err
	}
	target, err := url.Parse(cfg.Address)
	if err != nil || target == nil || !allowedHost(target.Hostname()) || target.User != nil ||
		target.RawQuery != "" || target.Fragment != "" || (target.Path != "" && target.Path != "/") ||
		(target.Scheme != "http" && target.Scheme != "https") {
		return fmt.Errorf("invalid AuraCore tailnet address")
	}
	useDNS(cfg.DNS)
	node := &tsnet.Server{Hostname: cleanHostname(cfg.Hostname), Dir: cfg.StateDir, AuthKey: cfg.AuthKey, Logf: func(string, ...any) {}}
	defer node.Close()
	lifetime, stopLifetime := context.WithCancel(context.Background())
	defer stopLifetime()
	ctx, cancel := context.WithTimeout(lifetime, 60*time.Second)
	defer cancel()
	if _, err := node.Up(ctx); err != nil {
		code := "join_failed"
		if ctx.Err() != nil {
			code = "join_timeout"
		}
		if lc, e := node.LocalClient(); e == nil {
			probe, stop := context.WithTimeout(context.Background(), time.Second)
			if state, e := lc.Status(probe); e == nil {
				if state.BackendState == "NeedsLogin" {
					code = "needs_login"
				}
				if state.BackendState == "NeedsMachineAuth" {
					code = "approval_required"
				}
			}
			stop()
		}
		_ = json.NewEncoder(os.Stdout).Encode(map[string]any{"version": 2, "error": code, "detail": safeJoinError(err, cfg.AuthKey)})
		return fmt.Errorf("could not join tailnet")
	}
	tcpRoutes, err := openGuardTCPRoutes(lifetime, target.Hostname(), cfg.TCPPorts, node.Dial)
	if err != nil {
		return err
	}
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return err
	}
	defer listener.Close()
	key := make([]byte, 24)
	if _, err := rand.Read(key); err != nil {
		return err
	}
	prefix := "/" + hex.EncodeToString(key)
	var activeTarget atomic.Pointer[url.URL]
	activeTarget.Store(target)
	proxy := &httputil.ReverseProxy{
		Rewrite: func(r *httputil.ProxyRequest) {
			current := activeTarget.Load()
			r.SetURL(current)
			r.Out.Host = current.Host
		},
		Transport: &http.Transport{
			DialContext: node.Dial, TLSHandshakeTimeout: 10 * time.Second,
			ResponseHeaderTimeout: 45 * time.Second, IdleConnTimeout: 30 * time.Second,
		},
		ErrorLog: log.New(io.Discard, "", 0),
	}
	handler := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !strings.HasPrefix(r.URL.Path, prefix+"/api/") {
			http.NotFound(w, r)
			return
		}
		http.StripPrefix(prefix, proxy).ServeHTTP(w, r)
	})
	go func() {
		for {
			var update struct{ Address string }
			if input.Decode(&update) != nil {
				break
			}
			if next, err := updatedTarget(activeTarget.Load(), update.Address); err == nil {
				activeTarget.Store(next)
			}
		}
		stopLifetime()
		_ = listener.Close()
	}()
	base := fmt.Sprintf("http://%s%s", listener.Addr(), prefix)
	if cfg.ProtocolVersion >= 2 {
		_ = json.NewEncoder(os.Stdout).Encode(map[string]any{"version": 2, "base": base, "tcp_routes": tcpRoutes})
	} else {
		fmt.Println(base)
	}
	server := &http.Server{Handler: handler, ReadHeaderTimeout: 8 * time.Second}
	return server.Serve(listener)
}

func main() {
	if run() != nil {
		os.Exit(1)
	}
}

// openGuardTCPRoutes forwards opaque TLS bytes to this Core's advertised ports.
func openGuardTCPRoutes(ctx context.Context, host string, ports []int, dial func(context.Context, string, string) (net.Conn, error)) (map[string]string, error) {
	if len(ports) > 4 {
		return nil, fmt.Errorf("too many Guard ports")
	}
	seen := map[int]bool{}
	for _, port := range ports {
		if port < 1 || port > 65535 || port == 80 || port == 443 || seen[port] {
			return nil, fmt.Errorf("invalid Guard port")
		}
		seen[port] = true
	}
	if len(ports) > 0 && (host == "" || dial == nil) {
		return nil, fmt.Errorf("invalid Guard destination")
	}
	routes := map[string]string{}
	var listeners []net.Listener
	for _, port := range ports {
		listener, err := net.Listen("tcp4", "127.0.0.1:0")
		if err != nil {
			for _, old := range listeners {
				_ = old.Close()
			}
			return nil, err
		}
		listeners = append(listeners, listener)
		context.AfterFunc(ctx, func() { _ = listener.Close() })
		routes[strconv.Itoa(port)] = listener.Addr().String()
		destination := net.JoinHostPort(host, strconv.Itoa(port))
		slots := make(chan struct{}, 32)
		go func() {
			for {
				local, err := listener.Accept()
				if err != nil {
					return
				}
				select {
				case slots <- struct{}{}:
				default:
					_ = local.Close()
					continue
				}
				go func() {
					defer func() { <-slots }()
					defer local.Close()
					connect, stop := context.WithTimeout(ctx, 5*time.Second)
					remote, err := dial(connect, "tcp", destination)
					stop()
					if err != nil {
						return
					}
					defer remote.Close()
					closeOnCancel := context.AfterFunc(ctx, func() { _ = local.Close(); _ = remote.Close() })
					defer closeOnCancel()
					done := make(chan struct{}, 2)
					go func() { _, _ = io.Copy(remote, local); done <- struct{}{} }()
					go func() { _, _ = io.Copy(local, remote); done <- struct{}{} }()
					<-done
					_ = local.Close()
					_ = remote.Close()
					<-done
				}()
			}
		}()
	}
	return routes, nil
}

// Diagnostics stay useful without exposing a supplied key or other Tailscale secrets.
func safeJoinError(err error, key string) string {
	if err == nil {
		return ""
	}
	text := err.Error()
	if key != "" {
		text = strings.ReplaceAll(text, key, "[redacted]")
	}
	text = regexp.MustCompile(`tskey-[A-Za-z0-9_-]+`).ReplaceAllString(text, "[redacted]")
	text = strings.Join(strings.Fields(text), " ")
	if len(text) > 500 {
		text = text[:500]
	}
	return text
}

// Only authenticated application state may retarget this private relay, and only within the same Core host.
func updatedTarget(current *url.URL, address string) (*url.URL, error) {
	next, err := url.Parse(address)
	if err != nil || current == nil || !strings.EqualFold(next.Hostname(), current.Hostname()) || !allowedHost(next.Hostname()) || next.User != nil || next.RawQuery != "" || next.Fragment != "" || (next.Path != "" && next.Path != "/") || (next.Scheme != "http" && next.Scheme != "https") {
		return nil, fmt.Errorf("invalid Core address update")
	}
	return next, nil
}
