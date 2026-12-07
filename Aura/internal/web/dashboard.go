package web

import (
	"net/http"
	"regexp"
	"strings"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// The admin page's home screen layout: modules in order and shortcuts. Saved in AuraCore so it is the
// same in every browser.

var (
	dashboardModules = map[string]bool{"core": true, "home": true, "music": true, "remote": true, "sync": true,
		"shortcuts": true, "scenes": true, "climate": true, "lights": true, "events": true, "devices": true, "power": true,
		"weather": true, "departures": true, "media": true, "films": true}
	shortcutKinds  = map[string]bool{"page": true, "scene": true, "device": true, "action": true}
	shortcutTarget = regexp.MustCompile(`^[A-Za-z0-9_.:|-]{1,120}$`)
	shortcutID     = regexp.MustCompile(`^[A-Za-z0-9_-]{1,40}$`)
)

func (s *Server) getDashboard(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.store.Get().Dashboard)
}

func (s *Server) putDashboard(w http.ResponseWriter, r *http.Request) {
	var in config.Dashboard
	if !readJSON(w, r, &in) {
		return
	}
	if len(in.Modules) > len(dashboardModules) || len(in.Shortcuts) > 24 {
		writeErr(w, http.StatusBadRequest, "Too many modules or shortcuts.")
		return
	}
	seen := map[string]bool{}
	for _, m := range in.Modules {
		if !dashboardModules[m] || seen[m] {
			writeErr(w, http.StatusBadRequest, "Unknown or repeated module: "+m)
			return
		}
		seen[m] = true
	}
	for i, sc := range in.Shortcuts {
		sc.Label = strings.TrimSpace(sc.Label)
		if !shortcutID.MatchString(sc.ID) || !shortcutKinds[sc.Kind] || !shortcutTarget.MatchString(sc.Target) ||
			sc.Label == "" || len([]rune(sc.Label)) > 40 {
			writeErr(w, http.StatusBadRequest, "Invalid shortcut.")
			return
		}
		in.Shortcuts[i] = sc
	}
	// A list that is set but empty keeps one module, so the home screen is never blank by mistake.
	if in.Modules != nil && len(in.Modules) == 0 {
		in.Modules = []string{"core"}
	}
	cfg, err := s.store.Update(func(c *config.Config) error {
		c.Dashboard = in
		return nil
	})
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, cfg.Dashboard)
}
