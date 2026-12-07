package auraconnect

import (
	"encoding/json"
	"errors"
	"fmt"
	"time"
)

// ProfileContent is a credential-free projection for paired clients and the dashboard.
type ProfileContent struct {
	ProfileID        string                      `json:"profile_id"`
	ContinueWatching []map[string]any            `json:"continue_watching"`
	Watchlist        []map[string]any            `json:"watchlist"`
	Likes            map[string][]map[string]any `json:"likes"`
	Playlists        []map[string]any            `json:"playlists"`
}

func emptyProfileContent() ProfileContent {
	return ProfileContent{ContinueWatching: []map[string]any{}, Watchlist: []map[string]any{}, Likes: map[string][]map[string]any{"media": {}, "tracks": {}, "albums": {}, "artists": {}}, Playlists: []map[string]any{}}
}
func profileContent(snap *AuraSnapshot, profile string) (ProfileContent, error) {
	state := emptyProfileContent()
	if raw := snap.Modules["profile_state_"+CanonicalProfile(profile)]; len(raw) > 0 {
		if err := json.Unmarshal(raw, &state); err != nil {
			return state, err
		}
	}
	state.ProfileID = CanonicalProfile(profile)
	return state, nil
}
func (s *Store) ProfileState(profile string) (ProfileContent, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	snap, err := s.loadUnlocked()
	if err != nil {
		return ProfileContent{}, err
	}
	return profileContent(snap, profile)
}

// ApplyProfileEvent commits events before they are broadcast. Authorization belongs
// to the dispatch handler; no credentials or arbitrary client fields are retained.
func (s *Store) ApplyProfileEvent(env Envelope) error {
	kind := env.Module + "." + env.Action
	if kind != "media.progress" && kind != "media.watchlist" && kind != "sync.like" {
		return nil
	}
	var p struct {
		Profile    string `json:"profileId"`
		MediaID    string `json:"mediaId"`
		MediaType  string `json:"mediaType"`
		EntityID   string `json:"entityId"`
		EntityType string `json:"entityType"`
		Title      string `json:"title"`
		Season     int    `json:"season"`
		Episode    int    `json:"episode"`
		Position   int64  `json:"positionMs"`
		Duration   int64  `json:"durationMs"`
		Saved      *bool  `json:"saved"`
		Liked      *bool  `json:"liked"`
		Status     string `json:"status"`
	}
	if json.Unmarshal(env.Payload, &p) != nil || p.Profile == "" {
		return errors.New("invalid profile event")
	}
	if kind == "sync.like" {
		p.MediaID = p.EntityID
	}
	if p.MediaID == "" || len(p.MediaID) > 256 || p.Position < 0 || p.Duration < 0 || p.Season < 0 || p.Episode < 0 {
		return errors.New("invalid media event")
	}
	if kind == "media.watchlist" && p.Saved == nil || kind == "sync.like" && p.Liked == nil {
		return errors.New("missing event state")
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	snap, err := s.loadUnlocked()
	if err != nil {
		return err
	}
	state, err := profileContent(snap, p.Profile)
	if err != nil {
		return err
	}
	now := time.Now().UnixMilli()
	row := map[string]any{"media_id": p.MediaID, "media_type": p.MediaType, "title": p.Title, "updated_at_ms": now}
	update := func(rows []map[string]any, idKey string, keep bool, episode bool) []map[string]any {
		out := make([]map[string]any, 0, len(rows)+1)
		for _, old := range rows {
			same := old[idKey] == p.MediaID
			if episode {
				same = same && fmt.Sprint(old["season"]) == fmt.Sprint(p.Season) && fmt.Sprint(old["episode"]) == fmt.Sprint(p.Episode)
			}
			if !same {
				out = append(out, old)
			}
		}
		if keep {
			out = append(out, row)
		}
		return out
	}
	switch kind {
	case "media.watchlist":
		state.Watchlist = update(state.Watchlist, "media_id", *p.Saved, false)
	case "media.progress":
		row["season"], row["episode"], row["position_ms"], row["duration_ms"] = p.Season, p.Episode, p.Position, p.Duration
		state.ContinueWatching = update(state.ContinueWatching, "media_id", p.Status != "completed" && p.Status != "removed", true)
	case "sync.like":
		bucket := map[string]string{"media": "media", "movie": "media", "tv": "media", "track": "tracks", "album": "albums", "artist": "artists"}[p.EntityType]
		if bucket == "" {
			return errors.New("invalid like type")
		}
		if state.Likes == nil {
			state.Likes = emptyProfileContent().Likes
		}
		row["entity_id"] = p.EntityID
		state.Likes[bucket] = update(state.Likes[bucket], "entity_id", *p.Liked, false)
	}
	raw, err := json.Marshal(state)
	if err != nil {
		return err
	}
	if snap.Modules == nil {
		snap.Modules = map[string]json.RawMessage{}
	}
	snap.Modules["profile_state_"+CanonicalProfile(p.Profile)] = raw
	snap.CreatedAt = now
	snap.SnapshotID = fmt.Sprintf("snap_%d", now)
	encoded, err := json.Marshal(snap)
	if err != nil {
		return err
	}
	_, err = s.db.Exec(`INSERT INTO aura_state(id,snapshot_json,updated_at) VALUES(1,?,?) ON CONFLICT(id) DO UPDATE SET snapshot_json=excluded.snapshot_json,updated_at=excluded.updated_at`, string(encoded), now)
	return err
}
