package database

import (
	"context"
	"encoding/json"
	"fmt"
	"time"

	"github.com/google/uuid"
)

// SyncEvent represents one delta sync event in the append-only log.
type SyncEvent struct {
	EventID      string `json:"event_id"`
	DeviceID     string `json:"device_id"`
	Entity       string `json:"entity"` // progress | list | list_item | availability
	Action       string `json:"action"` // UPSERT | DELETE
	Payload      string `json:"payload"`
	HLCTimestamp int64  `json:"hlc_timestamp"`
}

// MediaProgress represents playback and completion status for a title.
type MediaProgress struct {
	MediaID    string `json:"media_id"`
	Status     string `json:"status"` // WATCHING, COMPLETED, PLAN_TO_WATCH, DROPPED, LIKED
	PositionMS int64  `json:"position_ms"`
	DurationMS int64  `json:"duration_ms"`
	UpdatedAt  int64  `json:"updated_at"`
}

// CustomList represents a user collection.
type CustomList struct {
	ListID    string           `json:"list_id"`
	Name      string           `json:"name"`
	Icon      string           `json:"icon,omitempty"`
	Color     string           `json:"color,omitempty"`
	SortOrder int              `json:"sort_order"`
	UpdatedAt int64            `json:"updated_at"`
	Items     []CustomListItem `json:"items,omitempty"`
}

// CustomListItem represents an item in a CustomList.
type CustomListItem struct {
	ItemID   string `json:"item_id"`
	ListID   string `json:"list_id"`
	MediaID  string `json:"media_id"`
	Title    string `json:"title"`
	Subtitle string `json:"subtitle,omitempty"`
	AddedAt  int64  `json:"added_at"`
}

// SaveProgress records media progress and appends a sync_event using Last-Write-Wins.
func (d *DB) SaveProgress(ctx context.Context, deviceID string, p MediaProgress) error {
	now := time.Now().UnixMilli()
	if p.UpdatedAt <= 0 {
		p.UpdatedAt = now
	}

	d.mu.Lock()
	defer d.mu.Unlock()

	tx, err := d.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()

	// Upsert media_progress
	query := `
	INSERT INTO media_progress (media_id, status, position_ms, duration_ms, updated_at)
	VALUES (?, ?, ?, ?, ?)
	ON CONFLICT(media_id) DO UPDATE SET
		status = excluded.status,
		position_ms = excluded.position_ms,
		duration_ms = excluded.duration_ms,
		updated_at = excluded.updated_at
	WHERE excluded.updated_at >= media_progress.updated_at;
	`
	if _, err := tx.ExecContext(ctx, query, p.MediaID, p.Status, p.PositionMS, p.DurationMS, p.UpdatedAt); err != nil {
		return fmt.Errorf("upsert progress: %w", err)
	}

	payloadBytes, _ := json.Marshal(p)
	eventID := uuid.New().String()
	eventQuery := `INSERT INTO sync_events (event_id, device_id, entity, action, payload, hlc_timestamp) VALUES (?, ?, ?, ?, ?, ?)`
	if _, err := tx.ExecContext(ctx, eventQuery, eventID, deviceID, "progress", "UPSERT", string(payloadBytes), p.UpdatedAt); err != nil {
		return fmt.Errorf("insert event: %w", err)
	}

	return tx.Commit()
}

// GetProgress returns progress for a media_id.
func (d *DB) GetProgress(ctx context.Context, mediaID string) (*MediaProgress, error) {
	d.mu.RLock()
	defer d.mu.RUnlock()

	var p MediaProgress
	query := `SELECT media_id, status, position_ms, duration_ms, updated_at FROM media_progress WHERE media_id = ?`
	err := d.db.QueryRowContext(ctx, query, mediaID).Scan(&p.MediaID, &p.Status, &p.PositionMS, &p.DurationMS, &p.UpdatedAt)
	if err != nil {
		return nil, err
	}
	return &p, nil
}

// GetEventsSince returns all sync events occurring after sinceTimestamp.
func (d *DB) GetEventsSince(ctx context.Context, sinceTimestamp int64) ([]SyncEvent, error) {
	d.mu.RLock()
	defer d.mu.RUnlock()

	query := `SELECT event_id, device_id, entity, action, payload, hlc_timestamp FROM sync_events WHERE hlc_timestamp > ? ORDER BY hlc_timestamp ASC`
	rows, err := d.db.QueryContext(ctx, query, sinceTimestamp)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	var events []SyncEvent
	for rows.Next() {
		var e SyncEvent
		if err := rows.Scan(&e.EventID, &e.DeviceID, &e.Entity, &e.Action, &e.Payload, &e.HLCTimestamp); err != nil {
			return nil, err
		}
		events = append(events, e)
	}
	return events, nil
}

type UserProfile struct {
	ProfileID string `json:"profile_id"`
	Name      string `json:"name"`
	Avatar    string `json:"avatar,omitempty"`
	IsKids    bool   `json:"is_kids"`
	AgeGroup  string `json:"age_group"`
	UpdatedAt int64  `json:"updated_at"`
}

type ProfileTMDBRules struct {
	ProfileID        string   `json:"profile_id"`
	MaxAgeRating     string   `json:"max_age_rating"` // G, PG, PG-13, R, 18+
	AllowedGenres    []string `json:"allowed_genres"`
	DisallowedGenres []string `json:"disallowed_genres"`
	UpdatedAt        int64    `json:"updated_at"`
}

func (d *DB) GetUserProfiles(ctx context.Context) ([]UserProfile, error) {
	d.mu.RLock()
	defer d.mu.RUnlock()

	query := `SELECT profile_id, name, COALESCE(avatar,''), is_kids, age_group, updated_at FROM user_profiles ORDER BY profile_id ASC`
	rows, err := d.db.QueryContext(ctx, query)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	var profiles []UserProfile
	for rows.Next() {
		var p UserProfile
		var kidsInt int
		if err := rows.Scan(&p.ProfileID, &p.Name, &p.Avatar, &kidsInt, &p.AgeGroup, &p.UpdatedAt); err != nil {
			return nil, err
		}
		p.IsKids = kidsInt == 1
		if p.AgeGroup == "" {
			p.AgeGroup = "adult"
			if p.IsKids {
				p.AgeGroup = "child"
			}
		}
		profiles = append(profiles, p)
	}
	return profiles, nil
}

func (d *DB) DeleteUserProfile(ctx context.Context, id string) error {
	d.mu.Lock()
	defer d.mu.Unlock()
	_, err := d.db.ExecContext(ctx, "DELETE FROM user_profiles WHERE profile_id=?", id)
	return err
}

func (d *DB) SaveUserProfile(ctx context.Context, p UserProfile) error {
	d.mu.Lock()
	defer d.mu.Unlock()

	now := time.Now().UnixMilli()
	if p.UpdatedAt <= 0 {
		p.UpdatedAt = now
	}

	switch p.AgeGroup {
	case "adult", "teen", "child":
		p.IsKids = p.AgeGroup != "adult"
	default:
		p.AgeGroup = ""
	}
	kidsInt := 0
	if p.IsKids {
		kidsInt = 1
	}

	query := `
	INSERT INTO user_profiles (profile_id, name, avatar, is_kids, age_group, updated_at)
	VALUES (?, ?, ?, ?, ?, ?)
	ON CONFLICT(profile_id) DO UPDATE SET
		name = excluded.name,
		avatar = CASE WHEN excluded.avatar = '' THEN user_profiles.avatar ELSE excluded.avatar END,
		age_group = CASE
			WHEN excluded.age_group <> '' THEN excluded.age_group
			WHEN excluded.is_kids = user_profiles.is_kids THEN user_profiles.age_group
			ELSE ''
		END,
		is_kids = excluded.is_kids,
		updated_at = excluded.updated_at;
	`
	_, err := d.db.ExecContext(ctx, query, p.ProfileID, p.Name, p.Avatar, kidsInt, p.AgeGroup, p.UpdatedAt)
	return err
}

func (d *DB) GetProfileTMDBRules(ctx context.Context, profileID string) (*ProfileTMDBRules, error) {
	d.mu.RLock()
	defer d.mu.RUnlock()

	query := `SELECT profile_id, max_age_rating, allowed_genres, disallowed_genres, updated_at FROM profile_tmdb_rules WHERE profile_id = ?`
	var r ProfileTMDBRules
	var allowedJSON, disallowedJSON string

	err := d.db.QueryRowContext(ctx, query, profileID).Scan(&r.ProfileID, &r.MaxAgeRating, &allowedJSON, &disallowedJSON, &r.UpdatedAt)
	if err != nil {
		return &ProfileTMDBRules{
			ProfileID:        profileID,
			MaxAgeRating:     "PG-13",
			AllowedGenres:    []string{},
			DisallowedGenres: []string{},
			UpdatedAt:        time.Now().UnixMilli(),
		}, nil
	}

	_ = json.Unmarshal([]byte(allowedJSON), &r.AllowedGenres)
	_ = json.Unmarshal([]byte(disallowedJSON), &r.DisallowedGenres)
	return &r, nil
}

func (d *DB) SaveProfileTMDBRules(ctx context.Context, r ProfileTMDBRules) error {
	d.mu.Lock()
	defer d.mu.Unlock()

	now := time.Now().UnixMilli()
	if r.UpdatedAt <= 0 {
		r.UpdatedAt = now
	}

	allowedJSON, _ := json.Marshal(r.AllowedGenres)
	disallowedJSON, _ := json.Marshal(r.DisallowedGenres)

	query := `
	INSERT INTO profile_tmdb_rules (profile_id, max_age_rating, allowed_genres, disallowed_genres, updated_at)
	VALUES (?, ?, ?, ?, ?)
	ON CONFLICT(profile_id) DO UPDATE SET
		max_age_rating = excluded.max_age_rating,
		allowed_genres = excluded.allowed_genres,
		disallowed_genres = excluded.disallowed_genres,
		updated_at = excluded.updated_at;
	`
	_, err := d.db.ExecContext(ctx, query, r.ProfileID, maxAgeRatingSanitized(r.MaxAgeRating), string(allowedJSON), string(disallowedJSON), r.UpdatedAt)
	return err
}

func maxAgeRatingSanitized(r string) string {
	if r == "" {
		return "PG-13"
	}
	return r
}
