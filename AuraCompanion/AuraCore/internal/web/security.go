package web

// AuraSecurity, part 1: AuraCore protecting itself.
//
//   - "The admin on this machine" (no password) only for requests that really come from this machine to a
//     localhost address, and never from a web page on another site (DNS rebinding, cross-site requests).
//   - Changes through the admin page are refused when a browser says they come from another site (CSRF).
//   - Wrong passwords and wrong pairing codes are counted per address by AuraGuard (internal/guard); too many
//     lock that address out for a while, growing each time. Many wrong pairing codes in total cancel every code.
//   - Security headers on every answer, and a strict content policy on the admin pages.
//   - Security events (refused logins, lock-outs, refused requests) are kept by AuraGuard for the security page.

import (
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/guard"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"
)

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

// guardVault is AuraGuard's vault, or nil when nothing is encrypted (tests without AuraGuard).
func (s *Server) guardVault() *guard.Vault {
	if s.guard == nil {
		return nil
	}
	return s.guard.Vault()
}
