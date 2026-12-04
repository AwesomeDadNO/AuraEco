package aurasync

import (
	"context"
	"database/sql"
	"encoding/json"
	"net/http"
	"time"
)

// ProfileBundle represents an atomic AuraSync v3 user profile + profile-bound credential (Deezer ARL)
// + preferences + likes/follows/playlists bundle, versioned by UpdatedAt (epoch ms, LWW).
type ProfileBundle struct {
	ProfileID              string           `json:"profileId"`
	Name                   string           `json:"name"`
	AvatarIndex            int              `json:"avatarIndex"`
	CustomPhotoBase64      string           `json:"customPhotoBase64,omitempty"`
	PreferredQuality       string           `json:"preferredQuality"`
	ScreensaverIdleMinutes int              `json:"screensaverIdleMinutes"`
	DeezerArl              string           `json:"deezerArl,omitempty"`
	LikedTracks            []map[string]any `json:"likedTracks,omitempty"`
	FollowedArtists        []map[string]any `json:"followedArtists,omitempty"`
	Playlists              []map[string]any `json:"playlists,omitempty"`
	EqualizerJSON          string           `json:"equalizerJson,omitempty"`
	UpdatedAt              int64            `json:"updatedAt"`
}

func (s *Store) ensureBundleTable(ctx context.Context) error {
	_, err := s.db.ExecContext(ctx, `
		CREATE TABLE IF NOT EXISTS sync_profile_bundles (
			profile_id TEXT PRIMARY KEY,
			bundle_json TEXT NOT NULL,
			updated_at_ms INTEGER NOT NULL
		)
	`)
	return err
}

func (s *Store) GetProfileBundle(ctx context.Context, profileID string) (*ProfileBundle, error) {
	if err := s.ensureBundleTable(ctx); err != nil {
		return nil, err
	}
	var raw string
	var updatedAt int64
	err := s.db.QueryRowContext(
		ctx,
		`SELECT bundle_json, updated_at_ms FROM sync_profile_bundles WHERE profile_id = ?`,
		canonicalProfile(profileID),
	).Scan(&raw, &updatedAt)
	if err == sql.ErrNoRows {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	var b ProfileBundle
	if err := json.Unmarshal([]byte(raw), &b); err != nil {
		return nil, err
	}
	if b.ProfileID == "" {
		b.ProfileID = canonicalProfile(profileID)
	}
	if b.UpdatedAt == 0 {
		b.UpdatedAt = updatedAt
	}
	return &b, nil
}

// UpsertProfileBundle stores the bundle atomically if incoming.UpdatedAt >= stored.UpdatedAt.
// Returns (storedBundle, applied, error).
func (s *Store) UpsertProfileBundle(ctx context.Context, incoming ProfileBundle) (*ProfileBundle, bool, error) {
	s.writes.Lock()
	defer s.writes.Unlock()

	if err := s.ensureBundleTable(ctx); err != nil {
		return nil, false, err
	}
	pid := canonicalProfile(incoming.ProfileID)
	incoming.ProfileID = pid
	if incoming.UpdatedAt <= 0 {
		incoming.UpdatedAt = time.Now().UnixMilli()
	}

	var existingRaw string
	var existingUpdated int64
	err := s.db.QueryRowContext(
		ctx,
		`SELECT bundle_json, updated_at_ms FROM sync_profile_bundles WHERE profile_id = ?`,
		pid,
	).Scan(&existingRaw, &existingUpdated)
	if err == nil && existingUpdated > incoming.UpdatedAt {
		var existing ProfileBundle
		if uErr := json.Unmarshal([]byte(existingRaw), &existing); uErr == nil {
			return &existing, false, nil
		}
	}

	raw, err := json.Marshal(incoming)
	if err != nil {
		return nil, false, err
	}
	_, err = s.db.ExecContext(
		ctx,
		`INSERT INTO sync_profile_bundles (profile_id, bundle_json, updated_at_ms)
		 VALUES (?, ?, ?)
		 ON CONFLICT(profile_id) DO UPDATE SET bundle_json = excluded.bundle_json, updated_at_ms = excluded.updated_at_ms`,
		pid, string(raw), incoming.UpdatedAt,
	)
	if err != nil {
		return nil, false, err
	}
	return &incoming, true, nil
}

func (s *Service) getHello(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	bundle, _ := s.store.GetProfileBundle(r.Context(), profile)
	var updatedAt int64
	if bundle != nil {
		updatedAt = bundle.UpdatedAt
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"protocolVersion": 3,
		"role":            "core",
		"activeProfileId": profile,
		"capabilities": []string{
			"sync.profiles",
			"sync.bundle",
			"auth.deezer",
			"backup.snapshot",
			"media.external",
		},
		"bundleUpdatedAt": updatedAt,
	})
}

func (s *Service) getBundle(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	bundle, err := s.store.GetProfileBundle(r.Context(), profile)
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]any{"error": err.Error()})
		return
	}
	if bundle == nil {
		writeJSON(w, http.StatusOK, map[string]any{
			"profileId": profile,
			"bundle":    nil,
			"updatedAt": 0,
		})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"profileId": profile,
		"bundle":    bundle,
		"updatedAt": bundle.UpdatedAt,
	})
}

func (s *Service) putBundle(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	var wrapper struct {
		Bundle *ProfileBundle `json:"bundle"`
		ProfileBundle
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 2<<20)).Decode(&wrapper); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "invalid ProfileBundle JSON"})
		return
	}
	var in ProfileBundle
	if wrapper.Bundle != nil {
		in = *wrapper.Bundle
	} else {
		in = wrapper.ProfileBundle
	}
	in.ProfileID = profile
	stored, applied, err := s.store.UpsertProfileBundle(r.Context(), in)
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]any{"error": err.Error()})
		return
	}
	if applied {
		// Broadcast realtime SSE update so all other paired devices pull the fresh ProfileBundle immediately!
		now := stored.UpdatedAt
		s.broadcast(profile, Event{
			EventID:   "bundle_" + profile + "_" + time.Now().Format("20060102150405"),
			DeviceID:  deviceFrom(r),
			Entity:    "bundle",
			EntityID:  profile,
			Action:    "set",
			UpdatedAt: now,
			Payload:   map[string]any{"profileId": profile, "updatedAt": now},
		})
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":        true,
		"applied":   applied,
		"profileId": profile,
		"bundle":    stored,
		"updatedAt": stored.UpdatedAt,
	})
}

func (s *Service) getBackup(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	bundle, _ := s.store.GetProfileBundle(r.Context(), profile)
	state, _ := s.store.GetProfileState(r.Context(), profile)
	writeJSON(w, http.StatusOK, map[string]any{
		"format":     "aurasync-backup-v3",
		"exportedAt": time.Now().UnixMilli(),
		"profileId":  profile,
		"bundle":     bundle,
		"state":      state,
	})
}
