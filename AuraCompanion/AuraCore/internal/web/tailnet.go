package web

import (
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/network"
)

// Built-in Tailscale for Aura devices: a paired device asks AuraCore for a way into the tailnet and gets
// AuraCore's tailnet address plus its own single-use key, minted with the admin's Tailscale OAuth client.
// The device's built-in Tailscale (tsnet) then reaches AuraCore from anywhere without the Tailscale app.

type tailnetState struct {
	mu    sync.Mutex
	keys  *network.DeviceKeys
	sig   string
	asked map[string]time.Time // device ID → last key, to stop a device from minting keys in a loop
}

func deviceTag(cfg config.Tailscale) string {
	if t := strings.TrimSpace(cfg.DeviceTag); t != "" {
		return t
	}
	return "tag:aurabox"
}

// deviceKeys returns the minter for the current settings, keeping its cached OAuth token while they stay the same.
func (s *Server) deviceKeys(cfg config.Tailscale) *network.DeviceKeys {
	s.tailnet.mu.Lock()
	defer s.tailnet.mu.Unlock()
	sig := cfg.OAuthClientID + "\x00" + cfg.OAuthClientSecret + "\x00" + deviceTag(cfg)
	if s.tailnet.keys == nil || s.tailnet.sig != sig {
		s.tailnet.keys = &network.DeviceKeys{ClientID: cfg.OAuthClientID, ClientSecret: cfg.OAuthClientSecret, Tag: deviceTag(cfg)}
		s.tailnet.sig = sig
	}
	return s.tailnet.keys
}

// POST /api/v1/tailnet/join (paired device): AuraCore's tailnet address and a fresh device key.
func (s *Server) tailnetJoin(w http.ResponseWriter, r *http.Request) {
	dev := deviceFrom(r)
	cfg := s.store.Get().Tailscale
	address := ""
	if s.TailscaleNode != nil {
		address = s.TailscaleNode.Address()
	}
	if address == "" {
		writeErr(w, http.StatusConflict, "AuraCore is not on Tailscale.")
		return
	}
	if cfg.OAuthClientID == "" || cfg.OAuthClientSecret == "" {
		writeErr(w, http.StatusConflict, "Built-in Tailscale for devices is not set up in AuraCore.")
		return
	}
	s.tailnet.mu.Lock()
	if s.tailnet.asked == nil {
		s.tailnet.asked = map[string]time.Time{}
	}
	if last, ok := s.tailnet.asked[dev.ID]; ok && time.Since(last) < 2*time.Minute {
		s.tailnet.mu.Unlock()
		writeErr(w, http.StatusTooManyRequests, "Try again in a couple of minutes.")
		return
	}
	s.tailnet.asked[dev.ID] = time.Now()
	s.tailnet.mu.Unlock()

	key, err := s.deviceKeys(cfg).Mint(r.Context(), "Aura "+dev.Name)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"address": address, "auth_key": key, "tag": deviceTag(cfg)})
}

// POST /api/v1/admin/tailscale/oauth/test (admin): checks the OAuth client without creating anything.
func (s *Server) tailnetOAuthTest(w http.ResponseWriter, r *http.Request) {
	cfg := s.store.Get().Tailscale
	if cfg.OAuthClientID == "" || cfg.OAuthClientSecret == "" {
		writeErr(w, http.StatusBadRequest, "Enter the OAuth client ID and secret first.")
		return
	}
	if err := s.deviceKeys(cfg).Check(r.Context()); err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "detail": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "detail": "OAuth client accepted."})
}
