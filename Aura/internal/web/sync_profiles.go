package web

import (
	"encoding/json"
	"errors"
	"net/http"
	"regexp"
	"strings"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auraconnect"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/liveguard"
)

var syncProfileID = regexp.MustCompile("^[a-zA-Z0-9_-]{1,128}$")

func (s *Server) profileManagementOriginOK(w http.ResponseWriter, r *http.Request) bool {
	if r.Method != http.MethodGet && (r.Header.Get("X-Aura-Profile-Management") != "1" || r.Header.Get("Sec-Fetch-Site") == "cross-site") {
		writeErr(w, http.StatusForbidden, "Profile changes must be started from AuraCore.")
		return false
	}
	return true
}

func (s *Server) requireProfileReader(h http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") == "" {
			if _, ok := s.loggedIn(r); ok {
				if s.profileManagementOriginOK(w, r) {
					h(w, r)
				}
				return
			}
		}
		s.requireDevice(h).ServeHTTP(w, r)
	})
}

func (s *Server) requireProfileManager(h http.HandlerFunc) http.Handler {
	return s.requireProfileReader(func(w http.ResponseWriter, r *http.Request) {
		dev, paired := r.Context().Value(deviceKey).(config.Device)
		if paired && !dev.CanManageProfiles {
			writeErr(w, http.StatusForbidden, "Profile management is disabled for this device.")
			return
		}
		h(w, r)
	})
}

func canReadProfile(r *http.Request, id string) bool {
	dev, paired := r.Context().Value(deviceKey).(config.Device)
	return !paired || dev.CanManageProfiles || auraconnect.AllowsProfile(dev.GrantedSyncProfiles(), id)
}

func (s *Server) guardedSyncRoute(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if liveguard.DeviceOnly(r.Context()) {
			token := auth.BearerToken(r)
			selectedProfile := r.Header.Get("X-Profile-ID")
			r = auraconnect.WithDeviceScope(r, func() (auraconnect.DeviceScope, bool) {
				device, ok := s.devices.AuthenticateToken(token)
				return auraconnect.DeviceScope{ID: device.ID, Profiles: device.GrantedSyncProfiles(), ManageProfiles: device.CanManageProfiles, SelectedProfile: selectedProfile}, ok
			})
		}

		if !liveguard.DeviceOnly(r.Context()) && r.URL.Path == "/api/auraconnect/dispatch" && auth.BearerToken(r) != "" {
			token := auth.BearerToken(r)
			r = auraconnect.WithProfileEventScope(r, func() (auraconnect.DeviceScope, bool) {
				device, ok := s.devices.AuthenticateToken(token)
				return auraconnect.DeviceScope{ID: device.ID, Profiles: device.GrantedSyncProfiles()}, ok
			})
		}
		next.ServeHTTP(w, r)
	})
}

// authorizeAuraConnect enforces TLS (when RequireTLS is enabled) and paired device or admin session authentication.
func (s *Server) authorizeAuraConnect(w http.ResponseWriter, r *http.Request) bool {
	if s.store.Get().Security.RequireTLS && !encrypted(r) {
		writeErr(w, http.StatusUpgradeRequired, "HTTPS is required for AuraConnect.")
		return false
	}
	if _, ok := s.loggedIn(r); ok {
		return true
	}
	authHdr := strings.TrimSpace(r.Header.Get("Authorization"))
	if strings.HasPrefix(authHdr, "Bearer ") {
		token := strings.TrimSpace(strings.TrimPrefix(authHdr, "Bearer "))
		if _, ok := s.devices.AuthenticateToken(token); ok {
			return true
		}
	}
	writeErr(w, http.StatusUnauthorized, "Unauthorized AuraConnect request.")
	return false
}

// authorizeDeviceProfile resolves the caller's authorized profile ID for profile-scoped endpoints (e.g. photos).
func (s *Server) authorizeDeviceProfile(w http.ResponseWriter, r *http.Request) (string, bool) {
	if s.store.Get().Security.RequireTLS && !encrypted(r) {
		writeErr(w, http.StatusUpgradeRequired, "HTTPS is required.")
		return "", false
	}
	isAdmin := false
	var granted []string
	authHdr := strings.TrimSpace(r.Header.Get("Authorization"))
	if strings.HasPrefix(authHdr, "Bearer ") {
		token := strings.TrimSpace(strings.TrimPrefix(authHdr, "Bearer "))
		dev, ok := s.devices.AuthenticateToken(token)
		if !ok {
			writeErr(w, http.StatusUnauthorized, "Unauthorized device token.")
			return "", false
		}
		granted = dev.GrantedSyncProfiles()
	} else if _, ok := s.loggedIn(r); ok {
		isAdmin = true
	} else {
		writeErr(w, http.StatusUnauthorized, "Unauthorized.")
		return "", false
	}

	profile, status := auraconnect.SelectProfile(r, granted, isAdmin)
	if status != http.StatusOK {
		writeErr(w, status, http.StatusText(status))
		return "", false
	}
	return profile, true
}

func (s *Server) adminDeviceProfiles(w http.ResponseWriter, r *http.Request) {
	if !s.profileManagementOriginOK(w, r) {
		return
	}
	var in struct {
		Profiles *[]string `json:"profiles"`
		Manage   *bool     `json:"manage_profiles"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if in.Profiles == nil || in.Manage == nil || len(*in.Profiles) > 128 {
		writeErr(w, http.StatusBadRequest, "Provide a profile list and a profile-management setting.")
		return
	}
	rows, err := s.db.GetUserProfiles(r.Context())
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Could not read profiles.")
		return
	}
	available := map[string]bool{auraconnect.MainProfile: true}
	for _, row := range rows {
		available[row.ProfileID] = true
	}
	grants := make([]string, 0, len(*in.Profiles))
	seen := map[string]bool{}
	for _, id := range *in.Profiles {
		if !syncProfileID.MatchString(id) || !available[id] {
			writeErr(w, http.StatusBadRequest, "Choose an active profile.")
			return
		}
		if !seen[id] {
			grants = append(grants, id)
			seen[id] = true
		}
	}
	_, err = s.store.Update(func(c *config.Config) error {
		id := r.PathValue("id")
		device, ok := c.Devices[id]
		if !ok {
			return errNoDevice
		}
		device.SyncProfiles = grants
		device.CanManageProfiles = *in.Manage
		c.Devices[id] = device
		return nil
	})
	if errors.Is(err, errNoDevice) {
		writeErr(w, http.StatusNotFound, "Paired device not found.")
		return
	}
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Could not save profile permissions.")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"profiles": grants, "manage_profiles": *in.Manage})
}

// profileContent exposes only the selected profile's media state, never the full snapshot.
func (s *Server) profileContent(w http.ResponseWriter, r *http.Request) {
	id := auraconnect.CanonicalProfile(r.PathValue("id"))
	if !syncProfileID.MatchString(id) {
		writeErr(w, http.StatusBadRequest, "Invalid profile")
		return
	}
	if !canReadProfile(r, id) {
		writeErr(w, http.StatusForbidden, "Profile access denied")
		return
	}
	if s.AuraConnect == nil || s.AuraConnect.Store() == nil {
		writeErr(w, http.StatusServiceUnavailable, "Sync is unavailable")
		return
	}
	state, err := s.AuraConnect.Store().ProfileState(id)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Could not read profile content")
		return
	}
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	_ = json.NewEncoder(w).Encode(state)
}
