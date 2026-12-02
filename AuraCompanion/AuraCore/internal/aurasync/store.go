package aurasync

import (
	"context"
	"database/sql"
	"encoding/json"
	"fmt"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"

	_ "github.com/glebarez/go-sqlite"
)

const SchemaVersion = 2

type Event struct {
	EventID   string         `json:"eventId"`
	DeviceID  string         `json:"deviceId"`
	Entity    string         `json:"entity"`
	EntityID  string         `json:"entityId"`
	Action    string         `json:"action"`
	UpdatedAt int64          `json:"updatedAtMs"`
	Counter   int64          `json:"counter"`
	Payload   map[string]any `json:"payload"`
}

type Cursor struct {
	UpdatedAt int64  `json:"updatedAtMs"`
	Counter   int64  `json:"counter"`
	DeviceID  string `json:"deviceId"`
	EventID   string `json:"eventId"`
}

type WatchlistItem struct {
	MediaID   string `json:"media_id"`
	MediaType string `json:"media_type"` // "movie", "tv", "anime", "music"
	Title     string `json:"title"`
	PosterURL string `json:"poster_url,omitempty"`
	Year      int    `json:"year,omitempty"`
	UpdatedAt int64  `json:"updated_at_ms"`
}

type ProgressItem struct {
	MediaID     string  `json:"media_id"`
	MediaType   string  `json:"media_type"` // "movie", "tv", "track"
	Title       string  `json:"title"`
	Subtitle    string  `json:"subtitle,omitempty"`
	PosterURL   string  `json:"poster_url,omitempty"`
	PositionMS  int64   `json:"position_ms"`
	DurationMS  int64   `json:"duration_ms"`
	ProgressPct float64 `json:"progress_pct"`
	Status      string  `json:"status"` // "WATCHING", "COMPLETED", "PAUSED", "DROPPED"
	Season      int     `json:"season,omitempty"`
	Episode     int     `json:"episode,omitempty"`
	UpdatedAt   int64   `json:"updated_at_ms"`
}

type LikeItem struct {
	EntityType string         `json:"entity_type"` // "track", "album", "artist", "media"
	EntityID   string         `json:"entity_id"`
	Title      string         `json:"title"`
	Subtitle   string         `json:"subtitle,omitempty"`
	ImageURL   string         `json:"image_url,omitempty"`
	Extra      map[string]any `json:"extra,omitempty"`
	UpdatedAt  int64          `json:"updated_at_ms"`
}

type PlaylistItem struct {
	ItemID     string `json:"item_id"`
	PlaylistID string `json:"playlist_id"`
	MediaID    string `json:"media_id"`
	Title      string `json:"title"`
	Subtitle   string `json:"subtitle,omitempty"`
	Album      string `json:"album,omitempty"`
	ImageURL   string `json:"image_url,omitempty"`
	DurationMS int64  `json:"duration_ms,omitempty"`
	SortOrder  int    `json:"sort_order"`
	AddedAt    int64  `json:"added_at_ms"`
}

type Playlist struct {
	PlaylistID  string         `json:"playlist_id"`
	Name        string         `json:"name"`
	Description string         `json:"description,omitempty"`
	Kind        string         `json:"kind"` // "music", "video", "mixed"
	Icon        string         `json:"icon,omitempty"`
	Color       string         `json:"color,omitempty"`
	CoverURL    string         `json:"cover_url,omitempty"`
	ItemCount   int            `json:"item_count"`
	SortOrder   int            `json:"sort_order"`
	UpdatedAt   int64          `json:"updated_at_ms"`
	Items       []PlaylistItem `json:"items,omitempty"`
}

type ProfileState struct {
	ProfileID        string          `json:"profile_id"`
	Watchlist        []WatchlistItem `json:"watchlist"`
	ContinueWatching []ProgressItem  `json:"continue_watching"`
	Likes            struct {
		Tracks  []LikeItem `json:"tracks"`
		Albums  []LikeItem `json:"albums"`
		Artists []LikeItem `json:"artists"`
		Media   []LikeItem `json:"media"`
	} `json:"likes"`
	Playlists    []Playlist        `json:"playlists"`
	Preferences  map[string]string `json:"preferences"`
	TotalEvents  int64             `json:"total_events"`
	LastSyncedAt int64             `json:"last_synced_at_ms"`
}

type Store struct {
	db     *sql.DB
	writes sync.Mutex
}

// fileDSN turns an absolute path into an SQLite file: URI. A Windows path ("C:\\x\\y.db") must become
// file:///C:/x/y.db: without the leading slash, Go writes file://C:/x/y.db, which makes "C:" the URI's
// authority and SQLite refuses to open it.
func fileDSN(absPath string) string {
	p := filepath.ToSlash(absPath)
	if !strings.HasPrefix(p, "/") {
		p = "/" + p
	}
	return (&url.URL{Scheme: "file", Path: p}).String()
}

func Open(path string) (*Store, error) {
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return nil, err
	}
	absPath, err := filepath.Abs(path)
	if err != nil {
		return nil, err
	}
	db, err := sql.Open("sqlite", fileDSN(absPath)+"?_pragma=journal_mode(WAL)&_pragma=synchronous(FULL)&_pragma=busy_timeout(5000)&_pragma=foreign_keys(1)")
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1)
	if err := db.Ping(); err != nil {
		db.Close()
		return nil, err
	}
	schema := `
	CREATE TABLE IF NOT EXISTS schema_meta (version INTEGER NOT NULL);
	INSERT INTO schema_meta(version) SELECT 1 WHERE NOT EXISTS (SELECT 1 FROM schema_meta);

	CREATE TABLE IF NOT EXISTS sync_profile_aliases (profile_id TEXT PRIMARY KEY, canonical_id TEXT NOT NULL);

	CREATE TABLE IF NOT EXISTS sync_events (
		profile_id TEXT NOT NULL,
		event_id TEXT NOT NULL,
		device_id TEXT NOT NULL,
		entity TEXT NOT NULL,
		entity_id TEXT NOT NULL,
		action TEXT NOT NULL,
		updated_at_ms INTEGER NOT NULL,
		counter INTEGER NOT NULL DEFAULT 0,
		payload_json TEXT NOT NULL,
		PRIMARY KEY (profile_id, event_id)
	);
	CREATE INDEX IF NOT EXISTS sync_events_order
		ON sync_events(profile_id, updated_at_ms, counter, device_id, event_id);

	-- Materialized state: Watchlist
	CREATE TABLE IF NOT EXISTS sync_watchlist (
		profile_id TEXT NOT NULL,
		media_id TEXT NOT NULL,
		media_type TEXT NOT NULL,
		title TEXT NOT NULL,
		poster_url TEXT NOT NULL DEFAULT '',
		year INTEGER NOT NULL DEFAULT 0,
		updated_at_ms INTEGER NOT NULL,
		PRIMARY KEY (profile_id, media_id)
	);
	CREATE INDEX IF NOT EXISTS idx_watchlist_profile
		ON sync_watchlist(profile_id, updated_at_ms DESC);

	-- Materialized state: Continue Watching / Progress
	CREATE TABLE IF NOT EXISTS sync_progress (
		profile_id TEXT NOT NULL,
		media_id TEXT NOT NULL,
		media_type TEXT NOT NULL DEFAULT 'movie',
		title TEXT NOT NULL DEFAULT '',
		subtitle TEXT NOT NULL DEFAULT '',
		poster_url TEXT NOT NULL DEFAULT '',
		position_ms INTEGER NOT NULL DEFAULT 0,
		duration_ms INTEGER NOT NULL DEFAULT 0,
		status TEXT NOT NULL DEFAULT 'WATCHING',
		season INTEGER NOT NULL DEFAULT 0,
		episode INTEGER NOT NULL DEFAULT 0,
		updated_at_ms INTEGER NOT NULL,
		PRIMARY KEY (profile_id, media_id)
	);
	CREATE INDEX IF NOT EXISTS idx_progress_profile
		ON sync_progress(profile_id, updated_at_ms DESC);

	-- Materialized state: Likes & Follows
	CREATE TABLE IF NOT EXISTS sync_likes (
		profile_id TEXT NOT NULL,
		entity_type TEXT NOT NULL,
		entity_id TEXT NOT NULL,
		title TEXT NOT NULL DEFAULT '',
		subtitle TEXT NOT NULL DEFAULT '',
		image_url TEXT NOT NULL DEFAULT '',
		extra_json TEXT NOT NULL DEFAULT '{}',
		updated_at_ms INTEGER NOT NULL,
		PRIMARY KEY (profile_id, entity_type, entity_id)
	);
	CREATE INDEX IF NOT EXISTS idx_likes_profile
		ON sync_likes(profile_id, entity_type, updated_at_ms DESC);

	-- Materialized state: Playlists
	CREATE TABLE IF NOT EXISTS sync_playlists (
		profile_id TEXT NOT NULL,
		playlist_id TEXT NOT NULL,
		name TEXT NOT NULL,
		description TEXT NOT NULL DEFAULT '',
		kind TEXT NOT NULL DEFAULT 'music',
		icon TEXT NOT NULL DEFAULT '',
		color TEXT NOT NULL DEFAULT '',
		cover_url TEXT NOT NULL DEFAULT '',
		sort_order INTEGER NOT NULL DEFAULT 0,
		updated_at_ms INTEGER NOT NULL,
		PRIMARY KEY (profile_id, playlist_id)
	);
	CREATE INDEX IF NOT EXISTS idx_playlists_profile
		ON sync_playlists(profile_id, sort_order ASC, updated_at_ms DESC);

	-- Materialized state: Playlist Items
	CREATE TABLE IF NOT EXISTS sync_playlist_items (
		profile_id TEXT NOT NULL,
		playlist_id TEXT NOT NULL,
		item_id TEXT NOT NULL,
		media_id TEXT NOT NULL,
		title TEXT NOT NULL,
		subtitle TEXT NOT NULL DEFAULT '',
		album TEXT NOT NULL DEFAULT '',
		image_url TEXT NOT NULL DEFAULT '',
		duration_ms INTEGER NOT NULL DEFAULT 0,
		sort_order INTEGER NOT NULL DEFAULT 0,
		added_at_ms INTEGER NOT NULL,
		PRIMARY KEY (profile_id, playlist_id, item_id)
	);
	CREATE INDEX IF NOT EXISTS idx_playlist_items
		ON sync_playlist_items(profile_id, playlist_id, sort_order ASC, added_at_ms ASC);

	-- Materialized state: Profile Preferences
	CREATE TABLE IF NOT EXISTS sync_profile_prefs (
		profile_id TEXT NOT NULL,
		pref_key TEXT NOT NULL,
		pref_value TEXT NOT NULL,
		updated_at_ms INTEGER NOT NULL,
		PRIMARY KEY (profile_id, pref_key)
	);
	`
	if _, err := db.Exec(schema); err != nil {
		db.Close()
		return nil, fmt.Errorf("apply schema: %w", err)
	}
	if err := os.Chmod(absPath, 0o600); err != nil {
		db.Close()
		return nil, fmt.Errorf("protect database file: %w", err)
	}
	return &Store{db: db}, nil
}

func (s *Store) Close() error { return s.db.Close() }

func (s *Store) Insert(ctx context.Context, profileID string, event Event) (bool, error) {
	s.writes.Lock()
	defer s.writes.Unlock()
	var retired int
	if err := s.db.QueryRowContext(ctx, "SELECT EXISTS (SELECT 1 FROM sync_profile_aliases WHERE profile_id=?)", profileID).Scan(&retired); err != nil {
		return false, err
	}
	if retired != 0 {
		return false, ErrProfileConflict
	}
	payload, err := json.Marshal(event.Payload)
	if err != nil {
		return false, err
	}
	result, err := s.db.ExecContext(ctx, `INSERT INTO sync_events
		(profile_id,event_id,device_id,entity,entity_id,action,updated_at_ms,counter,payload_json)
		VALUES (?,?,?,?,?,?,?,?,?) ON CONFLICT(profile_id,event_id) DO NOTHING`,
		profileID, event.EventID, event.DeviceID, event.Entity, event.EntityID, event.Action,
		event.UpdatedAt, event.Counter, string(payload))
	if err != nil {
		return false, err
	}
	count, err := result.RowsAffected()
	if count == 1 {
		_ = s.applyMaterialized(ctx, profileID, event)
		return true, nil
	}
	return false, err
}

func (s *Store) applyMaterialized(ctx context.Context, profileID string, event Event) error {
	p := event.Payload
	switch event.Entity {
	case "watchlist":
		val, _ := p["value"].(bool)
		if event.Action == "delete" || (!val && p["value"] != nil) {
			_, err := s.db.ExecContext(ctx, `DELETE FROM sync_watchlist WHERE profile_id=? AND media_id=?`, profileID, event.EntityID)
			return err
		}
		title, _ := p["title"].(string)
		if title == "" {
			title = event.EntityID
		}
		poster, _ := p["poster_url"].(string)
		mtype, _ := p["media_type"].(string)
		if mtype == "" {
			if strings.Contains(event.EntityID, ":tv:") {
				mtype = "tv"
			} else {
				mtype = "movie"
			}
		}
		year, _ := numberInt(p["year"])
		_, err := s.db.ExecContext(ctx, `INSERT INTO sync_watchlist
			(profile_id, media_id, media_type, title, poster_url, year, updated_at_ms)
			VALUES (?, ?, ?, ?, ?, ?, ?)
			ON CONFLICT(profile_id, media_id) DO UPDATE SET
				title = excluded.title,
				poster_url = excluded.poster_url,
				year = excluded.year,
				updated_at_ms = excluded.updated_at_ms
			WHERE excluded.updated_at_ms >= sync_watchlist.updated_at_ms`,
			profileID, event.EntityID, mtype, title, poster, year, event.UpdatedAt)
		return err

	case "media-progress", "progress":
		if event.Action == "delete" {
			_, err := s.db.ExecContext(ctx, `DELETE FROM sync_progress WHERE profile_id=? AND media_id=?`, profileID, event.EntityID)
			return err
		}
		pos, _ := numberInt64(p["positionMs"])
		if pos == 0 {
			pos, _ = numberInt64(p["position_ms"])
		}
		dur, _ := numberInt64(p["durationMs"])
		if dur == 0 {
			dur, _ = numberInt64(p["duration_ms"])
		}
		status, _ := p["status"].(string)
		if status == "" {
			status = "WATCHING"
		}
		title, _ := p["title"].(string)
		subtitle, _ := p["subtitle"].(string)
		poster, _ := p["poster_url"].(string)
		mtype, _ := p["media_type"].(string)
		if mtype == "" {
			if strings.Contains(event.EntityID, ":track:") {
				mtype = "track"
			} else if strings.Contains(event.EntityID, ":tv:") {
				mtype = "tv"
			} else {
				mtype = "movie"
			}
		}
		season, _ := numberInt(p["season"])
		episode, _ := numberInt(p["episode"])
		_, err := s.db.ExecContext(ctx, `INSERT INTO sync_progress
			(profile_id, media_id, media_type, title, subtitle, poster_url, position_ms, duration_ms, status, season, episode, updated_at_ms)
			VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
			ON CONFLICT(profile_id, media_id) DO UPDATE SET
				title = CASE WHEN excluded.title != '' THEN excluded.title ELSE sync_progress.title END,
				subtitle = CASE WHEN excluded.subtitle != '' THEN excluded.subtitle ELSE sync_progress.subtitle END,
				poster_url = CASE WHEN excluded.poster_url != '' THEN excluded.poster_url ELSE sync_progress.poster_url END,
				position_ms = excluded.position_ms,
				duration_ms = excluded.duration_ms,
				status = excluded.status,
				season = CASE WHEN excluded.season > 0 THEN excluded.season ELSE sync_progress.season END,
				episode = CASE WHEN excluded.episode > 0 THEN excluded.episode ELSE sync_progress.episode END,
				updated_at_ms = excluded.updated_at_ms
			WHERE excluded.updated_at_ms >= sync_progress.updated_at_ms`,
			profileID, event.EntityID, mtype, title, subtitle, poster, pos, dur, status, season, episode, event.UpdatedAt)
		return err

	case "liked", "liked-media":
		val, _ := p["value"].(bool)
		if event.Action == "delete" || (!val && p["value"] != nil) {
			_, err := s.db.ExecContext(ctx, `DELETE FROM sync_likes WHERE profile_id=? AND entity_type='media' AND entity_id=?`, profileID, event.EntityID)
			return err
		}
		title, _ := p["title"].(string)
		poster, _ := p["poster_url"].(string)
		_, err := s.db.ExecContext(ctx, `INSERT INTO sync_likes
			(profile_id, entity_type, entity_id, title, subtitle, image_url, extra_json, updated_at_ms)
			VALUES (?, 'media', ?, ?, '', ?, '{}', ?)
			ON CONFLICT(profile_id, entity_type, entity_id) DO UPDATE SET
				title = excluded.title,
				image_url = excluded.image_url,
				updated_at_ms = excluded.updated_at_ms
			WHERE excluded.updated_at_ms >= sync_likes.updated_at_ms`,
			profileID, event.EntityID, title, poster, event.UpdatedAt)
		return err

	case "liked-track", "liked-song":
		if event.Action == "delete" {
			_, err := s.db.ExecContext(ctx, `DELETE FROM sync_likes WHERE profile_id=? AND entity_type='track' AND entity_id=?`, profileID, event.EntityID)
			return err
		}
		title, _ := p["title"].(string)
		artist, _ := p["artist"].(string)
		album, _ := p["album"].(string)
		cover, _ := p["cover"].(string)
		if cover == "" {
			cover, _ = p["image_url"].(string)
		}
		dur, _ := numberInt64(p["durationMs"])
		extra, _ := json.Marshal(map[string]any{"album": album, "duration_ms": dur})
		_, err := s.db.ExecContext(ctx, `INSERT INTO sync_likes
			(profile_id, entity_type, entity_id, title, subtitle, image_url, extra_json, updated_at_ms)
			VALUES (?, 'track', ?, ?, ?, ?, ?, ?)
			ON CONFLICT(profile_id, entity_type, entity_id) DO UPDATE SET
				title = excluded.title,
				subtitle = excluded.subtitle,
				image_url = excluded.image_url,
				extra_json = excluded.extra_json,
				updated_at_ms = excluded.updated_at_ms
			WHERE excluded.updated_at_ms >= sync_likes.updated_at_ms`,
			profileID, event.EntityID, title, artist, cover, string(extra), event.UpdatedAt)
		return err

	case "liked-album":
		if event.Action == "delete" {
			_, err := s.db.ExecContext(ctx, `DELETE FROM sync_likes WHERE profile_id=? AND entity_type='album' AND entity_id=?`, profileID, event.EntityID)
			return err
		}
		title, _ := p["title"].(string)
		artist, _ := p["artist"].(string)
		cover, _ := p["cover"].(string)
		if cover == "" {
			cover, _ = p["image_url"].(string)
		}
		year, _ := numberInt(p["year"])
		extra, _ := json.Marshal(map[string]any{"year": year})
		_, err := s.db.ExecContext(ctx, `INSERT INTO sync_likes
			(profile_id, entity_type, entity_id, title, subtitle, image_url, extra_json, updated_at_ms)
			VALUES (?, 'album', ?, ?, ?, ?, ?, ?)
			ON CONFLICT(profile_id, entity_type, entity_id) DO UPDATE SET
				title = excluded.title,
				subtitle = excluded.subtitle,
				image_url = excluded.image_url,
				extra_json = excluded.extra_json,
				updated_at_ms = excluded.updated_at_ms
			WHERE excluded.updated_at_ms >= sync_likes.updated_at_ms`,
			profileID, event.EntityID, title, artist, cover, string(extra), event.UpdatedAt)
		return err

	case "liked-artist", "followed-artist":
		if event.Action == "delete" {
			_, err := s.db.ExecContext(ctx, `DELETE FROM sync_likes WHERE profile_id=? AND entity_type='artist' AND entity_id=?`, profileID, event.EntityID)
			return err
		}
		name, _ := p["name"].(string)
		if name == "" {
			name, _ = p["title"].(string)
		}
		cover, _ := p["cover"].(string)
		if cover == "" {
			cover, _ = p["image_url"].(string)
		}
		_, err := s.db.ExecContext(ctx, `INSERT INTO sync_likes
			(profile_id, entity_type, entity_id, title, subtitle, image_url, extra_json, updated_at_ms)
			VALUES (?, 'artist', ?, ?, '', ?, '{}', ?)
			ON CONFLICT(profile_id, entity_type, entity_id) DO UPDATE SET
				title = excluded.title,
				image_url = excluded.image_url,
				updated_at_ms = excluded.updated_at_ms
			WHERE excluded.updated_at_ms >= sync_likes.updated_at_ms`,
			profileID, event.EntityID, name, cover, event.UpdatedAt)
		return err

	case "custom-list", "playlist":
		if event.Action == "delete" {
			_, _ = s.db.ExecContext(ctx, `DELETE FROM sync_playlists WHERE profile_id=? AND playlist_id=?`, profileID, event.EntityID)
			_, _ = s.db.ExecContext(ctx, `DELETE FROM sync_playlist_items WHERE profile_id=? AND playlist_id=?`, profileID, event.EntityID)
			return nil
		}
		title, _ := p["title"].(string)
		if title == "" {
			title, _ = p["name"].(string)
		}
		desc, _ := p["description"].(string)
		kind, _ := p["kind"].(string)
		if kind == "" {
			kind = "music"
		}
		icon, _ := p["icon"].(string)
		color, _ := p["color"].(string)
		cover, _ := p["cover_url"].(string)
		order, _ := numberInt(p["order"])
		_, err := s.db.ExecContext(ctx, `INSERT INTO sync_playlists
			(profile_id, playlist_id, name, description, kind, icon, color, cover_url, sort_order, updated_at_ms)
			VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
			ON CONFLICT(profile_id, playlist_id) DO UPDATE SET
				name = excluded.name,
				description = excluded.description,
				kind = excluded.kind,
				icon = excluded.icon,
				color = excluded.color,
				cover_url = excluded.cover_url,
				sort_order = excluded.sort_order,
				updated_at_ms = excluded.updated_at_ms
			WHERE excluded.updated_at_ms >= sync_playlists.updated_at_ms`,
			profileID, event.EntityID, title, desc, kind, icon, color, cover, order, event.UpdatedAt)
		return err

	case "custom-list-item", "playlist-item":
		parts := strings.Split(event.EntityID, ":item:")
		playlistID := parts[0]
		itemID := event.EntityID
		if len(parts) > 1 {
			itemID = parts[1]
		}
		if event.Action == "delete" {
			_, err := s.db.ExecContext(ctx, `DELETE FROM sync_playlist_items WHERE profile_id=? AND playlist_id=? AND item_id=?`, profileID, playlistID, itemID)
			return err
		}
		mediaID, _ := p["mediaId"].(string)
		if mediaID == "" {
			mediaID, _ = p["media_id"].(string)
		}
		title, _ := p["title"].(string)
		subtitle, _ := p["subtitle"].(string)
		album, _ := p["album"].(string)
		img, _ := p["image_url"].(string)
		dur, _ := numberInt64(p["duration_ms"])
		order, _ := numberInt(p["order"])
		_, err := s.db.ExecContext(ctx, `INSERT INTO sync_playlist_items
			(profile_id, playlist_id, item_id, media_id, title, subtitle, album, image_url, duration_ms, sort_order, added_at_ms)
			VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
			ON CONFLICT(profile_id, playlist_id, item_id) DO UPDATE SET
				title = excluded.title,
				subtitle = excluded.subtitle,
				album = excluded.album,
				image_url = excluded.image_url,
				duration_ms = excluded.duration_ms,
				sort_order = excluded.sort_order
			WHERE excluded.added_at_ms >= sync_playlist_items.added_at_ms`,
			profileID, playlistID, itemID, mediaID, title, subtitle, album, img, dur, order, event.UpdatedAt)
		return err

	case "profile-pref", "preference":
		key, _ := p["key"].(string)
		val, _ := p["value"].(string)
		if key == "" {
			key = event.EntityID
		}
		if event.Action == "delete" {
			_, err := s.db.ExecContext(ctx, `DELETE FROM sync_profile_prefs WHERE profile_id=? AND pref_key=?`, profileID, key)
			return err
		}
		_, err := s.db.ExecContext(ctx, `INSERT INTO sync_profile_prefs
			(profile_id, pref_key, pref_value, updated_at_ms)
			VALUES (?, ?, ?, ?)
			ON CONFLICT(profile_id, pref_key) DO UPDATE SET
				pref_value = excluded.pref_value,
				updated_at_ms = excluded.updated_at_ms
			WHERE excluded.updated_at_ms >= sync_profile_prefs.updated_at_ms`,
			profileID, key, val, event.UpdatedAt)
		return err
	}
	return nil
}

// ---- Query Methods for Materialized State --------------------------------

func (s *Store) GetWatchlist(ctx context.Context, profileID string) ([]WatchlistItem, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT media_id, media_type, title, poster_url, year, updated_at_ms
		FROM sync_watchlist WHERE profile_id=? ORDER BY updated_at_ms DESC`, profileID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var list []WatchlistItem
	for rows.Next() {
		var item WatchlistItem
		if err := rows.Scan(&item.MediaID, &item.MediaType, &item.Title, &item.PosterURL, &item.Year, &item.UpdatedAt); err != nil {
			return nil, err
		}
		list = append(list, item)
	}
	return list, nil
}

func (s *Store) GetContinueWatching(ctx context.Context, profileID string, limit int) ([]ProgressItem, error) {
	if limit <= 0 || limit > 100 {
		limit = 50
	}
	rows, err := s.db.QueryContext(ctx, `SELECT media_id, media_type, title, subtitle, poster_url, position_ms, duration_ms, status, season, episode, updated_at_ms
		FROM sync_progress WHERE profile_id=? AND status != 'COMPLETED' AND position_ms > 0
		ORDER BY updated_at_ms DESC LIMIT ?`, profileID, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var list []ProgressItem
	for rows.Next() {
		var item ProgressItem
		if err := rows.Scan(&item.MediaID, &item.MediaType, &item.Title, &item.Subtitle, &item.PosterURL,
			&item.PositionMS, &item.DurationMS, &item.Status, &item.Season, &item.Episode, &item.UpdatedAt); err != nil {
			return nil, err
		}
		if item.DurationMS > 0 {
			item.ProgressPct = float64(item.PositionMS) / float64(item.DurationMS) * 100.0
		}
		list = append(list, item)
	}
	return list, nil
}

func (s *Store) GetLikes(ctx context.Context, profileID, entityType string) ([]LikeItem, error) {
	query := `SELECT entity_type, entity_id, title, subtitle, image_url, extra_json, updated_at_ms
		FROM sync_likes WHERE profile_id=?`
	args := []any{profileID}
	if entityType != "" {
		query += ` AND entity_type=?`
		args = append(args, entityType)
	}
	query += ` ORDER BY updated_at_ms DESC`

	rows, err := s.db.QueryContext(ctx, query, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var list []LikeItem
	for rows.Next() {
		var item LikeItem
		var extra string
		if err := rows.Scan(&item.EntityType, &item.EntityID, &item.Title, &item.Subtitle, &item.ImageURL, &extra, &item.UpdatedAt); err != nil {
			return nil, err
		}
		if extra != "" {
			_ = json.Unmarshal([]byte(extra), &item.Extra)
		}
		list = append(list, item)
	}
	return list, nil
}

func (s *Store) GetPlaylists(ctx context.Context, profileID string) ([]Playlist, error) {
	rows, err := s.db.QueryContext(ctx, `
		SELECT p.playlist_id, p.name, p.description, p.kind, p.icon, p.color, p.cover_url, p.sort_order, p.updated_at_ms,
		       COUNT(i.item_id) as item_count
		FROM sync_playlists p
		LEFT JOIN sync_playlist_items i ON p.profile_id = i.profile_id AND p.playlist_id = i.playlist_id
		WHERE p.profile_id=?
		GROUP BY p.playlist_id
		ORDER BY p.sort_order ASC, p.updated_at_ms DESC`, profileID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var list []Playlist
	for rows.Next() {
		var pl Playlist
		if err := rows.Scan(&pl.PlaylistID, &pl.Name, &pl.Description, &pl.Kind, &pl.Icon, &pl.Color, &pl.CoverURL, &pl.SortOrder, &pl.UpdatedAt, &pl.ItemCount); err != nil {
			return nil, err
		}
		list = append(list, pl)
	}
	return list, nil
}

func (s *Store) GetPlaylistItems(ctx context.Context, profileID, playlistID string) ([]PlaylistItem, error) {
	rows, err := s.db.QueryContext(ctx, `
		SELECT item_id, playlist_id, media_id, title, subtitle, album, image_url, duration_ms, sort_order, added_at_ms
		FROM sync_playlist_items WHERE profile_id=? AND playlist_id=?
		ORDER BY sort_order ASC, added_at_ms ASC`, profileID, playlistID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var list []PlaylistItem
	for rows.Next() {
		var item PlaylistItem
		if err := rows.Scan(&item.ItemID, &item.PlaylistID, &item.MediaID, &item.Title, &item.Subtitle, &item.Album, &item.ImageURL, &item.DurationMS, &item.SortOrder, &item.AddedAt); err != nil {
			return nil, err
		}
		list = append(list, item)
	}
	return list, nil
}

func (s *Store) GetProfilePrefs(ctx context.Context, profileID string) (map[string]string, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT pref_key, pref_value FROM sync_profile_prefs WHERE profile_id=?`, profileID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make(map[string]string)
	for rows.Next() {
		var k, v string
		if err := rows.Scan(&k, &v); err == nil {
			out[k] = v
		}
	}
	return out, nil
}

func (s *Store) GetProfileState(ctx context.Context, profileID string) (*ProfileState, error) {
	state := &ProfileState{ProfileID: profileID}

	wl, err := s.GetWatchlist(ctx, profileID)
	if err != nil {
		return nil, err
	}
	state.Watchlist = wl

	cw, err := s.GetContinueWatching(ctx, profileID, 50)
	if err != nil {
		return nil, err
	}
	state.ContinueWatching = cw

	likes, err := s.GetLikes(ctx, profileID, "")
	if err != nil {
		return nil, err
	}
	for _, l := range likes {
		switch l.EntityType {
		case "track":
			state.Likes.Tracks = append(state.Likes.Tracks, l)
		case "album":
			state.Likes.Albums = append(state.Likes.Albums, l)
		case "artist":
			state.Likes.Artists = append(state.Likes.Artists, l)
		default:
			state.Likes.Media = append(state.Likes.Media, l)
		}
	}

	pls, err := s.GetPlaylists(ctx, profileID)
	if err != nil {
		return nil, err
	}
	for i := range pls {
		items, _ := s.GetPlaylistItems(ctx, profileID, pls[i].PlaylistID)
		pls[i].Items = items
	}
	state.Playlists = pls

	prefs, err := s.GetProfilePrefs(ctx, profileID)
	if err == nil {
		state.Preferences = prefs
	}

	var count int64
	var maxUpdated sql.NullInt64
	_ = s.db.QueryRowContext(ctx, `SELECT COUNT(*), MAX(updated_at_ms) FROM sync_events WHERE profile_id=?`, profileID).Scan(&count, &maxUpdated)
	state.TotalEvents = count
	if maxUpdated.Valid {
		state.LastSyncedAt = maxUpdated.Int64
	}

	return state, nil
}

func (s *Store) Page(ctx context.Context, profileID string, since int64, cursor *Cursor, limit int) ([]Event, bool, *Cursor, error) {
	if limit < 1 || limit > 200 {
		limit = 200
	}
	query := `SELECT event_id,device_id,entity,entity_id,action,updated_at_ms,counter,payload_json
		FROM sync_events WHERE profile_id=? AND updated_at_ms>? ORDER BY updated_at_ms,counter,device_id,event_id LIMIT ?`
	args := []any{profileID, since, limit + 1}
	if cursor != nil {
		query = `SELECT event_id,device_id,entity,entity_id,action,updated_at_ms,counter,payload_json
			FROM sync_events WHERE profile_id=? AND
			(updated_at_ms>? OR (updated_at_ms=? AND counter>?) OR
			(updated_at_ms=? AND counter=? AND device_id>?) OR
			(updated_at_ms=? AND counter=? AND device_id=? AND event_id>?))
			ORDER BY updated_at_ms,counter,device_id,event_id LIMIT ?`
		args = []any{profileID, cursor.UpdatedAt, cursor.UpdatedAt, cursor.Counter,
			cursor.UpdatedAt, cursor.Counter, cursor.DeviceID,
			cursor.UpdatedAt, cursor.Counter, cursor.DeviceID, cursor.EventID, limit + 1}
	}
	rows, err := s.db.QueryContext(ctx, query, args...)
	if err != nil {
		return nil, false, nil, err
	}
	defer rows.Close()
	events := make([]Event, 0, limit+1)
	for rows.Next() {
		var e Event
		var payload string
		if err := rows.Scan(&e.EventID, &e.DeviceID, &e.Entity, &e.EntityID, &e.Action,
			&e.UpdatedAt, &e.Counter, &payload); err != nil {
			return nil, false, nil, err
		}
		if err := json.Unmarshal([]byte(payload), &e.Payload); err != nil {
			return nil, false, nil, err
		}
		events = append(events, e)
	}
	if err := rows.Err(); err != nil {
		return nil, false, nil, err
	}
	hasMore := len(events) > limit
	if hasMore {
		events = events[:limit]
	}
	var next *Cursor
	if len(events) > 0 {
		last := events[len(events)-1]
		next = &Cursor{last.UpdatedAt, last.Counter, last.DeviceID, last.EventID}
	}
	return events, hasMore, next, nil
}

func numberInt(val any) (int, bool) {
	n, ok := numberInt64(val)
	return int(n), ok
}

func numberInt64(val any) (int64, bool) {
	switch n := val.(type) {
	case json.Number:
		v, err := n.Int64()
		return v, err == nil
	case float64:
		return int64(n), true
	case int64:
		return n, true
	case int:
		return int64(n), true
	default:
		return 0, false
	}
}
