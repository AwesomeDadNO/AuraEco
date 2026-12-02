package web

// AuraSecurity, part 1: AuraCore protecting itself.
//
//   - "The admin on this machine" (no password) only for requests that really come from this machine to a
//     localhost address, and never from a web page on another site (DNS rebinding, cross-site requests).
//   - Changes through the admin page are refused when a browser says they come from another site (CSRF).
//   - Wrong passwords and wrong pairing codes are counted per address; too many lock that address out for a
//     while, growing each time. Many wrong pairing codes in total cancel every open code.
//   - Security headers on every answer, and a strict content policy on the admin pages.
//   - Security events (refused logins, lock-outs, refused requests) are kept for the security page.

import (
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"log"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"
)

// SecurityEvent is one thing the security page lists.
type SecurityEvent struct {
	At     time.Time `json:"at"`
	Kind   string    `json:"kind"` // login_failed, login_locked, pairing_failed, pairing_locked, codes_cancelled, cross_site
	From   string    `json:"from"`
	Detail string    `json:"detail,omitempty"`
}

type failures struct {
	count int
	locks int // how many times this address has been locked out (each lock-out is longer)
	until time.Time
	last  time.Time
}

type guard struct {
	mu        sync.Mutex
	fails     map[string]*failures
	events    []SecurityEvent
	claimMiss []time.Time                     // wrong pairing codes from anywhere, for the total limit
	onEvent   func(kind, from, detail string) // also writes each security event to the core's event log
}

func newGuard() *guard { return &guard{fails: map[string]*failures{}} }

// lockedFor reports how long key is still locked out (0 when it may try).
func (g *guard) lockedFor(key string) time.Duration {
	g.mu.Lock()
	defer g.mu.Unlock()
	if f := g.fails[key]; f != nil && time.Now().Before(f.until) {
		return time.Until(f.until).Round(time.Second)
	}
	return 0
}

// fail counts a wrong attempt; after limit of them the key is locked out for base, doubled each time it
// happens again, up to an hour. It reports whether this attempt caused a lock-out.
func (g *guard) fail(key string, limit int, base time.Duration) bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	now := time.Now()
	f := g.fails[key]
	if f == nil || now.Sub(f.last) > 24*time.Hour {
		f = &failures{}
		g.fails[key] = f
		if len(g.fails) > 10000 { // never grow without end: forget the oldest quiet entries
			for k, v := range g.fails {
				if now.Sub(v.last) > time.Hour {
					delete(g.fails, k)
				}
			}
		}
	}
	f.last = now
	f.count++
	if f.count < limit {
		return false
	}
	d := base << min(f.locks, 6)
	if d > time.Hour {
		d = time.Hour
	}
	f.until, f.count = now.Add(d), 0
	f.locks++
	return true
}

func (g *guard) succeed(key string) {
	g.mu.Lock()
	delete(g.fails, key)
	g.mu.Unlock()
}

func (g *guard) record(kind, from, detail string) {
	g.mu.Lock()
	g.events = append(g.events, SecurityEvent{At: time.Now().UTC(), Kind: kind, From: from, Detail: detail})
	if len(g.events) > 300 {
		g.events = g.events[len(g.events)-300:]
	}
	hook := g.onEvent
	g.mu.Unlock()
	log.Printf("Security: %s from %s %s", kind, from, detail)
	if hook != nil {
		hook(kind, from, detail)
	}
}

func (g *guard) recent() []SecurityEvent {
	g.mu.Lock()
	defer g.mu.Unlock()
	out := make([]SecurityEvent, 0, len(g.events))
	for i := len(g.events) - 1; i >= 0; i-- {
		out = append(out, g.events[i])
	}
	return out
}

// tooManyClaims counts a wrong pairing code from anywhere and reports when there have been so many in ten
// minutes that the open codes should be cancelled (someone is guessing from many addresses).
func (g *guard) tooManyClaims() bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	now := time.Now()
	keep := g.claimMiss[:0]
	for _, t := range g.claimMiss {
		if now.Sub(t) < 10*time.Minute {
			keep = append(keep, t)
		}
	}
	g.claimMiss = append(keep, now)
	if len(g.claimMiss) >= 30 {
		g.claimMiss = nil
		return true
	}
	return false
}

// clientIP is the address the connection comes from (headers like X-Forwarded-For are never trusted).
func clientIP(r *http.Request) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return host
}

func isLoopbackIP(s string) bool {
	ip := net.ParseIP(s)
	return ip != nil && ip.IsLoopback()
}

// isLoopbackHost reports whether the Host header names this machine (localhost, 127.0.0.1, [::1]).
// A web page that tricks the browser into reaching AuraCore (DNS rebinding) carries its own name here.
func isLoopbackHost(h string) bool {
	host := h
	if hh, _, err := net.SplitHostPort(h); err == nil {
		host = hh
	}
	host = strings.Trim(strings.ToLower(host), "[]")
	return host == "localhost" || isLoopbackIP(host)
}

// crossSite reports whether a browser says the request comes from another site. Programs that are not
// browsers send neither header and are not affected.
func crossSite(r *http.Request) bool {
	if sfs := r.Header.Get("Sec-Fetch-Site"); sfs != "" && sfs != "same-origin" && sfs != "none" {
		return true
	}
	if o := r.Header.Get("Origin"); o != "" {
		u, err := url.Parse(o)
		if o == "null" || err != nil || !strings.EqualFold(u.Host, r.Host) {
			return true
		}
	}
	return false
}

func safeMethod(m string) bool {
	return m == http.MethodGet || m == http.MethodHead || m == http.MethodOptions
}

// securityHeaders goes around every answer.
func securityHeaders(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		h := w.Header()
		h.Set("X-Content-Type-Options", "nosniff")
		h.Set("Referrer-Policy", "no-referrer")
		h.Set("X-Frame-Options", "DENY")
		h.Set("Cross-Origin-Opener-Policy", "same-origin")
		h.Set("Permissions-Policy", "camera=(), microphone=(), geolocation=(), payment=(), usb=()")
		if r.TLS != nil {
			h.Set("Strict-Transport-Security", "max-age=31536000")
		}
		next.ServeHTTP(w, r)
	})
}

// adminPagePolicy is the content policy for the admin and setup pages: only AuraCore's own scripts, no
// framing, no forms or connections to other sites.
const adminPagePolicy = "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; " +
	"media-src 'self' blob:; font-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'"

// encrypted reports whether the request reached AuraCore encrypted: over HTTPS, over Tailscale (WireGuard
// encrypts everything on the tailnet), or from this machine itself.
func encrypted(r *http.Request) bool {
	if r.TLS != nil {
		return true
	}
	ip := net.ParseIP(clientIP(r))
	if ip == nil {
		return false
	}
	return ip.IsLoopback() || tailnet4.Contains(ip) || tailnet6.Contains(ip)
}

var (
	_, tailnet4, _ = net.ParseCIDR("100.64.0.0/10")
	_, tailnet6, _ = net.ParseCIDR("fd7a:115c:a1e0::/48")
)

// deviceSeen remembers, per paired device, when it last talked to AuraCore and whether that was encrypted.
type deviceSeen struct {
	mu   sync.Mutex
	last map[string]seenAt
}

type seenAt struct {
	At        time.Time
	Encrypted bool
}

func newDeviceSeen() *deviceSeen { return &deviceSeen{last: map[string]seenAt{}} }

func (d *deviceSeen) note(id string, enc bool) {
	if d == nil {
		return
	}
	d.mu.Lock()
	d.last[id] = seenAt{time.Now(), enc}
	d.mu.Unlock()
}

// counts reports, among devices seen in the last week, how many talk encrypted and how many do not.
func (d *deviceSeen) counts() (enc, plain int, plainIDs []string) {
	if d == nil {
		return
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	for id, s := range d.last {
		if time.Since(s.At) > 7*24*time.Hour {
			continue
		}
		if s.Encrypted {
			enc++
		} else {
			plain++
			plainIDs = append(plainIDs, id)
		}
	}
	return
}

// deviceTransportOK notes how a paired device reached AuraCore and, when only encrypted connections are
// allowed, refuses plain HTTP (with where HTTPS is, so the app can switch).
func (s *Server) deviceTransportOK(w http.ResponseWriter, r *http.Request, dev config.Device) bool {
	enc := encrypted(r)
	s.seen.note(dev.ID, enc)
	if !enc && s.store.Get().Security.RequireTLS {
		writeJSON(w, http.StatusUpgradeRequired, map[string]any{"error": "tls_required",
			"detail": "AuraCore only accepts encrypted connections. Update the app.", "tls": s.tlsInfo()})
		return false
	}
	return true
}
