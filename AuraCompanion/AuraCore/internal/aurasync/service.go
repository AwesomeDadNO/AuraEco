package aurasync

import (
	"context"
	"crypto/subtle"
	"encoding/json"
	"io"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"time"
)

const ProtocolVersion = 1

type Config struct {
	Enabled bool              `json:"enabled"`
	Tokens  map[string]string `json:"tokens,omitempty"` // bearer token -> profile_id
}

type Service struct {
	store        *Store
	cfgProvider  func() Config
	deviceLookup func(token string) (string, bool)
}

func New(dbPath string, cfgProvider func() Config, deviceLookup func(string) (string, bool)) (*Service, error) {
	st, err := Open(dbPath)
	if err != nil {
		return nil, err
	}
	return &Service{
		store:        st,
		cfgProvider:  cfgProvider,
		deviceLookup: deviceLookup,
	}, nil
}

func (s *Service) Close() error {
	if s.store != nil {
		return s.store.Close()
	}
	return nil
}

func (s *Service) RegisterRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /healthz", s.health)
	mux.HandleFunc("GET /api/v1/sync/healthz", s.health)
	mux.Handle("POST /api/v1/sync/events", s.authorize(http.HandlerFunc(s.push)))
	mux.Handle("GET /api/v1/sync/events", s.authorize(http.HandlerFunc(s.pull)))
}

func (s *Service) health(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "protocolVersion": ProtocolVersion})
}

type profileContextKey struct{}

func (s *Service) authorize(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("X-Content-Type-Options", "nosniff")
		authHeader := r.Header.Get("Authorization")
		token := strings.TrimPrefix(authHeader, "Bearer ")
		token = strings.TrimSpace(token)
		if token == "" {
			writeJSON(w, http.StatusUnauthorized, map[string]any{"error": "unauthorized"})
			return
		}

		profile := ""
		cfg := s.cfgProvider()
		for candidate, id := range cfg.Tokens {
			if len(candidate) == len(token) && subtle.ConstantTimeCompare([]byte(candidate), []byte(token)) == 1 {
				profile = id
				break
			}
		}

		if profile == "" && s.deviceLookup != nil {
			if devProfile, ok := s.deviceLookup(token); ok {
				profile = devProfile
			}
		}

		if profile == "" {
			writeJSON(w, http.StatusUnauthorized, map[string]any{"error": "unauthorized"})
			return
		}

		next.ServeHTTP(w, r.WithContext(context.WithValue(r.Context(), profileContextKey{}, profile)))
	})
}

type pushRequest struct {
	ProtocolVersion int     `json:"protocolVersion"`
	Events          []Event `json:"events"`
}

func (s *Service) push(w http.ResponseWriter, r *http.Request) {
	profile, _ := r.Context().Value(profileContextKey{}).(string)
	r.Body = http.MaxBytesReader(w, r.Body, 2<<20)
	decoder := json.NewDecoder(r.Body)
	decoder.UseNumber()
	var request pushRequest
	if err := decoder.Decode(&request); err != nil || request.ProtocolVersion != ProtocolVersion || len(request.Events) > 200 {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "invalid_request"})
		return
	}
	if err := decoder.Decode(&struct{}{}); err != io.EOF {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "invalid_request"})
		return
	}

	now := time.Now().UnixMilli()
	accepted := 0
	normalized := make([]Event, 0, len(request.Events))
	for _, event := range request.Events {
		clean, ok := normalizeEvent(event, now)
		if !ok {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "invalid_event"})
			return
		}
		normalized = append(normalized, clean)
	}
	for _, event := range normalized {
		added, err := s.store.Insert(r.Context(), profile, event)
		if err != nil {
			writeJSON(w, http.StatusInternalServerError, map[string]any{"error": "storage_error"})
			return
		}
		if added {
			accepted++
		}
	}
	writeJSON(w, http.StatusAccepted, map[string]any{"accepted": accepted, "protocolVersion": ProtocolVersion})
}

type cursorEnvelope struct {
	UpdatedAt int64  `json:"updatedAtMs"`
	Counter   int64  `json:"counter"`
	DeviceID  string `json:"deviceId"`
	EventID   string `json:"eventId"`
}

func (s *Service) pull(w http.ResponseWriter, r *http.Request) {
	profile, _ := r.Context().Value(profileContextKey{}).(string)
	query := r.URL.Query()
	since, err := strconv.ParseInt(query.Get("sinceMs"), 10, 64)
	if err != nil && query.Get("sinceMs") != "" {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "invalid_cursor"})
		return
	}
	var cursor *Cursor
	if encoded := query.Get("cursor"); encoded != "" {
		var c cursorEnvelope
		if json.Unmarshal([]byte(encoded), &c) != nil || !validDevice.MatchString(c.DeviceID) || !validID.MatchString(c.EventID) || c.UpdatedAt < 0 || c.Counter < 0 {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "invalid_cursor"})
			return
		}
		cursor = &Cursor{UpdatedAt: c.UpdatedAt, Counter: c.Counter, DeviceID: c.DeviceID, EventID: c.EventID}
	}
	events, more, next, err := s.store.Page(r.Context(), profile, since, cursor, 200)
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]any{"error": "storage_error"})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"protocolVersion": ProtocolVersion,
		"events":          events,
		"hasMore":         more,
		"nextCursor":      next,
	})
}

func writeJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}

var (
	validID       = regexp.MustCompile(`^[A-Za-z0-9._:-]{1,220}$`)
	validDevice   = regexp.MustCompile(`^[A-Za-z0-9._:-]{1,128}$`)
	validEventID  = regexp.MustCompile(`^[A-Za-z0-9._:-]{3,200}$`)
	validMedia    = regexp.MustCompile(`^(tmdb:(movie|tv):[A-Za-z0-9._:-]{1,160}|(deezer|plex|emby|jellyfin|local):track:[A-Za-z0-9._:-]{1,160}|mbid:track:[A-Fa-f0-9-]{8,64})$`)
	validTrack    = regexp.MustCompile(`^((deezer|plex|emby|jellyfin|local):track:[A-Za-z0-9._:-]{1,160}|mbid:track:[A-Fa-f0-9-]{8,64})$`)
	validProgress = regexp.MustCompile(`^(tmdb:(movie|tv):[A-Za-z0-9._:-]{1,160}|tmdb:tv:[0-9]{1,12}:s[0-9]{1,3}e[0-9]{1,4}|(deezer|plex|emby|jellyfin|local):track:[A-Za-z0-9._:-]{1,160}|mbid:track:[A-Fa-f0-9-]{8,64})$`)
	validMovieTV  = regexp.MustCompile(`^tmdb:(movie|tv):[A-Za-z0-9._:-]{1,160}$`)
	validWatched  = regexp.MustCompile(`(?i)^tmdb:tv:[A-Za-z0-9._:-]{1,160}:s[0-9]{1,3}e[0-9]{1,4}$`)
	validList     = regexp.MustCompile(`^list:[A-Za-z0-9._:-]{1,160}$`)
	validListItem = regexp.MustCompile(`^list:[A-Za-z0-9._:-]{1,160}:item:[A-Za-z0-9._:-]{1,180}$`)
)

func normalizeEvent(e Event, now int64) (Event, bool) {
	if !validEventID.MatchString(e.EventID) || !validDevice.MatchString(e.DeviceID) || e.UpdatedAt < 1 || e.UpdatedAt > now+300_000 || e.Counter < 0 || e.Counter > 1_000_000 {
		return Event{}, false
	}
	if e.Payload == nil {
		return Event{}, false
	}
	p := e.Payload
	if e.Action == "delete" {
		if !validStateEntityID(e.Entity, e.EntityID) || e.Entity == "watchlist" || e.Entity == "liked" || e.Entity == "watched-episode" || len(p) != 0 {
			return Event{}, false
		}
		e.Payload = map[string]any{}
		return e, true
	}
	switch e.Entity {
	case "watchlist", "liked", "watched-episode":
		value, ok := p["value"].(bool)
		if !ok || e.Action != "set" || !onlyFields(p, "value") {
			return Event{}, false
		}
		switch e.Entity {
		case "watchlist", "liked":
			if !validMovieTV.MatchString(e.EntityID) {
				return Event{}, false
			}
		default:
			if !validWatched.MatchString(e.EntityID) {
				return Event{}, false
			}
		}
		e.Payload = map[string]any{"value": value}
	case "media-progress":
		if !validProgress.MatchString(e.EntityID) || e.Action != "upsert" || !allowed(p, "status", "positionMs", "durationMs") || !onlyFields(p, "status", "positionMs", "durationMs") {
			return Event{}, false
		}
		status, ok := p["status"].(string)
		status = strings.ToUpper(status)
		position, pOK := number(p["positionMs"])
		duration, dOK := number(p["durationMs"])
		if !ok || !oneOf(status, "WATCHING", "COMPLETED", "PLAN_TO_WATCH", "DROPPED", "LIKED") || !pOK || !dOK || position < 0 || duration < 0 || position > 31_536_000_000 || duration > 31_536_000_000 {
			return Event{}, false
		}
		if duration > 0 && position > duration {
			position = duration
		}
		e.Payload = map[string]any{"status": status, "positionMs": position, "durationMs": duration}
	case "custom-list":
		title, ok := p["title"].(string)
		if !validList.MatchString(e.EntityID) || e.Action != "upsert" || !ok || strings.TrimSpace(title) == "" || len([]rune(title)) > 120 || !onlyFields(p, "title", "description", "color", "icon") {
			return Event{}, false
		}
		description, _ := p["description"].(string)
		if len([]rune(description)) > 500 {
			description = string([]rune(description)[:500])
		}
		clean := map[string]any{"title": strings.TrimSpace(title), "description": description}
		if color, ok := p["color"].(string); ok && regexp.MustCompile(`^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$`).MatchString(color) {
			clean["color"] = color
		}
		if icon, ok := p["icon"].(string); ok && regexp.MustCompile(`^[A-Za-z0-9_-]{1,40}$`).MatchString(icon) {
			clean["icon"] = icon
		}
		e.Payload = clean
	case "custom-list-item":
		media, ok := p["mediaId"].(string)
		order, nOK := number(p["order"])
		if !validListItem.MatchString(e.EntityID) || e.Action != "upsert" || !ok || !validMedia.MatchString(media) || !onlyFields(p, "mediaId", "order") || p["order"] != nil && (!nOK || order < 0 || order > 1_000_000) {
			return Event{}, false
		}
		if !nOK {
			order = 0
		}
		e.Payload = map[string]any{"mediaId": media, "order": order}
	case "liked-track":
		title, ok := p["title"].(string)
		if !validTrack.MatchString(e.EntityID) || e.Action != "upsert" || !ok || strings.TrimSpace(title) == "" || len([]rune(title)) > 240 || !onlyFields(p, "title", "artist", "album", "cover") {
			return Event{}, false
		}
		artist, _ := p["artist"].(string)
		album, _ := p["album"].(string)
		clean := map[string]any{"title": strings.TrimSpace(title), "artist": string([]rune(artist)[:minInt(len([]rune(artist)), 240)]), "album": string([]rune(album)[:minInt(len([]rune(album)), 240)])}
		if cover, ok := p["cover"].(string); ok && strings.HasPrefix(cover, "https://") && len(cover) <= 2048 && !regexp.MustCompile(`(?i)(token|authorization|arl|api[_-]?key)=`).MatchString(cover) {
			clean["cover"] = cover
		}
		e.Payload = clean
	default:
		return Event{}, false
	}
	return e, true
}

func validStateEntityID(entity, id string) bool {
	switch entity {
	case "watchlist", "liked":
		return validMovieTV.MatchString(id)
	case "watched-episode":
		return validWatched.MatchString(id)
	case "media-progress":
		return validProgress.MatchString(id)
	case "liked-track":
		return validTrack.MatchString(id)
	case "custom-list":
		return validList.MatchString(id)
	case "custom-list-item":
		return validListItem.MatchString(id)
	default:
		return false
	}
}

func number(value any) (int64, bool) {
	switch n := value.(type) {
	case json.Number:
		v, err := n.Int64()
		return v, err == nil
	case float64:
		return int64(n), n == float64(int64(n))
	case int64:
		return n, true
	case int:
		return int64(n), true
	default:
		return 0, false
	}
}

func allowed(payload map[string]any, keys ...string) bool {
	for _, key := range keys {
		if _, exists := payload[key]; !exists {
			return false
		}
	}
	return true
}

func onlyFields(payload map[string]any, keys ...string) bool {
	allowed := make(map[string]struct{}, len(keys))
	for _, key := range keys {
		allowed[key] = struct{}{}
	}
	for key := range payload {
		if _, ok := allowed[key]; !ok {
			return false
		}
	}
	return true
}

func minInt(a, b int) int {
	if a < b {
		return a
	}
	return b
}

func oneOf(value string, allowed ...string) bool {
	for _, candidate := range allowed {
		if value == candidate {
			return true
		}
	}
	return false
}
