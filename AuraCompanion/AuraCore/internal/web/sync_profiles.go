package web

import (
	"encoding/json"
	"errors"
	"net/http"
	"regexp"
	"strings"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/aurasync"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/database"
)

var syncProfileID = regexp.MustCompile("^[a-zA-Z0-9_-]{1,128}$")

func (s *Server) requireProfileManager(h http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if _, ok := s.loggedIn(r); ok {
			if r.Method != http.MethodGet && (r.Header.Get("X-Aura-Profile-Management") != "1" || r.Header.Get("Sec-Fetch-Site") == "cross-site") {
				writeErr(w, http.StatusForbidden, "Profilhandling må startes fra AuraCore.")
				return
			}
			h(w, r)
			return
		}
		s.requireDevice(h).ServeHTTP(w, r)
	})
}

func (s *Server) listManagedProfiles(w http.ResponseWriter, r *http.Request) {
	if s.AuraSync == nil {
		writeErr(w, http.StatusServiceUnavailable, "AuraSync er slått av.")
		return
	}
	rows, err := s.db.GetUserProfiles(r.Context())
	if err != nil {
		writeErr(w, 500, "Kunne ikke lese profiler.")
		return
	}
	aliases, err := s.AuraSync.ProfileAliases(r.Context())
	if err != nil {
		writeErr(w, 500, "Kunne ikke lese profilkoblinger.")
		return
	}
	archives, err := s.AuraSync.ProfileArchives(r.Context())
	if err != nil {
		writeErr(w, 500, "Kunne ikke lese profilbackuper.")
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
		writeErr(w, 503, "AuraSync er slått av.")
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	id := r.PathValue("id")
	if !syncProfileID.MatchString(id) {
		writeErr(w, 400, "Ugyldig profil-ID.")
		return
	}
	if operation := r.PathValue("operation"); operation != "" && operation != "backup" {
		writeErr(w, 404, "Ukjent profilhandling.")
		return
	}
	if r.PathValue("operation") == "backup" {
		if err := s.AuraSync.DeleteProfileArchive(r.Context(), id); err != nil {
			writeErr(w, 500, "Kunne ikke slette backup.")
			return
		}
		writeJSON(w, 200, map[string]bool{"ok": true})
		return
	}
	if id == "p_admin" || id == "main" || id == "default" {
		writeErr(w, 409, "Hovedprofilen kan ikke slettes.")
		return
	}
	aliases, err := s.AuraSync.ProfileAliases(r.Context())
	if err != nil {
		writeErr(w, 500, "Kunne ikke lese profilkoblinger.")
		return
	}
	if target, retired := aliases[id]; retired {
		if target != "" {
			writeErr(w, 409, "Profilen er allerede slått sammen.")
			return
		}
	} else {
		rows, err := s.db.GetUserProfiles(r.Context())
		if err != nil {
			writeErr(w, 500, "Kunne ikke lese profiler.")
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
			writeErr(w, 404, "Fant ikke profilen.")
			return
		}
		if err := s.AuraSync.RetireProfile(r.Context(), "", id, ""); err != nil {
			writeErr(w, 500, "Kunne ikke slette profilen.")
			return
		}
	}
	if err := s.db.DeleteUserProfile(r.Context(), id); err != nil {
		writeErr(w, 500, "Synkdata er slettet, men profilen kunne ikke fjernes.")
		return
	}
	writeJSON(w, 200, map[string]bool{"ok": true})
}

func (s *Server) mergeSyncProfiles(w http.ResponseWriter, r *http.Request) {
	if s.AuraSync == nil {
		writeErr(w, 503, "AuraSync er slått av.")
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
		writeErr(w, 500, "Kunne ikke lese profiler.")
		return
	}
	profiles := make(map[string]database.UserProfile)
	for _, row := range rows {
		profiles[row.ProfileID] = row
	}
	primary, ok := profiles[input.Keep]
	secondary, exists := profiles[input.Remove]
	if !ok || !exists || primary.AgeGroup != secondary.AgeGroup || !strings.EqualFold(strings.TrimSpace(primary.Name), strings.TrimSpace(secondary.Name)) {
		writeErr(w, 409, "Bare profiler med samme navn og profiltype kan slås sammen.")
		return
	}
	canonical := input.Keep
	if input.Remove == "p_admin" {
		canonical = "p_admin"
	}
	if err := s.AuraSync.RetireProfile(r.Context(), input.Keep, input.Remove, canonical); err != nil {
		if errors.Is(err, aurasync.ErrProfileConflict) {
			writeErr(w, 409, "En av profilene er allerede slått sammen eller slettet.")
			return
		}
		writeErr(w, 500, "Kunne ikke slå sammen profilene.")
		return
	}
	if canonical != primary.ProfileID {
		primary.ProfileID = canonical
		primary.UpdatedAt = 0
		if err := s.db.SaveUserProfile(r.Context(), primary); err != nil {
			writeErr(w, 500, "Synkdata er slått sammen, men profildetaljene kunne ikke oppdateres.")
			return
		}
	}
	writeJSON(w, 200, map[string]string{"profile_id": canonical})
}

func (s *Server) restoreDeletedSyncProfile(w http.ResponseWriter, r *http.Request) {
	if s.AuraSync == nil {
		writeErr(w, 503, "AuraSync er slått av.")
		return
	}
	id := r.PathValue("id")
	if !syncProfileID.MatchString(id) || id == "p_admin" || id == "main" || id == "default" {
		writeErr(w, 400, "Ugyldig profil-ID.")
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
		writeErr(w, 500, "Kunne ikke lese profilkoblinger.")
		return
	}
	if target, deleted := aliases[id]; !deleted || target != "" {
		writeErr(w, 409, "AuraCore kan bare gjenopprette en slettet profil.")
		return
	}
	if err := s.db.SaveUserProfile(r.Context(), profile); err != nil {
		writeErr(w, 500, "Kunne ikke opprette profilen på nytt.")
		return
	}
	if err := s.AuraSync.RestoreDeletedProfile(r.Context(), id); err != nil {
		writeErr(w, 500, "Kunne ikke gjenåpne profilen for synkronisering.")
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
		writeErr(w, 500, "Kunne ikke lese profilkoblinger.")
		return false
	}
	if canonical, retired := aliases[id]; retired {
		writeJSON(w, 409, map[string]string{"error": "retired_profile", "canonical_profile_id": canonical})
		return false
	}
	return true
}
