package web

import (
	"context"
	"errors"
	"net/http"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"
)

// Smart home API (Home Assistant). Reading and controlling is open to the admin page and to
// paired devices with remote-control rights (AuraBox, AuraAmp); changing the setup is admin only.

func (s *Server) registerHomeRoutes(mux *http.ServeMux) {
	mux.Handle("GET /api/v1/home", s.requireAdminOrRemote(s.getHome))
	mux.Handle("POST /api/v1/home/action", s.requireAdminOrRemote(s.homeAction))
	mux.Handle("PUT /api/v1/home/config", s.requireAdmin(s.putHomeConfig))
	mux.Handle("POST /api/v1/home/hue/discover", s.requireAdmin(s.discoverHue))
	mux.Handle("POST /api/v1/home/hue/pair", s.requireAdmin(s.pairHue))
	mux.Handle("DELETE /api/v1/home/hue", s.requireAdmin(s.forgetHue))
}

func (s *Server) discoverHue(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	found, err := s.home.DiscoverHue(ctx)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"bridges": found})
}

// pairHue asks the bridge for a key (the link button must have been pressed) and saves it.
func (s *Server) pairHue(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Address string `json:"address"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	addr, err := home.NormalizeHueAddress(in.Address)
	if err != nil || addr == "" {
		writeErr(w, http.StatusBadRequest, "Skriv inn IP-adressen til Hue-broen.")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	bridge, err := s.home.PairHue(ctx, addr)
	if errors.Is(err, home.ErrHueLinkButton) {
		writeJSON(w, http.StatusConflict, map[string]string{"error": "link_button", "detail": err.Error()})
		return
	}
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	if _, err := s.store.Update(func(c *config.Config) error { c.SmartHome.Hue = bridge; return nil }); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, s.home.Snapshot(ctx))
}

func (s *Server) forgetHue(w http.ResponseWriter, r *http.Request) {
	if _, err := s.store.Update(func(c *config.Config) error { c.SmartHome.Hue = config.HueBridge{}; return nil }); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, s.home.Snapshot(r.Context()))
}

// requireAdminOrRemote lets in a logged-in admin, or a paired device that may use remote control.
func (s *Server) requireAdminOrRemote(h http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if _, ok := s.loggedIn(r); ok {
			h(w, r)
			return
		}
		dev, ok := s.devices.AuthenticateToken(auth.BearerToken(r))
		if !ok || !dev.CanRemote {
			writeErr(w, http.StatusUnauthorized, "Du må logge inn.")
			return
		}
		h(w, r)
	})
}

func (s *Server) getHome(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
	defer cancel()
	writeJSON(w, http.StatusOK, s.home.Snapshot(ctx))
}

func (s *Server) homeAction(w http.ResponseWriter, r *http.Request) {
	var in home.Action
	if !readJSON(w, r, &in) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	if err := s.home.Do(ctx, in); err != nil {
		status := http.StatusBadGateway
		if errors.Is(err, home.ErrBadArgs) {
			status = http.StatusBadRequest
		} else if errors.Is(err, home.ErrSetup) {
			status = http.StatusConflict
		}
		writeErr(w, status, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

type homeConfigRequest struct {
	Enabled *bool              `json:"enabled"`
	Address *string            `json:"address"`
	APIKey  string             `json:"api_key"` // empty keeps the saved token
	Cinema  *config.CinemaMode `json:"cinema"`
}

func (s *Server) putHomeConfig(w http.ResponseWriter, r *http.Request) {
	var in homeConfigRequest
	if !readJSON(w, r, &in) {
		return
	}
	next := s.store.Get().SmartHome
	if in.Address != nil {
		addr, err := home.NormalizeAddress(*in.Address)
		if err != nil {
			writeErr(w, http.StatusBadRequest, err.Error())
			return
		}
		next.Address = addr
	}
	if key := strings.TrimSpace(in.APIKey); key != "" {
		next.APIKey = key
	}
	if in.Enabled != nil {
		next.Enabled = *in.Enabled
	}
	if in.Cinema != nil {
		c := *in.Cinema
		for _, id := range []string{c.OnPlay, c.OnPause, c.OnStop} {
			if id != "" && !strings.HasPrefix(id, "scene.") && !strings.HasPrefix(id, "script.") && !strings.HasPrefix(id, "hue:scene:") {
				writeErr(w, http.StatusBadRequest, "Kinomodus kan bare kjøre scener og skript.")
				return
			}
		}
		next.Cinema = c
	}
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	// A new address or token is checked before it is saved, so a typo never replaces a working setup.
	if (in.Address != nil || in.APIKey != "") && next.Enabled && next.Address != "" && next.APIKey != "" {
		if _, err := s.home.Test(ctx, next); err != nil {
			writeErr(w, http.StatusBadGateway, err.Error())
			return
		}
	}
	if _, err := s.store.Update(func(c *config.Config) error { c.SmartHome = next; return nil }); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	s.home.Forget()
	writeJSON(w, http.StatusOK, s.home.Snapshot(ctx))
}
