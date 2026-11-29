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
	"strings"
	"time"

	"tailscale.com/tsnet"
)

type config struct {
	Address  string
	AuthKey  string
	StateDir string
	Hostname string   // device name on the tailnet, e.g. "aurabox-tv"
	DNS      []string // the system's DNS servers (Android): Go cannot read them there by itself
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
	if err := json.NewDecoder(os.Stdin).Decode(&cfg); err != nil {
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
	ctx, cancel := context.WithTimeout(context.Background(), 25*time.Second)
	defer cancel()
	if _, err := node.Up(ctx); err != nil {
		return fmt.Errorf("could not join tailnet")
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
	proxy := &httputil.ReverseProxy{
		Rewrite: func(r *httputil.ProxyRequest) {
			r.SetURL(target)
			r.Out.Host = target.Host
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
		_, _ = io.Copy(io.Discard, os.Stdin)
		_ = listener.Close()
	}()
	fmt.Printf("http://%s%s\n", listener.Addr(), prefix)
	server := &http.Server{Handler: handler, ReadHeaderTimeout: 8 * time.Second}
	return server.Serve(listener)
}

func main() {
	if run() != nil {
		os.Exit(1)
	}
}
