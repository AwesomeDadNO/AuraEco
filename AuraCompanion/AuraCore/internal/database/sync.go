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

type DebridDBAccount struct {
	ProviderID   string `json:"provider_id"`
	Enabled      bool   `json:"enabled"`
	APIKey       string `json:"api_key,omitempty"`
	RefreshToken string `json:"refresh_token,omitempty"`
	ExpiresAt    int64  `json:"expires_at,omitempty"`
	AccountName  string `json:"account_name,omitempty"`
	IsPremium    bool   `json:"is_premium"`
	UpdatedAt    int64  `json:"updated_at"`
}

type AIOConfigDB struct {
	Enabled            bool     `json:"enabled"`
	SyncOnPairing      bool     `json:"sync_on_pairing"`
	MaxResolution      string   `json:"max_resolution"`
	PreferredAudio     string   `json:"preferred_audio"`
	PreferredSubtitles string   `json:"preferred_subtitles"`
	EnabledScrapers    []string `json:"enabled_scrapers"`
	SorterKeys         []string `json:"sorter_keys"`
	FilterDupes        bool     `json:"filter_dupes"`
	UpstreamURL        string   `json:"upstream_url,omitempty"`
	UpstreamUserData   string   `json:"upstream_user_data,omitempty"`
	UpdatedAt          int64    `json:"updated_at"`
}

func (d *DB) SaveDebridAccount(ctx context.Context, acc DebridDBAccount) error {
	d.mu.Lock()
	defer d.mu.Unlock()

	now := time.Now().UnixMilli()
	if acc.UpdatedAt <= 0 {
		acc.UpdatedAt = now
	}

	query := `
	INSERT INTO debrid_accounts (provider_id, enabled, api_key, refresh_token, expires_at, account_name, is_premium, updated_at)
	VALUES (?, ?, ?, ?, ?, ?, ?, ?)
	ON CONFLICT(provider_id) DO UPDATE SET
		enabled = excluded.enabled,
		api_key = excluded.api_key,
		refresh_token = excluded.refresh_token,
		expires_at = excluded.expires_at,
		account_name = excluded.account_name,
		is_premium = excluded.is_premium,
		updated_at = excluded.updated_at;
	`
	enabledInt := 0
	if acc.Enabled {
		enabledInt = 1
	}
	premiumInt := 0
	if acc.IsPremium {
		premiumInt = 1
	}

	_, err := d.db.ExecContext(ctx, query, acc.ProviderID, enabledInt, acc.APIKey, acc.RefreshToken, acc.ExpiresAt, acc.AccountName, premiumInt, acc.UpdatedAt)
	return err
}

func (d *DB) GetDebridAccounts(ctx context.Context) ([]DebridDBAccount, error) {
	d.mu.RLock()
	defer d.mu.RUnlock()

	query := `SELECT provider_id, enabled, COALESCE(api_key,''), COALESCE(refresh_token,''), COALESCE(expires_at,0), COALESCE(account_name,''), is_premium, updated_at FROM debrid_accounts`
	rows, err := d.db.QueryContext(ctx, query)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	var list []DebridDBAccount
	for rows.Next() {
		var a DebridDBAccount
		var enabledInt, premiumInt int
		if err := rows.Scan(&a.ProviderID, &enabledInt, &a.APIKey, &a.RefreshToken, &a.ExpiresAt, &a.AccountName, &premiumInt, &a.UpdatedAt); err != nil {
			return nil, err
		}
		a.Enabled = enabledInt == 1
		a.IsPremium = premiumInt == 1
		list = append(list, a)
	}
	return list, nil
}

func (d *DB) GetAIOConfig(ctx context.Context) (*AIOConfigDB, error) {
	d.mu.RLock()
	defer d.mu.RUnlock()

	query := `SELECT enabled, sync_on_pairing, max_resolution, preferred_audio, preferred_subtitles, enabled_scrapers, sorter_keys, filter_dupes, upstream_url, upstream_user_data, updated_at FROM aiostreams_config WHERE id = 1`
	var cfg AIOConfigDB
	var enabledInt, syncInt, dupeInt int
	var scrapersJSON, sorterJSON string

	err := d.db.QueryRowContext(ctx, query).Scan(&enabledInt, &syncInt, &cfg.MaxResolution, &cfg.PreferredAudio, &cfg.PreferredSubtitles, &scrapersJSON, &sorterJSON, &dupeInt, &cfg.UpstreamURL, &cfg.UpstreamUserData, &cfg.UpdatedAt)
	if err != nil {
		return &AIOConfigDB{
			Enabled:            true,
			SyncOnPairing:      true,
			MaxResolution:      "any",
			PreferredAudio:     "any",
			PreferredSubtitles: "any",
			EnabledScrapers:    []string{"torrentio", "comet", "mediafusion", "knaben"},
			SorterKeys:         []string{"quality", "debrid", "seeders"},
			FilterDupes:        true,
			UpdatedAt:          time.Now().UnixMilli(),
		}, nil
	}

	cfg.Enabled = enabledInt == 1
	cfg.SyncOnPairing = syncInt == 1
	cfg.FilterDupes = dupeInt == 1
	_ = json.Unmarshal([]byte(scrapersJSON), &cfg.EnabledScrapers)
	_ = json.Unmarshal([]byte(sorterJSON), &cfg.SorterKeys)

	return &cfg, nil
}

func (d *DB) SaveAIOConfig(ctx context.Context, cfg AIOConfigDB) error {
	d.mu.Lock()
	defer d.mu.Unlock()

	now := time.Now().UnixMilli()
	if cfg.UpdatedAt <= 0 {
		cfg.UpdatedAt = now
	}

	scrapersJSON, _ := json.Marshal(cfg.EnabledScrapers)
	sorterJSON, _ := json.Marshal(cfg.SorterKeys)

	enabledInt, syncInt, dupeInt := 0, 0, 0
	if cfg.Enabled {
		enabledInt = 1
	}
	if cfg.SyncOnPairing {
		syncInt = 1
	}
	if cfg.FilterDupes {
		dupeInt = 1
	}

	query := `
	INSERT INTO aiostreams_config (id, enabled, sync_on_pairing, max_resolution, preferred_audio, preferred_subtitles, enabled_scrapers, sorter_keys, filter_dupes, upstream_url, upstream_user_data, updated_at)
	VALUES (1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
	ON CONFLICT(id) DO UPDATE SET
		enabled = excluded.enabled,
		sync_on_pairing = excluded.sync_on_pairing,
		max_resolution = excluded.max_resolution,
		preferred_audio = excluded.preferred_audio,
		preferred_subtitles = excluded.preferred_subtitles,
		enabled_scrapers = excluded.enabled_scrapers,
		sorter_keys = excluded.sorter_keys,
		filter_dupes = excluded.filter_dupes,
		upstream_url = excluded.upstream_url,
		upstream_user_data = excluded.upstream_user_data,
		updated_at = excluded.updated_at;
	`
	_, err := d.db.ExecContext(ctx, query, enabledInt, syncInt, cfg.MaxResolution, cfg.PreferredAudio, cfg.PreferredSubtitles, string(scrapersJSON), string(sorterJSON), dupeInt, cfg.UpstreamURL, cfg.UpstreamUserData, cfg.UpdatedAt)
	return err
}

type UserProfile struct {
	ProfileID string `json:"profile_id"`
	Name      string `json:"name"`
	Avatar    string `json:"avatar,omitempty"`
	IsKids    bool   `json:"is_kids"`
	AgeGroup  string `json:"age_group"`
	UpdatedAt int64  `json:"updated_at"`
}

type ProfileAIOStreamPrefs struct {
	ProfileID          string `json:"profile_id"`
	UseCustom          bool   `json:"use_custom"`
	MaxResolution      string `json:"max_resolution"`
	PreferredAudio     string `json:"preferred_audio"`
	PreferredSubtitles string `json:"preferred_subtitles"`
	FilterDupes        bool   `json:"filter_dupes"`
	MaxResults         int    `json:"max_results"`
	UpdatedAt          int64  `json:"updated_at"`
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

func (d *DB) GetProfileAIOPrefs(ctx context.Context, profileID string) (*ProfileAIOStreamPrefs, error) {
	d.mu.RLock()
	defer d.mu.RUnlock()

	query := `SELECT profile_id, use_custom, max_resolution, preferred_audio, preferred_subtitles, filter_dupes, max_results, updated_at FROM profile_aiostreams_prefs WHERE profile_id = ?`
	var p ProfileAIOStreamPrefs
	var customInt, dupeInt int

	err := d.db.QueryRowContext(ctx, query, profileID).Scan(&p.ProfileID, &customInt, &p.MaxResolution, &p.PreferredAudio, &p.PreferredSubtitles, &dupeInt, &p.MaxResults, &p.UpdatedAt)
	if err != nil {
		return &ProfileAIOStreamPrefs{
			ProfileID:          profileID,
			UseCustom:          false,
			MaxResolution:      "any",
			PreferredAudio:     "no",
			PreferredSubtitles: "no",
			FilterDupes:        true,
			MaxResults:         10,
			UpdatedAt:          time.Now().UnixMilli(),
		}, nil
	}

	p.UseCustom = customInt == 1
	p.FilterDupes = dupeInt == 1
	return &p, nil
}

func (d *DB) SaveProfileAIOPrefs(ctx context.Context, p ProfileAIOStreamPrefs) error {
	d.mu.Lock()
	defer d.mu.Unlock()

	now := time.Now().UnixMilli()
	if p.UpdatedAt <= 0 {
		p.UpdatedAt = now
	}

	customInt, dupeInt := 0, 0
	if p.UseCustom {
		customInt = 1
	}
	if p.FilterDupes {
		dupeInt = 1
	}

	query := `
	INSERT INTO profile_aiostreams_prefs (profile_id, use_custom, max_resolution, preferred_audio, preferred_subtitles, filter_dupes, max_results, updated_at)
	VALUES (?, ?, ?, ?, ?, ?, ?, ?)
	ON CONFLICT(profile_id) DO UPDATE SET
		use_custom = excluded.use_custom,
		max_resolution = excluded.max_resolution,
		preferred_audio = excluded.preferred_audio,
		preferred_subtitles = excluded.preferred_subtitles,
		filter_dupes = excluded.filter_dupes,
		max_results = excluded.max_results,
		updated_at = excluded.updated_at;
	`
	_, err := d.db.ExecContext(ctx, query, p.ProfileID, customInt, p.MaxResolution, p.PreferredAudio, p.PreferredSubtitles, dupeInt, p.MaxResults, p.UpdatedAt)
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
