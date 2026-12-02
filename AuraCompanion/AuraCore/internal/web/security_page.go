package web

// The security page: what AuraCore protects, what is still open, and what has happened (refused logins,
// lock-outs, refused requests from other sites).

import (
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
}

func (s *Server) registerSecurityRoutes(mux *http.ServeMux) {
	mux.Handle("GET /api/v1/security", s.requireAdmin(s.getSecurity))
}

func (s *Server) securityChecks(r *http.Request) []securityCheck {
	c := s.store.Get()
	checks := []securityCheck{
		{ID: "login", Status: "ok", Title: "Login protection",
			Detail: "Five wrong passwords lock the sender out, longer each time. Wrong pairing codes do the same, and many of them cancel every open code."},
		{ID: "browser", Status: "ok", Title: "Protection against other websites",
			Detail: "Web pages on other sites cannot act as the admin, and a device that only claims to be this machine is refused."},
	}
	if r.TLS != nil {
		checks = append(checks, securityCheck{ID: "lan", Variant: "https", Status: "ok", Title: "Encrypted connection",
			Detail: "This page is reached over HTTPS."})
	} else {
		checks = append(checks, securityCheck{ID: "lan", Variant: "plain", Status: "bad", Title: "Traffic on the home network is not encrypted",
			Detail: "Aura devices and this page talk to AuraCore without encryption on the home network, so someone on the same network could read it. Encryption is being added."})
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
	events := s.guard.recent()
	if len(events) > 100 {
		events = events[:100]
	}
	writeJSON(w, http.StatusOK, map[string]any{"checks": s.securityChecks(r), "events": events})
}
