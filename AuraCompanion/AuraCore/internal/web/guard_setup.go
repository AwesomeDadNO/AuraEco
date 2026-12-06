package web

import (
	"encoding/json"
	"io"
	"net"
	"net/http"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/liveguard"
)

func (s *Server) guardConnectionStatus(w http.ResponseWriter, r *http.Request) {
	id := deviceFrom(r).ID
	ready := s.GuardDeviceHTTPS != nil && s.GuardPairingHTTPS != nil
	enabled, enrolled := true, false
	if s.GuardDeviceHTTPS != nil {
		enabled = s.GuardDeviceHTTPS.EnabledFor(id)
		enrolled = s.GuardDeviceHTTPS.HasIdentity(id)
	}
	cfg := s.store.Get().Tailscale
	tailnetReady := s.TailscaleNode != nil && s.TailscaleNode.Address() != "" && cfg.OAuthClientID != "" && cfg.OAuthClientSecret != "" && !deviceFrom(r).TailnetBlocked
	w.Header().Set("Cache-Control", "no-store")
	status := map[string]any{"guard_available": ready, "guard_enabled": enabled, "guard_enrolled": enrolled, "tailscale_available": tailnetReady}
	if s.TailscaleNode != nil {
		status["tailscale_url"] = s.TailscaleNode.Address()
	}
	if s.GuardDeviceHTTPS != nil {
		status["guard_device_port"] = s.GuardDeviceHTTPS.Addr.(*net.TCPAddr).Port
	}
	writeJSON(w, http.StatusOK, status)
}
func (s *Server) selfGuardEnrollment(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	if r.TLS == nil {
		writeErr(w, http.StatusUpgradeRequired, "Trusted HTTPS is required for AuraGuard enrollment.")
		return
	}
	decoder := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1024))
	decoder.DisallowUnknownFields()
	if decoder.Decode(&struct{}{}) != nil || decoder.Decode(new(any)) != io.EOF {
		writeErr(w, http.StatusBadRequest, "Enroll only the authenticated device.")
		return
	}
	if s.GuardPairingHTTPS == nil {
		writeErr(w, http.StatusServiceUnavailable, "AuraGuard is not ready on AuraCore.")
		return
	}
	offer, err := s.GuardPairingHTTPS.Offer(deviceFrom(r).ID)
	if err != nil {
		writeErr(w, http.StatusConflict, "AuraGuard enrollment is busy. Try again shortly.")
		return
	}
	writeJSON(w, http.StatusOK, offer)
}
func (s *Server) setConnectionGuard(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	if !liveguard.DeviceOnly(r.Context()) {
		writeErr(w, http.StatusForbidden, "Change AuraGuard using the protected device connection.")
		return
	}
	var body struct {
		Enabled *bool `json:"enabled"`
	}
	decoder := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1024))
	decoder.DisallowUnknownFields()
	if decoder.Decode(&body) != nil || body.Enabled == nil || decoder.Decode(new(any)) != io.EOF {
		writeErr(w, http.StatusBadRequest, "An enabled state is required.")
		return
	}
	if s.GuardDeviceHTTPS == nil {
		writeErr(w, http.StatusServiceUnavailable, "AuraGuard is unavailable.")
		return
	}
	if err := s.GuardDeviceHTTPS.SetEnabled(deviceFrom(r).ID, *body.Enabled); err != nil {
		writeErr(w, http.StatusInternalServerError, "Could not save AuraGuard preference.")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"enabled": *body.Enabled})
}
