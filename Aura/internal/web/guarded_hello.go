package web

import (
	"errors"
	"net/http"
	"strings"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auraconnect"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/liveguard"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/signurl"
)

// GuardedAuraConnectHello checks the current AuraCore device registration
// after the pilot has verified the TLS identity and its explicit device link.
func (s *Server) GuardedAuraConnectHello(deviceID, token string) (auraconnect.Hello, error) {
	device, ok := s.devices.AuthenticateToken(token)
	if !ok || device.ID != deviceID || s.AuraConnect == nil {
		return auraconnect.Hello{}, errors.New("AuraConnect device is not authorized")
	}
	profiles := device.GrantedSyncProfiles()
	if len(profiles) == 0 {
		return auraconnect.Hello{}, errors.New("AuraConnect device has no profile")
	}
	hello, err := s.AuraConnect.Hello()
	if err != nil {
		return auraconnect.Hello{}, err
	}
	if !auraconnect.AllowsProfile(profiles, hello.ActiveProfileID) {
		hello.ActiveProfileID = auraconnect.CanonicalProfile(profiles[0])
		hello.SnapshotAt = 0
	}
	return hello, nil
}

// GuardedDeviceToken binds the current device grant to the verified TLS identity.
func (s *Server) GuardedDeviceToken(deviceID, token string) bool {
	device, ok := s.devices.AuthenticateToken(token)
	return ok && device.ID == deviceID
}

func (s *Server) GuardDeviceExists(id string) bool {
	device, ok := s.store.Get().Devices[id]
	return ok && device.TokenHash != ""
}

func (s *Server) offerGuardPairing(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	if s.GuardPairingHTTPS == nil {
		writeErr(w, http.StatusNotFound, "AuraGuard pairing is disabled.")
		return
	}
	if !encrypted(r) && !(isLoopbackIP(clientIP(r)) && isLoopbackHost(r.Host)) {
		writeErr(w, http.StatusUpgradeRequired, "AuraGuard pairing requires HTTPS.")
		return
	}
	if r.Header.Get("X-Aura-Profile-Management") != "1" || r.Header.Get("Sec-Fetch-Site") == "cross-site" {
		writeErr(w, http.StatusForbidden, "Start AuraGuard pairing from AuraCore.")
		return
	}
	offer, err := s.GuardPairingHTTPS.Offer(r.PathValue("id"))
	if err != nil {
		writeErr(w, http.StatusBadRequest, "Could not authorize AuraGuard pairing for this device.")
		return
	}
	writeJSON(w, http.StatusOK, offer)
}

// enforceDeviceGuard covers the ordinary AuraCore API, including handlers
// that authenticate their own bearer token or play a previously signed link.
func (s *Server) enforceDeviceGuard(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if s.GuardDeviceHTTPS != nil && !liveguard.DeviceOnly(r.Context()) && strings.HasPrefix(r.URL.Path, "/api/") {
			requiresGuard := s.GuardDeviceHTTPS.RequiresGuard
			blocked := false
			if token := auth.BearerToken(r); token != "" {
				if device, ok := s.devices.AuthenticateToken(token); ok {
					blocked = requiresGuard(device.ID)
				}
			} else if deviceID := r.URL.Query().Get("d"); requiresGuard(deviceID) {
				if device, ok := signurl.Verify(s.store, r); ok {
					blocked = requiresGuard(device.ID)
				}
			}
			if blocked {
				w.Header().Set("Cache-Control", "no-store")
				writeJSON(w, http.StatusUpgradeRequired, map[string]string{
					"error": "auraguard_required", "detail": "This device must connect using AuraGuard.",
				})
				return
			}
		}
		next.ServeHTTP(w, r)
	})
}
