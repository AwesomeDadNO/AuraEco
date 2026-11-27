package api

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

	"github.com/AwesomeDadNO/AuraSystem/AuraSync/internal/store"
)

const ProtocolVersion = 1

type repository interface {
	Insert(context.Context, string, store.Event) (bool, error)
	Page(context.Context, string, int64, *store.Cursor, int) ([]store.Event, bool, *store.Cursor, error)
}

type Server struct {
	store  repository
	tokens map[string]string
}

func New(repository repository, tokens map[string]string) http.Handler {
	s := &Server{store: repository, tokens: make(map[string]string, len(tokens))}
	for token, profile := range tokens {
		s.tokens[token] = profile
	}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", s.health)
	mux.Handle("/api/v1/sync/events", s.authorize(http.HandlerFunc(s.events)))
	return securityHeaders(mux)
}

func (s *Server) health(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "protocolVersion": ProtocolVersion})
}

func (s *Server) authorize(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		r.Header.Set("Cache-Control", "no-store")
		token := strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")
		profile := ""
		for candidate, id := range s.tokens {
			if len(candidate) == len(token) && subtle.ConstantTimeCompare([]byte(candidate), []byte(token)) == 1 {
				profile = id
			}
		}
		if profile == "" {
			writeJSON(w, http.StatusUnauthorized, map[string]any{"error": "unauthorized"})
			return
		}
		next.ServeHTTP(w, r.WithContext(context.WithValue(r.Context(), profileContextKey{}, profile)))
	})
}

type profileContextKey struct{}

func (s *Server) events(w http.ResponseWriter, r *http.Request) {
	profile, _ := r.Context().Value(profileContextKey{}).(string)
	switch r.Method {
	case http.MethodPost:
		s.push(w, r, profile)
	case http.MethodGet:
		s.pull(w, r, profile)
	default:
		w.Header().Set("Allow", "GET, POST")
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"error": "method_not_allowed"})
	}
}

type pushRequest struct {
	ProtocolVersion int           `json:"protocolVersion"`
	Events          []store.Event `json:"events"`
}

func (s *Server) push(w http.ResponseWriter, r *http.Request, profile string) {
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
	normalized := make([]store.Event, 0, len(request.Events))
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

func (s *Server) pull(w http.ResponseWriter, r *http.Request, profile string) {
	query := r.URL.Query()
	since, err := strconv.ParseInt(query.Get("sinceMs"), 10, 64)
	if err != nil && query.Get("sinceMs") != "" {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "invalid_cursor"})
		return
	}
	var cursor *store.Cursor
	if encoded := query.Get("cursor"); encoded != "" {
		var c cursorEnvelope
		if json.Unmarshal([]byte(encoded), &c) != nil || !validDevice.MatchString(c.DeviceID) || !validID.MatchString(c.EventID) || c.UpdatedAt < 0 || c.Counter < 0 {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "invalid_cursor"})
			return
		}
		cursor = &store.Cursor{UpdatedAt: c.UpdatedAt, Counter: c.Counter, DeviceID: c.DeviceID, EventID: c.EventID}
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

func securityHeaders(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("X-Content-Type-Options", "nosniff")
		w.Header().Set("Cache-Control", "no-store")
		next.ServeHTTP(w, r)
	})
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

func normalizeEvent(e store.Event, now int64) (store.Event, bool) {
	if !validEventID.MatchString(e.EventID) || !validDevice.MatchString(e.DeviceID) || e.UpdatedAt < 1 || e.UpdatedAt > now+300_000 || e.Counter < 0 || e.Counter > 1_000_000 {
		return store.Event{}, false
	}
	if e.Payload == nil {
		return store.Event{}, false
	}
	p := e.Payload
	if e.Action == "delete" {
		if !validStateEntityID(e.Entity, e.EntityID) || e.Entity == "watchlist" || e.Entity == "liked" || e.Entity == "watched-episode" || len(p) != 0 {
			return store.Event{}, false
		}
		e.Payload = map[string]any{}
		return e, true
	}
	switch e.Entity {
	case "watchlist", "liked", "watched-episode":
		value, ok := p["value"].(bool)
		if !ok || e.Action != "set" || !onlyFields(p, "value") {
			return store.Event{}, false
		}
		switch e.Entity {
		case "watchlist", "liked":
			if !validMovieTV.MatchString(e.EntityID) {
				return store.Event{}, false
			}
		default:
			if !validWatched.MatchString(e.EntityID) {
				return store.Event{}, false
			}
		}
		e.Payload = map[string]any{"value": value}
	case "media-progress":
		if !validProgress.MatchString(e.EntityID) || e.Action != "upsert" || !allowed(p, "status", "positionMs", "durationMs") || !onlyFields(p, "status", "positionMs", "durationMs") {
			return store.Event{}, false
		}
		status, ok := p["status"].(string)
		status = strings.ToUpper(status)
		position, pOK := number(p["positionMs"])
		duration, dOK := number(p["durationMs"])
		if !ok || !oneOf(status, "WATCHING", "COMPLETED", "PLAN_TO_WATCH", "DROPPED", "LIKED") || !pOK || !dOK || position < 0 || duration < 0 || position > 31_536_000_000 || duration > 31_536_000_000 {
			return store.Event{}, false
		}
		if duration > 0 && position > duration {
			position = duration
		}
		e.Payload = map[string]any{"status": status, "positionMs": position, "durationMs": duration}
	case "custom-list":
		title, ok := p["title"].(string)
		if !validList.MatchString(e.EntityID) || e.Action != "upsert" || !ok || strings.TrimSpace(title) == "" || len([]rune(title)) > 120 || !onlyFields(p, "title", "description", "color", "icon") {
			return store.Event{}, false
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
			return store.Event{}, false
		}
		if !nOK {
			order = 0
		}
		e.Payload = map[string]any{"mediaId": media, "order": order}
	case "liked-track":
		title, ok := p["title"].(string)
		if !validTrack.MatchString(e.EntityID) || e.Action != "upsert" || !ok || strings.TrimSpace(title) == "" || len([]rune(title)) > 240 || !onlyFields(p, "title", "artist", "album", "cover") {
			return store.Event{}, false
		}
		artist, _ := p["artist"].(string)
		album, _ := p["album"].(string)
		clean := map[string]any{"title": strings.TrimSpace(title), "artist": string([]rune(artist)[:minInt(len([]rune(artist)), 240)]), "album": string([]rune(album)[:minInt(len([]rune(album)), 240)])}
		if cover, ok := p["cover"].(string); ok && strings.HasPrefix(cover, "https://") && len(cover) <= 2048 && !regexp.MustCompile(`(?i)(token|authorization|arl|api[_-]?key)=`).MatchString(cover) {
			clean["cover"] = cover
		}
		e.Payload = clean
	default:
		return store.Event{}, false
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
