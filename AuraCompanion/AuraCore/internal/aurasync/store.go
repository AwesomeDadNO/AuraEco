package aurasync

import (
	"context"
	"database/sql"
	"encoding/json"
	"fmt"
	"net/url"
	"os"
	"path/filepath"

	_ "github.com/glebarez/go-sqlite"
)

const SchemaVersion = 1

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

type Store struct{ db *sql.DB }

func Open(path string) (*Store, error) {
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return nil, err
	}
	absPath, err := filepath.Abs(path)
	if err != nil {
		return nil, err
	}
	dsn := (&url.URL{Scheme: "file", Path: filepath.ToSlash(absPath)}).String()
	db, err := sql.Open("sqlite", dsn+"?_pragma=journal_mode(WAL)&_pragma=synchronous(FULL)&_pragma=busy_timeout(5000)&_pragma=foreign_keys(1)")
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1)
	if err := db.Ping(); err != nil {
		db.Close()
		return nil, err
	}
	if _, err := db.Exec(`CREATE TABLE IF NOT EXISTS schema_meta (version INTEGER NOT NULL);
		INSERT INTO schema_meta(version) SELECT 1 WHERE NOT EXISTS (SELECT 1 FROM schema_meta);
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
			ON sync_events(profile_id, updated_at_ms, counter, device_id, event_id);`); err != nil {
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
	return count == 1, err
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
