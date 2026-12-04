package web

import (
	"encoding/json"
	"errors"
	"net/http"
	"regexp"
	"strings"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/aurasync"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/database"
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
	return !paired || dev.CanManageProfiles || aurasync.AllowsProfile(dev.GrantedSyncProfiles(), id)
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
	available := map[string]bool{aurasync.MainProfile: true}
	for _, row := range rows {
		available[row.ProfileID] = true
	}
	if s.AuraSync != nil {
		aliases, err := s.AuraSync.ProfileAliases(r.Context())
		if err != nil {
			writeErr(w, http.StatusInternalServerError, "Could not read active profiles.")
			return
		}
		for id := range aliases {
			delete(available, id)
		}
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

func (s *Server) listManagedProfiles(w http.ResponseWriter, r *http.Request) {
	if s.AuraSync == nil {
		writeErr(w, http.StatusServiceUnavailable, "AuraSync is turned off.")
		return
	}
	rows, err := s.db.GetUserProfiles(r.Context())
	if err != nil {
		writeErr(w, 500, "Could not read the profiles.")
		return
	}
	aliases, err := s.AuraSync.ProfileAliases(r.Context())
	if err != nil {
		writeErr(w, 500, "Could not read the profile links.")
		return
	}
	archives, err := s.AuraSync.ProfileArchives(r.Context())
	if err != nil {
		writeErr(w, 500, "Could not read the profile backups.")
		return
	}
	type managedProfile struct {
		database.UserProfile
		HasBackup bool   `json:"has_backup"`
		Device    string `json:"backup_device,omitempty"`
	}
	out := make([]managedProfile, 0, len(rows))
	for _, row := range rows {
		if _, retired := aliases[row.ProfileID]; retired {
			continue
		}
		archive, found := archives[row.ProfileID]
		var origin struct {
			Device string `json:"backup_device"`
		}
		_ = json.Unmarshal([]byte(archive), &origin)
		out = append(out, managedProfile{row, found, origin.Device})
	}
	writeJSON(w, 200, map[string]any{"profiles": out, "aliases": aliases})
}

func (s *Server) manageSyncProfile(w http.ResponseWriter, r *http.Request) {
	if s.AuraSync == nil {
		writeErr(w, 503, "AuraSync is turned off.")
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	id := r.PathValue("id")
	if !syncProfileID.MatchString(id) {
		writeErr(w, 400, "Invalid profile ID.")
		return
	}
	if operation := r.PathValue("operation"); operation != "" && operation != "backup" {
		writeErr(w, 404, "Ukjent profilhandling.")
		return
	}
	if r.PathValue("operation") == "backup" {
		if err := s.AuraSync.DeleteProfileArchive(r.Context(), id); err != nil {
			writeErr(w, 500, "Could not delete the backup.")
			return
		}
		writeJSON(w, 200, map[string]bool{"ok": true})
		return
	}
	if id == "p_admin" || id == "main" || id == "default" {
		writeErr(w, 409, "The main profile cannot be deleted.")
		return
	}
	aliases, err := s.AuraSync.ProfileAliases(r.Context())
	if err != nil {
		writeErr(w, 500, "Could not read the profile links.")
		return
	}
	if target, retired := aliases[id]; retired {
		if target != "" {
			writeErr(w, 409, "The profile is already merged.")
			return
		}
	} else {
		rows, err := s.db.GetUserProfiles(r.Context())
		if err != nil {
			writeErr(w, 500, "Could not read the profiles.")
			return
		}
		known := false
		for _, row := range rows {
			if row.ProfileID == id {
				known = true
				break
			}
		}
		if !known {
			writeErr(w, 404, "Profile not found.")
			return
		}
		if err := s.AuraSync.RetireProfile(r.Context(), "", id, ""); err != nil {
			writeErr(w, 500, "Could not delete the profile.")
			return
		}
	}
	if err := s.db.DeleteUserProfile(r.Context(), id); err != nil {
		writeErr(w, 500, "The sync data was deleted, but the profile could not be removed.")
		return
	}
	writeJSON(w, 200, map[string]bool{"ok": true})
}

func (s *Server) mergeSyncProfiles(w http.ResponseWriter, r *http.Request) {
	if s.AuraSync == nil {
		writeErr(w, 503, "AuraSync is turned off.")
		return
	}
	var input struct {
		Keep   string `json:"keep"`
		Remove string `json:"remove"`
	}
	if !readJSON(w, r, &input) {
		return
	}
	if input.Keep == input.Remove || !syncProfileID.MatchString(input.Keep) || !syncProfileID.MatchString(input.Remove) {
		writeErr(w, 400, "Velg to forskjellige profiler.")
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	rows, err := s.db.GetUserProfiles(r.Context())
	if err != nil {
		writeErr(w, 500, "Could not read the profiles.")
		return
	}
	profiles := make(map[string]database.UserProfile)
	for _, row := range rows {
		profiles[row.ProfileID] = row
	}
	primary, ok := profiles[input.Keep]
	secondary, exists := profiles[input.Remove]
	if !ok || !exists || primary.AgeGroup != secondary.AgeGroup || !strings.EqualFold(strings.TrimSpace(primary.Name), strings.TrimSpace(secondary.Name)) {
		writeErr(w, 409, "Only profiles with the same name and profile type can be merged.")
		return
	}
	canonical := input.Keep
	if input.Remove == "p_admin" {
		canonical = "p_admin"
	}
	if err := s.AuraSync.RetireProfile(r.Context(), input.Keep, input.Remove, canonical); err != nil {
		if errors.Is(err, aurasync.ErrProfileConflict) {
			writeErr(w, 409, "One of the profiles is already merged or deleted.")
			return
		}
		writeErr(w, 500, "Could not merge the profiles.")
		return
	}
	if canonical != primary.ProfileID {
		primary.ProfileID = canonical
		primary.UpdatedAt = 0
		if err := s.db.SaveUserProfile(r.Context(), primary); err != nil {
			writeErr(w, 500, "The sync data was merged, but the profile details could not be updated.")
			return
		}
	}
	writeJSON(w, 200, map[string]string{"profile_id": canonical})
}

func (s *Server) restoreDeletedSyncProfile(w http.ResponseWriter, r *http.Request) {
	if s.AuraSync == nil {
		writeErr(w, 503, "AuraSync is turned off.")
		return
	}
	id := r.PathValue("id")
	if !syncProfileID.MatchString(id) || id == "p_admin" || id == "main" || id == "default" {
		writeErr(w, 400, "Invalid profile ID.")
		return
	}
	var profile database.UserProfile
	if !readJSON(w, r, &profile) {
		return
	}
	profile.ProfileID = id
	profile.Name = strings.TrimSpace(profile.Name)
	if profile.Name == "" {
		writeErr(w, 400, "Profilnavnet mangler.")
		return
	}

	s.mu.Lock()
	defer s.mu.Unlock()
	aliases, err := s.AuraSync.ProfileAliases(r.Context())
	if err != nil {
		writeErr(w, 500, "Could not read the profile links.")
		return
	}
	if target, deleted := aliases[id]; !deleted || target != "" {
		writeErr(w, 409, "AuraCore can only restore a deleted profile.")
		return
	}
	if err := s.db.SaveUserProfile(r.Context(), profile); err != nil {
		writeErr(w, 500, "Could not create the profile again.")
		return
	}
	if err := s.AuraSync.RestoreDeletedProfile(r.Context(), id); err != nil {
		writeErr(w, 500, "Could not reopen the profile for sync.")
		return
	}
	writeJSON(w, 200, map[string]bool{"ok": true})
}

func (s *Server) activeSyncProfile(w http.ResponseWriter, r *http.Request, id string) bool {
	if s.AuraSync == nil {
		return true
	}
	aliases, err := s.AuraSync.ProfileAliases(r.Context())
	if err != nil {
		writeErr(w, 500, "Could not read the profile links.")
		return false
	}
	if canonical, retired := aliases[id]; retired {
		writeJSON(w, 409, map[string]string{"error": "retired_profile", "canonical_profile_id": canonical})
		return false
	}
	return true
}
