package web

import (
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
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
	endpoint := s.advertisedTailnet()
	blocked := deviceFrom(r).TailnetBlocked
	tailnetReady := s.TailscaleNode != nil && s.TailscaleNode.Address() != "" && cfg.OAuthClientID != "" && cfg.OAuthClientSecret != "" && !blocked && deviceFrom(r).TailnetOwner == ""
	w.Header().Set("Cache-Control", "no-store")
	status := map[string]any{
		"guard_available": ready, "guard_enabled": enabled, "guard_enrolled": enrolled,
		"tailscale_available": tailnetReady, "tailscale_blocked": blocked, "tailscale_url": endpoint,
	}
	if s.GuardPairingHTTPS != nil {
		status["guard_pairing_port"] = s.GuardPairingHTTPS.Addr.(*net.TCPAddr).Port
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

// registerSiblingApp relies on a Guard-authenticated sponsor acting as the local broker.
// It never accepts a package name, tailnet address or ordinary bearer alone as proof of trust.
func (s *Server) registerSiblingApp(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	if !liveguard.DeviceOnly(r.Context()) {
		writeErr(w, http.StatusForbidden, "Register through the trusted app's AuraGuard connection.")
		return
	}
	if s.GuardPairingHTTPS == nil {
		writeErr(w, http.StatusServiceUnavailable, "AuraGuard enrollment is unavailable.")
		return
	}
	var request struct {
		DeviceID    string `json:"device_id"`
		Application string `json:"application"`
		Name        string `json:"name"`
	}
	decoder := json.NewDecoder(http.MaxBytesReader(w, r.Body, 2048))
	decoder.DisallowUnknownFields()
	if decoder.Decode(&request) != nil || decoder.Decode(new(any)) != io.EOF {
		writeErr(w, http.StatusBadRequest, "Invalid app registration.")
		return
	}
	token, device, err := s.devices.RegisterSibling(deviceFrom(r), request.DeviceID, request.Application, request.Name)
	switch {
	case errors.Is(err, auth.ErrBadDevice):
		writeErr(w, http.StatusBadRequest, "Invalid app identity.")
		return
	case errors.Is(err, auth.ErrInviteDenied):
		writeErr(w, http.StatusForbidden, "The source cannot register this app.")
		return
	case err != nil:
		writeErr(w, http.StatusInternalServerError, "App registration could not be saved.")
		return
	}
	offer, err := s.GuardPairingHTTPS.Offer(device.ID)
	if err != nil {
		if _, cleanupErr := s.removePairedDevice(device.ID, auth.HashToken(token)); cleanupErr != nil {
			writeErr(w, http.StatusInternalServerError, "Could not roll back app registration.")
			return
		}
		writeErr(w, http.StatusConflict, "AuraGuard enrollment is busy. Try again shortly.")
		return
	}
	tag, _ := pairedDeviceTag(device)
	writeJSON(w, http.StatusCreated, map[string]any{
		"device_id": device.ID, "application": device.Application, "tag": tag,
		"token": token, "guard_offer": offer, "tailscale_url": s.advertisedTailnet(),
	})
}
