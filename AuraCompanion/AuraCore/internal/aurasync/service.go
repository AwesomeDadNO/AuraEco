package aurasync

import (
	"context"
	crand "crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
)

const ProtocolVersion = 2

type Config struct {
	Enabled bool              `json:"enabled"`
	Tokens  map[string]string `json:"tokens,omitempty"` // bearer token, or "sha256:" + its hash -> profile_id
}

type Service struct {
	store        *Store
	cfgProvider  func() Config
	deviceLookup func(token string) (DeviceScope, bool)
	adminLogged  func(r *http.Request) bool
	transportOK  func(*http.Request) bool

	hubMu sync.RWMutex
	hub   map[chan Event]string // channel -> profileID (or "*" for all)
}

// DeviceScope lists the profiles the server granted to a paired device.
type DeviceScope struct {
	ID       string
	Profiles []string
}

func (s *Service) SetTransportChecker(check func(*http.Request) bool) {
	s.transportOK = check
}

func New(dbPath string, cfgProvider func() Config, deviceLookup func(string) (DeviceScope, bool)) (*Service, error) {
	st, err := Open(dbPath)
	if err != nil {
		return nil, err
	}
	// Phones without profiles used to sync as "default", apart from AuraBox's main profile: bring that data home.
	if err := st.mergeIntoMain(context.Background()); err != nil {
		st.Close()
		return nil, fmt.Errorf("move the phone's data into the main profile: %w", err)
	}
	return &Service{
		store:        st,
		cfgProvider:  cfgProvider,
		deviceLookup: deviceLookup,
		hub:          make(map[chan Event]string),
	}, nil
}

// MainProfile is the household's main profile. A device that names no profile (AuraAmp on a phone) syncs into it,
// the same profile AuraBox's main profile uses, so likes, playlists and the rest meet on every device.
const MainProfile = "p_admin"

// canonicalProfile maps the older names for the main profile onto it.
func canonicalProfile(id string) string {
	if id == "" || id == "default" || id == "main" {
		return MainProfile
	}
	return id
}

func (s *Service) SetAdminChecker(fn func(r *http.Request) bool) {
	s.adminLogged = fn
}

// BackupTo writes a consistent copy of the AuraSync database to path (which must not exist).
func (s *Service) BackupTo(path string) error {
	s.store.writes.Lock()
	defer s.store.writes.Unlock()
	_, err := s.store.db.Exec("VACUUM INTO ?", path)
	return err
}

func (s *Service) Close() error {
	if s.store != nil {
		return s.store.Close()
	}
	return nil
}

func (s *Service) broadcast(profileID string, e Event) {
	s.hubMu.RLock()
	defer s.hubMu.RUnlock()
	for ch, p := range s.hub {
		if p == "*" || p == "" || p == profileID {
			select {
			case ch <- e:
			default:
			}
		}
	}
}

// ---- Route Registration --------------------------------------------------

func (s *Service) RegisterRoutes(mux *http.ServeMux) {
	register := func(pattern string, handler http.Handler) {
		mux.Handle(pattern, handler)
		if strings.HasPrefix(pattern, "GET /api/v1/") {
			mux.Handle(strings.Replace(pattern, "GET /api/v1/", "GET /api/", 1), handler)
		} else if strings.HasPrefix(pattern, "POST /api/v1/") {
			mux.Handle(strings.Replace(pattern, "POST /api/v1/", "POST /api/", 1), handler)
		} else if strings.HasPrefix(pattern, "PUT /api/v1/") {
			mux.Handle(strings.Replace(pattern, "PUT /api/v1/", "PUT /api/", 1), handler)
		} else if strings.HasPrefix(pattern, "DELETE /api/v1/") {
			mux.Handle(strings.Replace(pattern, "DELETE /api/v1/", "DELETE /api/", 1), handler)
		}
	}

	// Health & Info
	mux.HandleFunc("GET /healthz", s.health)
	register("GET /api/v1/sync/healthz", http.HandlerFunc(s.health))

	// Unified AuraSync v3 Handshake, Atomic ProfileBundle (+ profile-bound ARL) & Backup
	register("GET /api/v1/sync/hello", s.authorize(http.HandlerFunc(s.getHello)))
	register("GET /api/v1/sync/bundle", s.authorize(http.HandlerFunc(s.getBundle)))
	register("PUT /api/v1/sync/bundle", s.authorize(http.HandlerFunc(s.putBundle)))
	register("POST /api/v1/sync/bundle", s.authorize(http.HandlerFunc(s.putBundle)))
	register("GET /api/v1/sync/backup", s.authorize(http.HandlerFunc(s.getBackup)))

	// Low-level CRDT Sync Protocol
	register("POST /api/v1/sync/events", s.authorize(http.HandlerFunc(s.push)))
	register("GET /api/v1/sync/events", s.authorize(http.HandlerFunc(s.pull)))
	register("GET /api/v1/sync", s.authorize(http.HandlerFunc(s.pull)))

	// Realtime SSE Synchronization Stream
	register("GET /api/v1/sync/stream", s.authorize(http.HandlerFunc(s.stream)))

	// High-level Profile State
	register("GET /api/v1/sync/state", s.authorize(http.HandlerFunc(s.getState)))
	register("GET /api/v1/sync/profile/{profileId}/state", s.authorize(http.HandlerFunc(s.getState)))

	// Watchlist
	register("GET /api/v1/sync/watchlist", s.authorize(http.HandlerFunc(s.getWatchlist)))
	register("POST /api/v1/sync/watchlist", s.authorize(http.HandlerFunc(s.postWatchlist)))
	register("DELETE /api/v1/sync/watchlist/{mediaId}", s.authorize(http.HandlerFunc(s.deleteWatchlist)))

	// Continue Watching & Progress
	register("GET /api/v1/sync/continue-watching", s.authorize(http.HandlerFunc(s.getContinueWatching)))
	register("POST /api/v1/sync/progress", s.authorize(http.HandlerFunc(s.postProgress)))
	register("DELETE /api/v1/sync/progress/{mediaId}", s.authorize(http.HandlerFunc(s.deleteProgress)))

	// Likes & Follows
	register("GET /api/v1/sync/likes", s.authorize(http.HandlerFunc(s.getLikes)))
	register("POST /api/v1/sync/likes", s.authorize(http.HandlerFunc(s.postLike)))
	register("DELETE /api/v1/sync/likes", s.authorize(http.HandlerFunc(s.deleteLike)))

	// Playlists & Playlist Items
	register("GET /api/v1/sync/playlists", s.authorize(http.HandlerFunc(s.getPlaylists)))
	register("POST /api/v1/sync/playlists", s.authorize(http.HandlerFunc(s.postPlaylist)))
	register("DELETE /api/v1/sync/playlists/{id}", s.authorize(http.HandlerFunc(s.deletePlaylist)))
	register("GET /api/v1/sync/playlists/{id}/items", s.authorize(http.HandlerFunc(s.getPlaylistItems)))
	register("POST /api/v1/sync/playlists/{id}/items", s.authorize(http.HandlerFunc(s.postPlaylistItem)))
	register("DELETE /api/v1/sync/playlists/{id}/items/{itemId}", s.authorize(http.HandlerFunc(s.deletePlaylistItem)))
}

func (s *Service) health(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "protocolVersion": ProtocolVersion})
}

// ---- Authentication & Profile Resolution ---------------------------------

type profileContextKey struct{}
type deviceContextKey struct{}

func (s *Service) authorize(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("X-Content-Type-Options", "nosniff")

		scope, admin, status := s.requestScope(r)
		if status != http.StatusOK {
			writeJSON(w, status, map[string]string{"error": http.StatusText(status)})
			return
		}
		profile, status := SelectProfile(r, scope.Profiles, admin)
		if status != http.StatusOK {
			writeJSON(w, status, map[string]string{"error": http.StatusText(status)})
			return
		}
		aliases, err := s.ProfileAliases(r.Context())
		if err != nil {
			writeJSON(w, 500, map[string]string{"error": "profile_lookup_failed"})
			return
		}
		if canonical, retired := aliases[profile]; retired {
			writeJSON(w, 409, map[string]string{"error": "retired_profile", "canonical_profile_id": canonical})
			return
		}
		ctx := context.WithValue(r.Context(), profileContextKey{}, profile)
		ctx = context.WithValue(ctx, deviceContextKey{}, scope.ID)
		next.ServeHTTP(w, r.WithContext(ctx))
	})
}

func (s *Service) requestScope(r *http.Request) (DeviceScope, bool, int) {
	if header := r.Header.Get("Authorization"); header != "" {
		scheme, token, ok := strings.Cut(header, " ")
		if !ok || !strings.EqualFold(scheme, "Bearer") || strings.TrimSpace(token) == "" {
			return DeviceScope{}, false, http.StatusUnauthorized
		}
		token = strings.TrimSpace(token)
		hash := sha256.Sum256([]byte(token))
		hashed := "sha256:" + hex.EncodeToString(hash[:])
		var scope DeviceScope
		for candidate, id := range s.cfgProvider().Tokens {
			want := token
			if strings.HasPrefix(candidate, "sha256:") {
				want = hashed
			}
			if id != "" && subtle.ConstantTimeCompare([]byte(candidate), []byte(want)) == 1 {
				scope = DeviceScope{ID: "token_device", Profiles: []string{id}}
				break
			}
		}
		if scope.ID == "" && s.deviceLookup != nil {
			if paired, ok := s.deviceLookup(token); ok {
				scope = paired
			}
		}
		if scope.ID == "" {
			return DeviceScope{}, false, http.StatusUnauthorized
		}
		if s.transportOK != nil && !s.transportOK(r) {
			return DeviceScope{}, false, http.StatusUpgradeRequired
		}
		return scope, false, http.StatusOK
	}
	site := r.Header.Get("Sec-Fetch-Site")
	if site != "cross-site" && s.adminLogged != nil && s.adminLogged(r) {
		return DeviceScope{ID: "admin_web", Profiles: []string{MainProfile}}, true, http.StatusOK
	}
	return DeviceScope{}, false, http.StatusUnauthorized
}

// SelectProfile resolves a request against profiles already granted by the server.
func SelectProfile(r *http.Request, allowed []string, admin bool) (string, int) {
	query := r.URL.Query()
	selectors := append([]string{r.PathValue("profileId")}, r.Header.Values("X-Profile-ID")...)
	selectors = append(selectors, query["profile_id"]...)
	selectors = append(selectors, query["profileId"]...)
	var selected string
	for _, value := range selectors {
		value = strings.TrimSpace(value)
		if value == "" {
			continue
		}
		value = canonicalProfile(value)
		if !profileIDPattern.MatchString(value) || selected != "" && selected != value {
			return "", http.StatusBadRequest
		}
		selected = value
	}
	if selected == "" && len(allowed) > 0 {
		selected = canonicalProfile(allowed[0])
	}
	if profileIDPattern.MatchString(selected) && (admin || AllowsProfile(allowed, selected)) {
		return selected, http.StatusOK
	}
	return "", http.StatusForbidden
}

var profileIDPattern = regexp.MustCompile("^[a-zA-Z0-9_-]{1,128}$")

func AllowsProfile(allowed []string, profile string) bool {
	id := canonicalProfile(profile)
	for _, grant := range allowed {
		if canonicalProfile(grant) == id {
			return true
		}
	}
	return false
}

func profileFrom(r *http.Request) string {
	p, _ := r.Context().Value(profileContextKey{}).(string)
	return p
}

func deviceFrom(r *http.Request) string {
	if d, ok := r.Context().Value(deviceContextKey{}).(string); ok && d != "" {
		return d
	}
	return "unknown_device"
}

// ---- CRDT Push & Pull Handlers -------------------------------------------

type pushRequest struct {
	ProtocolVersion int     `json:"protocolVersion"`
	Events          []Event `json:"events"`
}

func (s *Service) push(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	r.Body = http.MaxBytesReader(w, r.Body, 4<<20)
	decoder := json.NewDecoder(r.Body)
	decoder.UseNumber()
	var request pushRequest
	if err := decoder.Decode(&request); err != nil || len(request.Events) > 500 {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "invalid_request"})
		return
	}
	if err := decoder.Decode(&struct{}{}); err != io.EOF {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "invalid_request"})
		return
	}

	now := time.Now().UnixMilli()
	accepted := 0
	for _, raw := range request.Events {
		clean, ok := normalizeEvent(raw, now)
		if !ok {
			continue
		}
		added, err := s.store.Insert(r.Context(), profile, clean)
		if err != nil {
			writeJSON(w, http.StatusInternalServerError, map[string]any{"error": "storage_error"})
			return
		}
		if added {
			accepted++
			s.broadcast(profile, clean)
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
	profile := profileFrom(r)
	query := r.URL.Query()
	since, _ := strconv.ParseInt(query.Get("sinceMs"), 10, 64)
	if since == 0 {
		since, _ = strconv.ParseInt(query.Get("since"), 10, 64)
	}

	var cursor *Cursor
	if encoded := query.Get("cursor"); encoded != "" {
		var c cursorEnvelope
		if json.Unmarshal([]byte(encoded), &c) == nil {
			cursor = &Cursor{UpdatedAt: c.UpdatedAt, Counter: c.Counter, DeviceID: c.DeviceID, EventID: c.EventID}
		}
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

// ---- Real-time SSE Stream ------------------------------------------------

func (s *Service) stream(w http.ResponseWriter, r *http.Request) {
	flusher, ok := w.(http.Flusher)
	if !ok {
		http.Error(w, "Streaming unsupported", http.StatusInternalServerError)
		return
	}
	profile := profileFrom(r)
	ch := make(chan Event, 64)

	s.hubMu.Lock()
	s.hub[ch] = profile
	s.hubMu.Unlock()

	defer func() {
		s.hubMu.Lock()
		delete(s.hub, ch)
		s.hubMu.Unlock()
		close(ch)
	}()

	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-cache")
	w.Header().Set("Connection", "keep-alive")
	w.Header().Set("X-Accel-Buffering", "no")
	fmt.Fprintf(w, ": connected profile=%s\n\n", profile)
	flusher.Flush()

	ticker := time.NewTicker(25 * time.Second)
	defer ticker.Stop()

	for {
		select {
		case <-r.Context().Done():
			return
		case <-ticker.C:
			if active, ok := s.ProfileOf(r); !ok || active != profile {
				return
			}
			fmt.Fprintf(w, ": ping\n\n")
			flusher.Flush()
		case ev := <-ch:
			if active, ok := s.ProfileOf(r); !ok || active != profile {
				return
			}
			data, err := json.Marshal(ev)
			if err == nil {
				fmt.Fprintf(w, "event: sync\ndata: %s\n\n", string(data))
				flusher.Flush()
			}
		}
	}
}

// ---- High-Level Profile State Handlers ------------------------------------

func (s *Service) getState(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	state, err := s.store.GetProfileState(r.Context(), profile)
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]any{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, state)
}

// ---- Watchlist Handlers --------------------------------------------------

func (s *Service) getWatchlist(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	items, err := s.store.GetWatchlist(r.Context(), profile)
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]any{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"profile_id": profile, "watchlist": items, "count": len(items)})
}

type watchlistReq struct {
	MediaID   string `json:"media_id"`
	MediaType string `json:"media_type"`
	Title     string `json:"title"`
	PosterURL string `json:"poster_url"`
	Year      int    `json:"year"`
	Value     *bool  `json:"value"` // nil or true = add, false = remove
}

func (s *Service) postWatchlist(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	var in watchlistReq
	if err := json.NewDecoder(r.Body).Decode(&in); err != nil || in.MediaID == "" {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "media_id is required"})
		return
	}
	now := time.Now().UnixMilli()
	val := true
	if in.Value != nil {
		val = *in.Value
	}
	action := "set"
	if !val {
		action = "delete"
	}
	ev := Event{
		EventID:   fmt.Sprintf("wl_%d_%s", now, randHex(4)),
		DeviceID:  deviceFrom(r),
		Entity:    "watchlist",
		EntityID:  in.MediaID,
		Action:    action,
		UpdatedAt: now,
		Payload: map[string]any{
			"value":      val,
			"title":      in.Title,
			"poster_url": in.PosterURL,
			"media_type": in.MediaType,
			"year":       in.Year,
		},
	}
	_, _ = s.store.Insert(r.Context(), profile, ev)
	s.broadcast(profile, ev)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "media_id": in.MediaID, "in_watchlist": val})
}

func (s *Service) deleteWatchlist(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	mediaID := r.PathValue("mediaId")
	if mediaID == "" {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "mediaId required"})
		return
	}
	now := time.Now().UnixMilli()
	ev := Event{
		EventID:   fmt.Sprintf("wl_del_%d_%s", now, randHex(4)),
		DeviceID:  deviceFrom(r),
		Entity:    "watchlist",
		EntityID:  mediaID,
		Action:    "delete",
		UpdatedAt: now,
		Payload:   map[string]any{"value": false},
	}
	_, _ = s.store.Insert(r.Context(), profile, ev)
	s.broadcast(profile, ev)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "media_id": mediaID, "in_watchlist": false})
}

// ---- Progress & Continue Watching Handlers -------------------------------

func (s *Service) getContinueWatching(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	limit, _ := strconv.Atoi(r.URL.Query().Get("limit"))
	items, err := s.store.GetContinueWatching(r.Context(), profile, limit)
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]any{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"profile_id": profile, "continue_watching": items, "count": len(items)})
}

type progressReq struct {
	MediaID    string `json:"media_id"`
	MediaType  string `json:"media_type"`
	Title      string `json:"title"`
	Subtitle   string `json:"subtitle"`
	PosterURL  string `json:"poster_url"`
	PositionMS int64  `json:"position_ms"`
	DurationMS int64  `json:"duration_ms"`
	Status     string `json:"status"`
	Season     int    `json:"season"`
	Episode    int    `json:"episode"`
}

func (s *Service) postProgress(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	var in progressReq
	if err := json.NewDecoder(r.Body).Decode(&in); err != nil || in.MediaID == "" {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "media_id is required"})
		return
	}
	now := time.Now().UnixMilli()
	if in.Status == "" {
		in.Status = "WATCHING"
	}
	ev := Event{
		EventID:   fmt.Sprintf("prog_%d_%s", now, randHex(4)),
		DeviceID:  deviceFrom(r),
		Entity:    "media-progress",
		EntityID:  in.MediaID,
		Action:    "upsert",
		UpdatedAt: now,
		Payload: map[string]any{
			"media_id":    in.MediaID,
			"media_type":  in.MediaType,
			"title":       in.Title,
			"subtitle":    in.Subtitle,
			"poster_url":  in.PosterURL,
			"position_ms": in.PositionMS,
			"duration_ms": in.DurationMS,
			"status":      strings.ToUpper(in.Status),
			"season":      in.Season,
			"episode":     in.Episode,
		},
	}
	_, _ = s.store.Insert(r.Context(), profile, ev)
	s.broadcast(profile, ev)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "media_id": in.MediaID, "status": in.Status, "position_ms": in.PositionMS})
}

func (s *Service) deleteProgress(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	mediaID := r.PathValue("mediaId")
	if mediaID == "" {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "mediaId required"})
		return
	}
	now := time.Now().UnixMilli()
	ev := Event{
		EventID:   fmt.Sprintf("prog_del_%d_%s", now, randHex(4)),
		DeviceID:  deviceFrom(r),
		Entity:    "media-progress",
		EntityID:  mediaID,
		Action:    "delete",
		UpdatedAt: now,
		Payload:   map[string]any{},
	}
	_, _ = s.store.Insert(r.Context(), profile, ev)
	s.broadcast(profile, ev)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "media_id": mediaID})
}

// ---- Likes Handlers ------------------------------------------------------

func (s *Service) getLikes(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	etype := r.URL.Query().Get("type")
	items, err := s.store.GetLikes(r.Context(), profile, etype)
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]any{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"profile_id": profile, "type": etype, "likes": items, "count": len(items)})
}

type likeReq struct {
	EntityType string         `json:"entity_type"` // "track", "album", "artist", "media"
	EntityID   string         `json:"entity_id"`
	TargetID   string         `json:"target_id"`
	ID         string         `json:"id"`
	TargetType string         `json:"target_type"`
	Title      string         `json:"title"`
	Subtitle   string         `json:"subtitle"`
	ImageURL   string         `json:"image_url"`
	Cover      string         `json:"cover"`
	ArtworkURL string         `json:"artwork_url"`
	Artist     string         `json:"artist"`
	Album      string         `json:"album"`
	DurationMS int64          `json:"duration_ms"`
	Year       int            `json:"year"`
	Extra      map[string]any `json:"extra"`
}

func (s *Service) postLike(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	var in likeReq
	if err := json.NewDecoder(r.Body).Decode(&in); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "invalid json"})
		return
	}
	if in.EntityID == "" {
		if in.TargetID != "" {
			in.EntityID = in.TargetID
		} else if in.ID != "" {
			in.EntityID = in.ID
		}
	}
	if in.EntityID == "" {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "entity_id is required"})
		return
	}
	if in.EntityType == "" {
		if in.TargetType != "" {
			in.EntityType = in.TargetType
		} else {
			in.EntityType = "track"
		}
	}
	if in.ImageURL == "" {
		if in.Cover != "" {
			in.ImageURL = in.Cover
		} else if in.ArtworkURL != "" {
			in.ImageURL = in.ArtworkURL
		}
	}
	if in.Subtitle == "" && in.Artist != "" {
		in.Subtitle = in.Artist
	}
	now := time.Now().UnixMilli()

	entityName := "liked-" + in.EntityType
	if in.EntityType == "media" {
		entityName = "liked-media"
	}

	payload := map[string]any{
		"title":       in.Title,
		"subtitle":    in.Subtitle,
		"artist":      in.Artist,
		"album":       in.Album,
		"image_url":   in.ImageURL,
		"cover":       in.ImageURL,
		"duration_ms": in.DurationMS,
		"year":        in.Year,
		"value":       true,
	}
	for k, v := range in.Extra {
		payload[k] = v
	}

	ev := Event{
		EventID:   fmt.Sprintf("like_%d_%s", now, randHex(4)),
		DeviceID:  deviceFrom(r),
		Entity:    entityName,
		EntityID:  in.EntityID,
		Action:    "upsert",
		UpdatedAt: now,
		Payload:   payload,
	}
	_, _ = s.store.Insert(r.Context(), profile, ev)
	s.broadcast(profile, ev)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "entity_type": in.EntityType, "entity_id": in.EntityID, "liked": true})
}

func (s *Service) deleteLike(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	var in likeReq
	if err := json.NewDecoder(r.Body).Decode(&in); err != nil || in.EntityID == "" {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "entity_id is required"})
		return
	}
	if in.EntityType == "" {
		in.EntityType = "track"
	}
	now := time.Now().UnixMilli()
	entityName := "liked-" + in.EntityType
	if in.EntityType == "media" {
		entityName = "liked-media"
	}
	ev := Event{
		EventID:   fmt.Sprintf("unlike_%d_%s", now, randHex(4)),
		DeviceID:  deviceFrom(r),
		Entity:    entityName,
		EntityID:  in.EntityID,
		Action:    "delete",
		UpdatedAt: now,
		Payload:   map[string]any{"value": false},
	}
	_, _ = s.store.Insert(r.Context(), profile, ev)
	s.broadcast(profile, ev)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "entity_type": in.EntityType, "entity_id": in.EntityID, "liked": false})
}

// ---- Playlists Handlers --------------------------------------------------

func (s *Service) getPlaylists(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	lists, err := s.store.GetPlaylists(r.Context(), profile)
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]any{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"profile_id": profile, "playlists": lists, "count": len(lists)})
}

type playlistReq struct {
	PlaylistID  string `json:"playlist_id"`
	ID          string `json:"id"`
	Name        string `json:"name"`
	Title       string `json:"title"`
	Description string `json:"description"`
	Kind        string `json:"kind"` // "music", "video", "mixed"
	Category    string `json:"category"`
	Icon        string `json:"icon"`
	Color       string `json:"color"`
	CoverURL    string `json:"cover_url"`
	SortOrder   int    `json:"sort_order"`
}

func (s *Service) postPlaylist(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	var in playlistReq
	if err := json.NewDecoder(r.Body).Decode(&in); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "invalid json"})
		return
	}
	if in.Name == "" && in.Title != "" {
		in.Name = in.Title
	}
	if in.Name == "" {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "playlist name is required"})
		return
	}
	if in.PlaylistID == "" && in.ID != "" {
		in.PlaylistID = in.ID
	}
	now := time.Now().UnixMilli()
	if in.PlaylistID == "" {
		in.PlaylistID = fmt.Sprintf("pl_%d_%s", now, randHex(4))
	}
	if in.Kind == "" {
		if in.Category != "" {
			in.Kind = in.Category
		} else {
			in.Kind = "music"
		}
	}
	ev := Event{
		EventID:   fmt.Sprintf("pl_ev_%d_%s", now, randHex(4)),
		DeviceID:  deviceFrom(r),
		Entity:    "playlist",
		EntityID:  in.PlaylistID,
		Action:    "upsert",
		UpdatedAt: now,
		Payload: map[string]any{
			"name":        in.Name,
			"title":       in.Name,
			"description": in.Description,
			"kind":        in.Kind,
			"icon":        in.Icon,
			"color":       in.Color,
			"cover_url":   in.CoverURL,
			"order":       in.SortOrder,
		},
	}
	_, _ = s.store.Insert(r.Context(), profile, ev)
	s.broadcast(profile, ev)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "playlist_id": in.PlaylistID, "name": in.Name})
}

func (s *Service) deletePlaylist(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	plID := r.PathValue("id")
	if plID == "" {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "playlist id is required"})
		return
	}
	now := time.Now().UnixMilli()
	ev := Event{
		EventID:   fmt.Sprintf("pl_del_%d_%s", now, randHex(4)),
		DeviceID:  deviceFrom(r),
		Entity:    "playlist",
		EntityID:  plID,
		Action:    "delete",
		UpdatedAt: now,
		Payload:   map[string]any{},
	}
	_, _ = s.store.Insert(r.Context(), profile, ev)
	s.broadcast(profile, ev)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "playlist_id": plID})
}

func (s *Service) getPlaylistItems(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	plID := r.PathValue("id")
	items, err := s.store.GetPlaylistItems(r.Context(), profile, plID)
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]any{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"profile_id": profile, "playlist_id": plID, "items": items, "count": len(items)})
}

type playlistItemReq struct {
	ItemID     string `json:"item_id"`
	MediaID    string `json:"media_id"`
	ID         string `json:"id"`
	Title      string `json:"title"`
	Subtitle   string `json:"subtitle"`
	Artist     string `json:"artist"`
	Album      string `json:"album"`
	ImageURL   string `json:"image_url"`
	Cover      string `json:"cover"`
	DurationMS int64  `json:"duration_ms"`
	SortOrder  int    `json:"sort_order"`
}

func (s *Service) postPlaylistItem(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	plID := r.PathValue("id")
	var in playlistItemReq
	if err := json.NewDecoder(r.Body).Decode(&in); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "invalid json"})
		return
	}
	if in.MediaID == "" {
		if in.ItemID != "" {
			in.MediaID = in.ItemID
		} else if in.ID != "" {
			in.MediaID = in.ID
		}
	}
	if in.MediaID == "" {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "media_id is required"})
		return
	}
	if in.Subtitle == "" && in.Artist != "" {
		in.Subtitle = in.Artist
	}
	if in.ImageURL == "" && in.Cover != "" {
		in.ImageURL = in.Cover
	}
	now := time.Now().UnixMilli()
	if in.ItemID == "" {
		in.ItemID = fmt.Sprintf("it_%d_%s", now, randHex(4))
	}
	if in.Title == "" {
		in.Title = in.MediaID
	}
	entityID := fmt.Sprintf("%s:item:%s", plID, in.ItemID)
	ev := Event{
		EventID:   fmt.Sprintf("item_ev_%d_%s", now, randHex(4)),
		DeviceID:  deviceFrom(r),
		Entity:    "playlist-item",
		EntityID:  entityID,
		Action:    "upsert",
		UpdatedAt: now,
		Payload: map[string]any{
			"media_id":    in.MediaID,
			"title":       in.Title,
			"subtitle":    in.Subtitle,
			"album":       in.Album,
			"image_url":   in.ImageURL,
			"duration_ms": in.DurationMS,
			"order":       in.SortOrder,
		},
	}
	_, _ = s.store.Insert(r.Context(), profile, ev)
	s.broadcast(profile, ev)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "playlist_id": plID, "item_id": in.ItemID, "media_id": in.MediaID})
}

func (s *Service) deletePlaylistItem(w http.ResponseWriter, r *http.Request) {
	profile := profileFrom(r)
	plID := r.PathValue("id")
	itemID := r.PathValue("itemId")
	entityID := fmt.Sprintf("%s:item:%s", plID, itemID)
	now := time.Now().UnixMilli()
	ev := Event{
		EventID:   fmt.Sprintf("item_del_%d_%s", now, randHex(4)),
		DeviceID:  deviceFrom(r),
		Entity:    "playlist-item",
		EntityID:  entityID,
		Action:    "delete",
		UpdatedAt: now,
		Payload:   map[string]any{},
	}
	_, _ = s.store.Insert(r.Context(), profile, ev)
	s.broadcast(profile, ev)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "playlist_id": plID, "item_id": itemID})
}

// ---- Event Normalizer ----------------------------------------------------

var validSafeID = regexp.MustCompile(`^[A-Za-z0-9._:/-]{1,250}$`)

func normalizeEvent(e Event, now int64) (Event, bool) {
	if !validSafeID.MatchString(e.EventID) || e.EventID == "" {
		e.EventID = fmt.Sprintf("ev_%d_%s", now, randHex(4))
	}
	if e.DeviceID == "" {
		e.DeviceID = "client"
	}
	if e.UpdatedAt <= 0 {
		e.UpdatedAt = now
	}
	if e.Payload == nil {
		e.Payload = map[string]any{}
	}
	if e.Action == "" {
		e.Action = "upsert"
	}
	e.Action = strings.ToLower(e.Action)
	e.Entity = strings.ToLower(e.Entity)

	// Normalize entity synonyms
	switch e.Entity {
	case "progress":
		e.Entity = "media-progress"
	case "liked-song":
		e.Entity = "liked-track"
	case "custom-list":
		e.Entity = "playlist"
	case "custom-list-item":
		e.Entity = "playlist-item"
	case "preference":
		e.Entity = "profile-pref"
	}

	return e, true
}

func writeJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}

func randHex(n int) string {
	b := make([]byte, (n+1)/2)
	_, _ = io.ReadFull(crand.Reader, b)
	return hex.EncodeToString(b)[:n]
}

// Subscribe hands out the sync events for profile as they are stored (AuraConnect's event stream). Call cancel
// when done; the channel is closed then.
func (s *Service) Subscribe(profile string) (<-chan Event, func()) {
	ch := make(chan Event, 64)
	s.hubMu.Lock()
	s.hub[ch] = profile
	s.hubMu.Unlock()
	var once sync.Once
	return ch, func() {
		once.Do(func() {
			s.hubMu.Lock()
			delete(s.hub, ch)
			s.hubMu.Unlock()
			close(ch)
		})
	}
}

// ProfileOf resolves the scope for an existing subscription.
func (s *Service) ProfileOf(r *http.Request) (string, bool) {
	return s.AuthorizeProfile(discard{}, r)
}

// AuthorizeProfile shares AuraSync authorization with other profile-owned resources.
func (s *Service) AuthorizeProfile(w http.ResponseWriter, r *http.Request) (profile string, ok bool) {
	s.authorize(http.HandlerFunc(func(_ http.ResponseWriter, r *http.Request) {
		profile, ok = profileFrom(r), true
	})).ServeHTTP(w, r)
	return profile, ok
}

// discard is a ResponseWriter that drops what it is given (ProfileOf only needs the outcome).
type discard struct{}

func (discard) Header() http.Header         { return http.Header{} }
func (discard) Write(b []byte) (int, error) { return len(b), nil }
func (discard) WriteHeader(int)             {}
