// Package core is AuraCore's kernel: the event log, the home model and the interface modules (AuraHome,
// AuraMediaEngine …) plug into. The core never names a module; modules register themselves with it.
package core

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"regexp"
	"strings"
	"sync"
	"time"
)

// Event is one thing that happened in the home, whatever produced it: "home.changed" for a light that went on,
// "media.play" for a film started on the TV, "link.paired" for a new Aura device. It is what the local AI will
// learn from, so it names what changed in Aura's own terms, never an integration's.
type Event struct {
	ID      int64          `json:"id"`
	At      time.Time      `json:"at"`
	Source  string         `json:"source"`            // who reported it: a module or integration ("home", "hue", "media" …)
	Kind    string         `json:"kind"`              // dotted, lower case: "home.changed", "media.play"
	Subject string         `json:"subject,omitempty"` // what it is about: a device or entity id
	Room    string         `json:"room,omitempty"`
	Profile string         `json:"profile,omitempty"` // whose doing it was, when known
	Data    map[string]any `json:"data,omitempty"`
}

var validKind = regexp.MustCompile(`^[a-z][a-z0-9_]*(\.[a-z0-9_]+)+$`)

const (
	maxDataBytes = 8 << 10
	defaultKeep  = 365 * 24 * time.Hour
	maxRows      = 500_000
)

// Log keeps events in AuraCore's database and hands new ones to live subscribers.
type Log struct {
	db   *sql.DB
	keep time.Duration
	now  func() time.Time

	mu      sync.Mutex
	subs    map[chan Event]struct{}
	emitted int
	sealer  Sealer
}

// Sealer encrypts what an event holds before it is stored (AuraGuard's vault). The kind, time, subject, room
// and profile stay readable, so the log can still be searched; the details are what is encrypted.
type Sealer interface {
	Seal(plain []byte, purpose string) string
	Open(sealed, purpose string) ([]byte, error)
}

const sealedData = "aura1:" // the vault's mark; older rows without it are plain JSON

// Encrypt makes the log encrypt the details of every event from now on, and of the ones already stored.
func (l *Log) Encrypt(s Sealer) error {
	l.mu.Lock()
	l.sealer = s
	l.mu.Unlock()
	rows, err := l.db.Query(`SELECT id, data FROM events WHERE data != '' AND data NOT LIKE 'aura1:%'`)
	if err != nil {
		return err
	}
	type plain struct {
		id   int64
		data string
	}
	var todo []plain
	for rows.Next() {
		var p plain
		if err := rows.Scan(&p.id, &p.data); err != nil {
			rows.Close()
			return err
		}
		todo = append(todo, p)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return err
	}
	tx, err := l.db.Begin()
	if err != nil {
		return err
	}
	for _, p := range todo {
		if _, err := tx.Exec(`UPDATE events SET data = ? WHERE id = ?`, s.Seal([]byte(p.data), "event"), p.id); err != nil {
			_ = tx.Rollback()
			return err
		}
	}
	return tx.Commit()
}

// NewLog creates the events table if needed. keep is how long events are kept (0: a year).
func NewLog(db *sql.DB, keep time.Duration) (*Log, error) {
	if keep <= 0 {
		keep = defaultKeep
	}
	_, err := db.Exec(`
CREATE TABLE IF NOT EXISTS events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    at INTEGER NOT NULL,
    source TEXT NOT NULL,
    kind TEXT NOT NULL,
    subject TEXT NOT NULL DEFAULT '',
    room TEXT NOT NULL DEFAULT '',
    profile TEXT NOT NULL DEFAULT '',
    data TEXT NOT NULL DEFAULT ''
);
CREATE INDEX IF NOT EXISTS events_at ON events(at);
CREATE INDEX IF NOT EXISTS events_kind_at ON events(kind, at);
CREATE INDEX IF NOT EXISTS events_subject_at ON events(subject, at);`)
	if err != nil {
		return nil, err
	}
	return &Log{db: db, keep: keep, now: time.Now, subs: map[chan Event]struct{}{}}, nil
}

// Emit stores e and passes it to subscribers. At defaults to now. A subscriber that falls behind misses events
// rather than holding up the one who emits.
func (l *Log) Emit(e Event) (Event, error) {
	if !validKind.MatchString(e.Kind) {
		return e, errors.New("event kind must look like area.what, in lower case")
	}
	e.Source = strings.TrimSpace(e.Source)
	if e.Source == "" {
		return e, errors.New("event needs a source")
	}
	if e.At.IsZero() {
		e.At = l.now()
	}
	e.At = e.At.UTC().Truncate(time.Millisecond)
	data := ""
	if len(e.Data) > 0 {
		b, err := json.Marshal(e.Data)
		if err != nil {
			return e, err
		}
		if len(b) > maxDataBytes {
			return e, errors.New("event data is too large")
		}
		data = string(b)
		l.mu.Lock()
		if l.sealer != nil {
			data = l.sealer.Seal(b, "event")
		}
		l.mu.Unlock()
	}
	res, err := l.db.Exec(`INSERT INTO events (at, source, kind, subject, room, profile, data) VALUES (?, ?, ?, ?, ?, ?, ?)`,
		e.At.UnixMilli(), e.Source, e.Kind, e.Subject, e.Room, e.Profile, data)
	if err != nil {
		return e, err
	}
	e.ID, _ = res.LastInsertId()

	l.mu.Lock()
	for ch := range l.subs {
		select {
		case ch <- e:
		default:
		}
	}
	l.emitted++
	prune := l.emitted%1000 == 0
	l.mu.Unlock()
	if prune {
		_ = l.Prune()
	}
	return e, nil
}

// Subscribe returns new events as they happen. Call cancel when done.
func (l *Log) Subscribe() (<-chan Event, func()) {
	ch := make(chan Event, 64)
	l.mu.Lock()
	l.subs[ch] = struct{}{}
	l.mu.Unlock()
	var once sync.Once
	return ch, func() {
		once.Do(func() {
			l.mu.Lock()
			delete(l.subs, ch)
			l.mu.Unlock()
			close(ch)
		})
	}
}

// Filter picks events for Query. Zero values mean "any".
type Filter struct {
	AfterID int64
	Since   time.Time
	Until   time.Time
	Kinds   []string // exact kinds, or a prefix ending in "." ("home." for every home event)
	Subject string
	Limit   int // newest first when AfterID is 0; at most 1000
}

// Query returns events matching f: the newest first, or, with AfterID, the ones after it in order (for catching up).
func (l *Log) Query(ctx context.Context, f Filter) ([]Event, error) {
	var where []string
	var args []any
	if f.AfterID > 0 {
		where, args = append(where, "id > ?"), append(args, f.AfterID)
	}
	if !f.Since.IsZero() {
		where, args = append(where, "at >= ?"), append(args, f.Since.UnixMilli())
	}
	if !f.Until.IsZero() {
		where, args = append(where, "at < ?"), append(args, f.Until.UnixMilli())
	}
	if f.Subject != "" {
		where, args = append(where, "subject = ?"), append(args, f.Subject)
	}
	if len(f.Kinds) > 0 {
		var or []string
		for _, k := range f.Kinds {
			if strings.HasSuffix(k, ".") {
				or, args = append(or, "kind LIKE ? ESCAPE '\\'"), append(args, strings.ReplaceAll(k, "_", `\_`)+"%")
			} else {
				or, args = append(or, "kind = ?"), append(args, k)
			}
		}
		where = append(where, "("+strings.Join(or, " OR ")+")")
	}
	limit := f.Limit
	if limit <= 0 || limit > 1000 {
		limit = 1000
	}
	q := `SELECT id, at, source, kind, subject, room, profile, data FROM events`
	if len(where) > 0 {
		q += " WHERE " + strings.Join(where, " AND ")
	}
	if f.AfterID > 0 {
		q += " ORDER BY id ASC"
	} else {
		q += " ORDER BY id DESC"
	}
	q += " LIMIT ?"
	args = append(args, limit)
	rows, err := l.db.QueryContext(ctx, q, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	l.mu.Lock()
	sealer := l.sealer
	l.mu.Unlock()
	out := []Event{}
	for rows.Next() {
		var e Event
		var at int64
		var data string
		if err := rows.Scan(&e.ID, &at, &e.Source, &e.Kind, &e.Subject, &e.Room, &e.Profile, &data); err != nil {
			return nil, err
		}
		e.At = time.UnixMilli(at).UTC()
		raw := []byte(data)
		if strings.HasPrefix(data, sealedData) {
			if sealer == nil {
				raw = nil
			} else if raw, err = sealer.Open(data, "event"); err != nil {
				raw = nil // another key (a restore without it): the event is kept, its details are not readable
			}
		}
		if len(raw) > 0 {
			_ = json.Unmarshal(raw, &e.Data)
		}
		out = append(out, e)
	}
	return out, rows.Err()
}

// Prune drops events older than the keep time, and the oldest when there are more than half a million.
func (l *Log) Prune() error {
	if _, err := l.db.Exec(`DELETE FROM events WHERE at < ?`, l.now().Add(-l.keep).UnixMilli()); err != nil {
		return err
	}
	_, err := l.db.Exec(`DELETE FROM events WHERE id <= (SELECT id FROM events ORDER BY id DESC LIMIT 1 OFFSET ?)`, maxRows)
	return err
}

// Clear removes every event (the owner's "forget what you have learned").
func (l *Log) Clear() error {
	_, err := l.db.Exec(`DELETE FROM events`)
	return err
}

// Count is the number of stored events.
func (l *Log) Count() (n int, err error) {
	err = l.db.QueryRow(`SELECT COUNT(*) FROM events`).Scan(&n)
	return n, err
}
