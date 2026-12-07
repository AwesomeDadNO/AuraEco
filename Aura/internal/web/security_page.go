package web

// The security page: what AuraCore protects, what is still open, and what has happened (refused logins,
// lock-outs, refused requests from other sites).

import (
	"strings"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/guard"
	"net/http"
	"strconv"
)

// securityCheck is one line on the security page. Status is ok, warn or bad; Tab is where to fix it.
type securityCheck struct {
	ID      string         `json:"id"`
	Variant string         `json:"variant,omitempty"` // which wording the page shows (it translates by id + variant)
	Status  string         `json:"status"`
	Title   string         `json:"title"`
	Detail  string         `json:"detail"`
	Tab     string         `json:"tab,omitempty"`
	Numbers map[string]int `json:"numbers,omitempty"`
	Names   []string       `json:"names,omitempty"`
}

func (s *Server) registerSecurityRoutes(mux *http.ServeMux) {
	mux.Handle("GET /api/v1/security", s.requireAdmin(s.getSecurity))
	mux.Handle("PUT /api/v1/security", s.requireAdmin(s.putSecurity))
}

func (s *Server) securityChecks(r *http.Request) []securityCheck {
	c := s.store.Get()
	checks := []securityCheck{
		{ID: "login", Status: "ok", Title: "Login protection",
			Detail: "Five wrong passwords lock the sender out, longer each time. Wrong pairing codes do the same, and many of them cancel every open code."},
		{ID: "browser", Status: "ok", Title: "Protection against other websites",
			Detail: "Web pages on other sites cannot act as the admin, and a device that only claims to be this machine is refused."},
	}
	enc, plain, plainIDs := s.seen.counts()
	var plainNames []string
	for _, id := range plainIDs {
		if d, ok := c.Devices[id]; ok {
			plainNames = append(plainNames, d.Name)
		}
	}
	switch {
	case func() bool { port, _, _ := s.TLSStatus(); return port == 0 }():
		checks = append(checks, securityCheck{ID: "lan", Variant: "off", Status: "bad", Title: "Traffic on the home network is not encrypted",
			Detail: "HTTPS is off, so Aura devices talk to AuraCore without encryption on the home network."})
	case plain > 0:
		checks = append(checks, securityCheck{ID: "lan", Variant: "partial", Status: "warn", Title: "Some devices are not encrypted yet",
			Detail:  "Update the Aura app on these devices so they use HTTPS: " + strings.Join(plainNames, ", ") + ".",
			Numbers: map[string]int{"encrypted": enc, "plain": plain}, Names: plainNames})
	case c.Security.RequireTLS:
		checks = append(checks, securityCheck{ID: "lan", Variant: "required", Status: "ok", Title: "Only encrypted connections",
			Detail: "AuraCore refuses Aura devices that do not use HTTPS or Tailscale."})
	default:
		checks = append(checks, securityCheck{ID: "lan", Variant: "on", Status: "ok", Title: "Encrypted on the home network",
			Detail: "Aura devices talk to AuraCore over HTTPS, checked against AuraCore's own key.", Numbers: map[string]int{"encrypted": enc}})
	}
	ts := c.Tailscale
	switch {
	case !ts.Enabled:
		checks = append(checks, securityCheck{ID: "remote", Variant: "off", Status: "ok", Title: "Not reachable from outside",
			Detail: "AuraCore is only reachable on the home network.", Tab: "integrations"})
	case ts.HTTPS:
		checks = append(checks, securityCheck{ID: "remote", Variant: "https", Status: "ok", Title: "Remote access through Tailscale with HTTPS",
			Detail: "From outside, AuraCore is only reachable through Tailscale, encrypted end to end.", Tab: "integrations"})
	default:
		checks = append(checks, securityCheck{ID: "remote", Variant: "on", Status: "ok", Title: "Remote access through Tailscale",
			Detail: "From outside, AuraCore is only reachable through Tailscale, which encrypts everything.", Tab: "integrations"})
	}
	if f := s.dnsFilter(); f != nil && s.kernel != nil && s.kernel.Enabled("dns") {
		st, today := f.Status(), f.Stats()
		if st.Listening != "" {
			checks = append(checks, securityCheck{ID: "dns", Variant: "on", Status: "ok", Title: "The home network is filtered",
				Detail: "AuraGuard's DNS filter blocked " + strconv.Itoa(today.Blocked) + " of " + strconv.Itoa(today.Queries) + " lookups today.",
				Tab:    "dnsfilter", Numbers: map[string]int{"blocked": today.Blocked, "queries": today.Queries}})
		} else {
			checks = append(checks, securityCheck{ID: "dns", Variant: "failing", Status: "bad", Title: "The DNS filter is not running",
				Detail: st.Error, Tab: "dnsfilter"})
		}
	}
	remote, maintain := 0, 0
	for _, d := range c.Devices {
		if d.CanRemote {
			remote++
		}
		if d.CanMaintain {
			maintain++
		}
	}
	checks = append(checks, securityCheck{ID: "devices", Status: "ok", Title: strconv.Itoa(len(c.Devices)) + " paired devices",
		Detail: strconv.Itoa(remote) + " may control the home and play to others, " + strconv.Itoa(maintain) + " may restart AuraCore and make backups. Remove devices you no longer use.",
		Tab:    "devices", Numbers: map[string]int{"devices": len(c.Devices), "remote": remote, "maintain": maintain}})
	switch {
	case c.Backup.Key == "":
		checks = append(checks, securityCheck{ID: "backup", Variant: "none", Status: "warn", Title: "No backup password",
			Detail: "Without backups, a broken disk or a break-in can cost you everything. Set a backup password and turn on nightly backups.", Tab: "system"})
	case !c.Backup.Auto:
		checks = append(checks, securityCheck{ID: "backup", Variant: "manual", Status: "warn", Title: "Nightly backups are off",
			Detail: "Turn on nightly backups, preferably to another disk or a NAS.", Tab: "system"})
	default:
		checks = append(checks, securityCheck{ID: "backup", Variant: "auto", Status: "ok", Title: "Nightly encrypted backups",
			Detail: "Backups are encrypted with your backup password.", Tab: "system"})
	}
	return checks
}

func (s *Server) getSecurity(w http.ResponseWriter, r *http.Request) {
	events := s.guard.Recent()
	if len(events) > 100 {
		events = events[:100]
	}
	c := s.store.Get()
	_, _, httpsError := s.TLSStatus()
	writeJSON(w, http.StatusOK, map[string]any{"https_error": httpsError, "can_enable_https": s.EnableHTTPS != nil, "checks": s.securityChecks(r), "events": events,
		"require_tls": c.Security.RequireTLS, "auraguard_enabled": c.Security.UsesAuraGuard(), "tls": s.tlsInfo(), "page_encrypted": r.TLS != nil,
		"guard": map[string]any{"encrypted": s.guardVault() != nil, "key_protection": guard.KeyProtection(),
			"covers": []string{"settings_secrets", "event_log", "https_key", "sync_tokens", "room_photos", "backups"}}})
}

func (s *Server) putSecurity(w http.ResponseWriter, r *http.Request) {
	var in struct {
		RequireTLS       *bool `json:"require_tls"`
		AuraGuardEnabled *bool `json:"auraguard_enabled"`
		EnableHTTPS      bool  `json:"enable_https"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if in.EnableHTTPS {
		if s.EnableHTTPS == nil {
			writeErr(w, 503, "HTTPS startup is unavailable.")
			return
		}
		if err := s.EnableHTTPS(); err != nil {
			writeErr(w, 503, "Could not enable HTTPS: "+err.Error())
			return
		}
	}
	port, _, _ := s.TLSStatus()
	if in.RequireTLS != nil && *in.RequireTLS && port == 0 {
		writeErr(w, http.StatusConflict, "HTTPS is off, so AuraCore cannot require it.")
		return
	}
	if _, err := s.store.Update(func(c *config.Config) error {
		if in.RequireTLS != nil {
			c.Security.RequireTLS = *in.RequireTLS
		}
		if in.AuraGuardEnabled != nil {
			c.Security.AuraGuardEnabled = in.AuraGuardEnabled
		}
		return nil
	}); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	s.getSecurity(w, r)
}
