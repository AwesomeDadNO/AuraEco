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
	"strings"
	"time"

	"tailscale.com/tsnet"
)

type config struct {
	Address  string
	AuthKey  string
	StateDir string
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
	node := &tsnet.Server{Hostname: "aurabox", Dir: cfg.StateDir, AuthKey: cfg.AuthKey, Logf: func(string, ...any) {}}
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
