package core

import (
	"database/sql"
	"encoding/json"
	"math"
	"sort"
	"strings"
	"sync"
	"time"
)

// Thing is one device in AuraCore's own model of the home: a light, a plug, a heat pump, a sensor, a speaker.
// It is the same whichever integration it comes from (Matter, Zigbee, Home Assistant …).
type Thing struct {
	ID        string    `json:"id"`
	Name      string    `json:"name"`
	Kind      string    `json:"kind"` // light, switch, climate, sensor, cover, lock, media …
	Room      string    `json:"room,omitempty"`
	Source    string    `json:"source"` // the integration: "matter", "hue", "homeassistant" …
	On        bool      `json:"on"`
	Available bool      `json:"available"`
	State     string    `json:"state,omitempty"`
	Value     *float64  `json:"value,omitempty"`
	Unit      string    `json:"unit,omitempty"`
	Updated   time.Time `json:"updated"`
}

const (
	valueEvery = 10 * time.Minute // a sensor's reading goes into the log at most this often
	goneAfter  = 24 * time.Hour   // a device missing this long is taken out of the model
)

type known struct {
	Thing
	missingSince time.Time
	valueLogged  time.Time
}

// Home is AuraCore's model of the home. Integrations report what they see; Home works out what changed and
// writes that to the event log. It is kept in the database, so a restart is not mistaken for new devices.
type Home struct {
	db  *sql.DB
	log *Log
	now func() time.Time

	mu     sync.Mutex
	things map[string]*known
}

// NewHome loads the model saved by the last run.
func NewHome(db *sql.DB, log *Log) (*Home, error) {
	if _, err := db.Exec(`CREATE TABLE IF NOT EXISTS home_model (
    id TEXT PRIMARY KEY,
    data TEXT NOT NULL,
    missing_since INTEGER NOT NULL DEFAULT 0,
    value_logged INTEGER NOT NULL DEFAULT 0
)`); err != nil {
		return nil, err
	}
	h := &Home{db: db, log: log, now: time.Now, things: map[string]*known{}}
	rows, err := db.Query(`SELECT data, missing_since, value_logged FROM home_model`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	for rows.Next() {
		var data string
		var missing, logged int64
		if err := rows.Scan(&data, &missing, &logged); err != nil {
			return nil, err
		}
		var k known
		if json.Unmarshal([]byte(data), &k.Thing) != nil || k.ID == "" {
			continue
		}
		if missing > 0 {
			k.missingSince = time.UnixMilli(missing)
		}
		if logged > 0 {
			k.valueLogged = time.UnixMilli(logged)
		}
		h.things[k.ID] = &k
	}
	return h, rows.Err()
}

// Report is everything source sees right now. New devices become "home.added", changes "home.changed", and a
// device the source stops reporting first becomes unavailable, then "home.removed" after a day.
func (h *Home) Report(source string, things []Thing) {
	now := h.now()
	h.mu.Lock()
	defer h.mu.Unlock()
	seen := map[string]bool{}
	for _, t := range things {
		if t.ID == "" {
			continue
		}
		t.Source, t.Updated = source, now
		seen[t.ID] = true
		old, ok := h.things[t.ID]
		if !ok {
			k := &known{Thing: t, valueLogged: now}
			h.things[t.ID] = k
			h.save(k)
			h.emit("home.added", t, map[string]any{"kind": t.Kind, "name": t.Name, "source": source})
			continue
		}
		changed := diff(old.Thing, t)
		valueDue := t.Value != nil && (old.Value == nil || *t.Value != *old.Value) && now.Sub(old.valueLogged) >= valueEvery
		if valueDue {
			changed = append(changed, "value")
		}
		wasMissing := !old.missingSince.IsZero()
		keepLogged := old.valueLogged
		if valueDue {
			keepLogged = now
		}
		old.Thing, old.missingSince, old.valueLogged = t, time.Time{}, keepLogged
		if len(changed) > 0 || wasMissing {
			h.save(old)
		}
		if len(changed) > 0 {
			h.emit("home.changed", t, changes(t, changed))
		}
	}
	for id, k := range h.things {
		if k.Source != source || seen[id] {
			continue
		}
		switch {
		case k.missingSince.IsZero():
			k.missingSince = now
			if k.Available {
				k.Available = false
				h.emit("home.changed", k.Thing, changes(k.Thing, []string{"available"}))
			}
			h.save(k)
		case now.Sub(k.missingSince) >= goneAfter:
			delete(h.things, id)
			_, _ = h.db.Exec(`DELETE FROM home_model WHERE id = ?`, id)
			h.emit("home.removed", k.Thing, map[string]any{"name": k.Name})
		}
	}
}

// diff lists what changed that matters for what happens in the home (the reading is handled separately).
func diff(a, b Thing) []string {
	var out []string
	if a.On != b.On {
		out = append(out, "on")
	}
	if a.Available != b.Available {
		out = append(out, "available")
	}
	if a.State != b.State && !(a.Value != nil && b.Value != nil) { // a sensor's state is its reading
		out = append(out, "state")
	}
	if a.Room != b.Room {
		out = append(out, "room")
	}
	if a.Name != b.Name {
		out = append(out, "name")
	}
	return out
}

func changes(t Thing, changed []string) map[string]any {
	d := map[string]any{"changed": changed, "on": t.On, "available": t.Available, "kind": t.Kind}
	if t.State != "" {
		d["state"] = t.State
	}
	if t.Value != nil && !math.IsNaN(*t.Value) && !math.IsInf(*t.Value, 0) {
		d["value"] = *t.Value
		if t.Unit != "" {
			d["unit"] = t.Unit
		}
	}
	for _, c := range changed {
		if c == "name" {
			d["name"] = t.Name
		}
	}
	return d
}

func (h *Home) emit(kind string, t Thing, data map[string]any) {
	_, _ = h.log.Emit(Event{Source: t.Source, Kind: kind, Subject: t.ID, Room: t.Room, Data: data})
}

func (h *Home) save(k *known) {
	b, err := json.Marshal(k.Thing)
	if err != nil {
		return
	}
	var missing, logged int64
	if !k.missingSince.IsZero() {
		missing = k.missingSince.UnixMilli()
	}
	if !k.valueLogged.IsZero() {
		logged = k.valueLogged.UnixMilli()
	}
	_, _ = h.db.Exec(`INSERT INTO home_model (id, data, missing_since, value_logged) VALUES (?, ?, ?, ?)
ON CONFLICT(id) DO UPDATE SET data = excluded.data, missing_since = excluded.missing_since, value_logged = excluded.value_logged`,
		k.ID, string(b), missing, logged)
}

// Thing is one device as the home model knows it now.
func (h *Home) Thing(id string) (Thing, bool) {
	h.mu.Lock()
	defer h.mu.Unlock()
	k, ok := h.things[id]
	if !ok {
		return Thing{}, false
	}
	return k.Thing, true
}

// Things is the whole home, sorted by room and name.
func (h *Home) Things() []Thing {
	h.mu.Lock()
	out := make([]Thing, 0, len(h.things))
	for _, k := range h.things {
		out = append(out, k.Thing)
	}
	h.mu.Unlock()
	sort.Slice(out, func(i, j int) bool {
		if out[i].Room != out[j].Room {
			return out[i].Room < out[j].Room
		}
		return strings.ToLower(out[i].Name) < strings.ToLower(out[j].Name)
	})
	return out
}

// Rooms are the rooms that have at least one device.
func (h *Home) Rooms() []string {
	set := map[string]bool{}
	for _, t := range h.Things() {
		if t.Room != "" {
			set[t.Room] = true
		}
	}
	out := make([]string, 0, len(set))
	for r := range set {
		out = append(out, r)
	}
	sort.Strings(out)
	return out
}
