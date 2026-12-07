package dnsfilter

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"strings"
	"sync"
	"time"

	"golang.org/x/net/dns/dnsmessage"
)

// upstream is where names the filter lets through are asked: DNS over HTTPS, or plain DNS to an address.
type upstream struct {
	doh   string // https URL
	plain string // ip:port
}

func parseUpstream(s string) (upstream, error) {
	s = strings.TrimSpace(s)
	if strings.HasPrefix(s, "https://") {
		u, err := url.Parse(s)
		if err != nil || u.Host == "" {
			return upstream{}, fmt.Errorf("Not a valid DNS-over-HTTPS address: %s", s)
		}
		return upstream{doh: s}, nil
	}
	a, err := plainAddr(s)
	if err != nil {
		return upstream{}, fmt.Errorf("An upstream server is an https:// address or an IP address: %s", s)
	}
	return upstream{plain: a}, nil
}

// plainAddr is "ip" or "ip:port" as ip:port (port 53 when left out).
func plainAddr(s string) (string, error) {
	if ap, err := netip.ParseAddrPort(s); err == nil {
		return ap.String(), nil
	}
	a, err := netip.ParseAddr(strings.Trim(s, "[]"))
	if err != nil {
		return "", err
	}
	return netip.AddrPortFrom(a, 53).String(), nil
}

// bootstrap are the addresses of the well-known DNS-over-HTTPS servers, so reaching them never needs DNS (the
// machine AuraCore runs on may itself be asking AuraCore).
var bootstrap = map[string][]string{
	"cloudflare-dns.com":          {"1.1.1.1", "1.0.0.1"},
	"one.one.one.one":             {"1.1.1.1", "1.0.0.1"},
	"security.cloudflare-dns.com": {"1.1.1.2", "1.0.0.2"},
	"family.cloudflare-dns.com":   {"1.1.1.3", "1.0.0.3"},
	"dns.quad9.net":               {"9.9.9.9", "149.112.112.112"},
	"dns.google":                  {"8.8.8.8", "8.8.4.4"},
	"dns.adguard-dns.com":         {"94.140.14.14", "94.140.15.15"},
	"family.adguard-dns.com":      {"94.140.14.15", "94.140.15.16"},
	"dns.mullvad.net":             {"194.242.2.2"},
	"base.dns.mullvad.net":        {"194.242.2.4"},
}

type upstreams struct {
	mu     sync.Mutex
	list   []upstream
	router string

	http     *http.Client // DNS over HTTPS
	download *http.Client // block lists
	resolver *net.Resolver
}

func newUpstreams() *upstreams {
	u := &upstreams{}
	// Names that are not in bootstrap are looked up directly at Quad9 or Cloudflare, never through the system
	// (which may be AuraCore itself).
	u.resolver = &net.Resolver{PreferGo: true, Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
		var d net.Dialer
		c, err := d.DialContext(ctx, network, "9.9.9.9:53")
		if err != nil {
			c, err = d.DialContext(ctx, network, "1.1.1.1:53")
		}
		return c, err
	}}
	dial := func(ctx context.Context, network, addr string) (net.Conn, error) {
		host, port, err := net.SplitHostPort(addr)
		if err != nil {
			return nil, err
		}
		ips := bootstrap[host]
		if len(ips) == 0 {
			if _, err := netip.ParseAddr(host); err == nil {
				ips = []string{host}
			} else if ips, err = u.resolver.LookupHost(ctx, host); err != nil {
				return nil, err
			}
		}
		var d net.Dialer
		var last error
		for _, ip := range ips {
			c, err := d.DialContext(ctx, network, net.JoinHostPort(ip, port))
			if err == nil {
				return c, nil
			}
			last = err
		}
		return nil, last
	}
	tr := &http.Transport{DialContext: dial, ForceAttemptHTTP2: true, MaxIdleConns: 20, IdleConnTimeout: 90 * time.Second,
		TLSHandshakeTimeout: 5 * time.Second}
	u.http = &http.Client{Transport: tr, Timeout: 5 * time.Second}
	dl := &http.Transport{DialContext: dial, ForceAttemptHTTP2: true, TLSHandshakeTimeout: 10 * time.Second}
	u.download = &http.Client{Transport: dl, Timeout: 2 * time.Minute}
	return u
}

func (u *upstreams) set(list []string, router string) {
	var ups []upstream
	for _, s := range list {
		if x, err := parseUpstream(s); err == nil {
			ups = append(ups, x)
		}
	}
	r := ""
	if router != "" {
		r, _ = plainAddr(router)
	}
	u.mu.Lock()
	u.list, u.router = ups, r
	u.mu.Unlock()
}

func (u *upstreams) hasRouter() bool {
	u.mu.Lock()
	defer u.mu.Unlock()
	return u.router != ""
}

// ask passes q on to the upstreams in turn and returns the first answer.
func (u *upstreams) ask(ctx context.Context, q []byte) ([]byte, error) {
	u.mu.Lock()
	list := u.list
	u.mu.Unlock()
	if len(list) == 0 {
		return nil, errors.New("no upstream server")
	}
	var last error
	for _, x := range list {
		var resp []byte
		var err error
		if x.doh != "" {
			resp, err = u.askDoH(ctx, x.doh, q)
		} else {
			resp, err = askPlain(ctx, x.plain, q)
		}
		if err == nil {
			return resp, nil
		}
		last = err
		if ctx.Err() != nil {
			break
		}
	}
	return nil, last
}

func (u *upstreams) askRouter(ctx context.Context, q []byte) ([]byte, error) {
	u.mu.Lock()
	r := u.router
	u.mu.Unlock()
	if r == "" {
		return nil, errors.New("no router set")
	}
	return askPlain(ctx, r, q)
}

// reverse asks the router for a device's name.
func (u *upstreams) reverse(ctx context.Context, a netip.Addr) string {
	if !a.Is4() {
		return ""
	}
	b := a.As4()
	name, err := dnsmessage.NewName(fmt.Sprintf("%d.%d.%d.%d.in-addr.arpa.", b[3], b[2], b[1], b[0]))
	if err != nil {
		return ""
	}
	q, err := buildQuery(uint16(time.Now().UnixNano()), dnsmessage.Question{Name: name, Type: dnsmessage.TypePTR, Class: dnsmessage.ClassINET})
	if err != nil {
		return ""
	}
	resp, err := u.askRouter(ctx, q)
	if err != nil {
		return ""
	}
	var m dnsmessage.Message
	if m.Unpack(resp) != nil {
		return ""
	}
	for _, r := range m.Answers {
		if p, ok := r.Body.(*dnsmessage.PTRResource); ok {
			return strings.TrimSuffix(p.PTR.String(), ".")
		}
	}
	return ""
}

// askDoH sends q as RFC 8484 DNS over HTTPS (POST, id 0 so answers cache well).
func (u *upstreams) askDoH(ctx context.Context, endpoint string, q []byte) ([]byte, error) {
	if len(q) < 12 {
		return nil, errors.New("short query")
	}
	id := binary.BigEndian.Uint16(q)
	body := append([]byte(nil), q...)
	body[0], body[1] = 0, 0
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint, bytes.NewReader(body))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/dns-message")
	req.Header.Set("Accept", "application/dns-message")
	res, err := u.http.Do(req)
	if err != nil {
		return nil, err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("%s answered %s", endpoint, res.Status)
	}
	resp, err := io.ReadAll(io.LimitReader(res.Body, 65535))
	if err != nil {
		return nil, err
	}
	if len(resp) < 12 {
		return nil, errors.New("short answer")
	}
	binary.BigEndian.PutUint16(resp, id)
	return resp, nil
}

// askPlain sends q over UDP, and again over TCP when the answer is cut short.
func askPlain(ctx context.Context, addr string, q []byte) ([]byte, error) {
	if len(q) < 12 {
		return nil, errors.New("short query")
	}
	ctx, cancel := context.WithTimeout(ctx, 3*time.Second)
	defer cancel()
	var d net.Dialer
	c, err := d.DialContext(ctx, "udp", addr)
	if err != nil {
		return nil, err
	}
	defer c.Close()
	if dl, ok := ctx.Deadline(); ok {
		c.SetDeadline(dl)
	}
	if _, err := c.Write(q); err != nil {
		return nil, err
	}
	buf := make([]byte, 65535)
	for {
		n, err := c.Read(buf)
		if err != nil {
			return nil, err
		}
		if n < 12 || buf[0] != q[0] || buf[1] != q[1] {
			continue
		}
		if buf[2]&0x02 != 0 { // TC: ask again over TCP
			return askTCP(ctx, addr, q)
		}
		return append([]byte(nil), buf[:n]...), nil
	}
}

func askTCP(ctx context.Context, addr string, q []byte) ([]byte, error) {
	var d net.Dialer
	c, err := d.DialContext(ctx, "tcp", addr)
	if err != nil {
		return nil, err
	}
	defer c.Close()
	if dl, ok := ctx.Deadline(); ok {
		c.SetDeadline(dl)
	}
	msg := make([]byte, 2+len(q))
	binary.BigEndian.PutUint16(msg, uint16(len(q)))
	copy(msg[2:], q)
	if _, err := c.Write(msg); err != nil {
		return nil, err
	}
	var l [2]byte
	if _, err := io.ReadFull(c, l[:]); err != nil {
		return nil, err
	}
	resp := make([]byte, binary.BigEndian.Uint16(l[:]))
	if _, err := io.ReadFull(c, resp); err != nil {
		return nil, err
	}
	return resp, nil
}

// fetch downloads a block list (at most 64 MB).
func (u *upstreams) fetch(ctx context.Context, url string) ([]byte, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, url, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", "AuraCore-DNS-filter")
	res, err := u.download.Do(req)
	if err != nil {
		return nil, err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("the server answered %s", res.Status)
	}
	const max = 64 << 20
	b, err := io.ReadAll(io.LimitReader(res.Body, max+1))
	if err != nil {
		return nil, err
	}
	if len(b) > max {
		return nil, errors.New("the list is larger than 64 MB")
	}
	return b, nil
}
