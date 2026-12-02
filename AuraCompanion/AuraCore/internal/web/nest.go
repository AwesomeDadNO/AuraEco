package web

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/core"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"
)

// Google Nest: setup (admin), account linking with OAuth, live view and event images (admin or a
// paired device with remote rights, such as AuraBox).

func (s *Server) registerNestRoutes(mux *http.ServeMux) {
	mux.Handle("PUT /api/v1/home/nest/config", s.requireAdmin(s.putNestConfig))
	mux.Handle("GET /api/v1/home/nest/link", s.requireAdmin(s.nestLink))
	// No login check here: the admin session cookie is SameSite=Strict and is not sent on Google's redirect.
	// The single-use state value, only ever handed to the logged-in admin, ties the callback to that admin.
	mux.HandleFunc("GET /api/v1/home/nest/callback", s.nestCallback)
	mux.Handle("DELETE /api/v1/home/nest", s.requireAdmin(s.nestUnlink))
	mux.Handle("POST /api/v1/home/nest/stream", s.requireAdminOrRemote(s.nestStream))
	mux.Handle("GET /api/v1/home/nest/event-image", s.requireAdminOrRemote(s.nestEventImage))
	mux.Handle("GET /api/v1/home/events", s.requireAdminOrRemote(s.homeEventStream))
}

// nestStates remembers OAuth state values for ten minutes so the callback can be matched to its request.
type nestStates struct {
	mu   sync.Mutex
	seen map[string]time.Time
}

func (n *nestStates) issue() string {
	b := make([]byte, 16)
	_, _ = rand.Read(b)
	st := hex.EncodeToString(b)
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.seen == nil {
		n.seen = map[string]time.Time{}
	}
	for k, t := range n.seen {
		if time.Since(t) > 10*time.Minute {
			delete(n.seen, k)
		}
	}
	n.seen[st] = time.Now()
	return st
}

func (n *nestStates) take(st string) bool {
	n.mu.Lock()
	defer n.mu.Unlock()
	t, ok := n.seen[st]
	delete(n.seen, st)
	return ok && time.Since(t) <= 10*time.Minute
}

// nestRedirectURI is the address Google sends the owner back to. It must be registered in the OAuth
// client, and Google only accepts plain http for localhost, so linking is done on the server itself.
func nestRedirectURI(r *http.Request) string {
	scheme := "http"
	if r.TLS != nil {
		scheme = "https"
	}
	return scheme + "://" + r.Host + "/api/v1/home/nest/callback"
}

func (s *Server) putNestConfig(w http.ResponseWriter, r *http.Request) {
	var in struct {
		ProjectID    *string `json:"project_id"`
		ClientID     *string `json:"client_id"`
		ClientSecret string  `json:"client_secret"` // empty keeps the saved secret
		Subscription *string `json:"subscription"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	next := s.store.Get().SmartHome.Nest
	if in.ProjectID != nil {
		next.ProjectID = strings.TrimSpace(*in.ProjectID)
	}
	if in.ClientID != nil {
		next.ClientID = strings.TrimSpace(*in.ClientID)
	}
	if v := strings.TrimSpace(in.ClientSecret); v != "" {
		next.ClientSecret = v
	}
	if in.Subscription != nil {
		next.Subscription = strings.TrimSpace(*in.Subscription)
	}
	if err := home.ValidNestSettings(next.ProjectID, next.Subscription); err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	if _, err := s.store.Update(func(c *config.Config) error { c.SmartHome.Nest = next; return nil }); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, s.homeSnapshot(r.Context()))
}

// nestLink sends the owner to Google to allow AuraCore access to their Nest devices.
func (s *Server) nestLink(w http.ResponseWriter, r *http.Request) {
	link, err := home.NestAuthLink(s.store.Get().SmartHome.Nest, nestRedirectURI(r), s.nest.issue())
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	http.Redirect(w, r, link, http.StatusFound)
}

// nestCallback is where Google sends the owner back with a code, which is traded for a refresh token.
func (s *Server) nestCallback(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	back := func(result string) { http.Redirect(w, r, "/?nest="+result+"#integrations", http.StatusFound) }
	if !s.nest.take(q.Get("state")) {
		back("expired")
		return
	}
	if q.Get("error") != "" || q.Get("code") == "" {
		back("denied")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	refresh, err := s.home.NestExchange(ctx, s.store.Get().SmartHome.Nest, q.Get("code"), nestRedirectURI(r))
	if err != nil {
		s.home.Logf("Nest: linking failed: %v", err)
		back("failed")
		return
	}
	if _, err := s.store.Update(func(c *config.Config) error { c.SmartHome.Nest.RefreshToken = refresh; return nil }); err != nil {
		back("failed")
		return
	}
	back("linked")
}

func (s *Server) nestUnlink(w http.ResponseWriter, r *http.Request) {
	if _, err := s.store.Update(func(c *config.Config) error { c.SmartHome.Nest.RefreshToken = ""; return nil }); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, s.homeSnapshot(r.Context()))
}

// nestStream starts, extends or stops a WebRTC live view of a Nest camera or doorbell.
func (s *Server) nestStream(w http.ResponseWriter, r *http.Request) {
	var in struct {
		ID      string `json:"id"`
		Action  string `json:"action"` // start (default), extend, stop
		Offer   string `json:"offer"`
		Session string `json:"session"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	var out any
	var err error
	switch in.Action {
	case "", "start":
		out, err = s.home.NestStartStream(ctx, in.ID, in.Offer)
	case "extend":
		var until time.Time
		until, err = s.home.NestExtendStream(ctx, in.ID, in.Session)
		out = map[string]any{"expires_at": until}
	case "stop":
		err = s.home.NestStopStream(ctx, in.ID, in.Session)
		out = map[string]any{"ok": true}
	default:
		writeErr(w, http.StatusBadRequest, "Unknown action.")
		return
	}
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, out)
}

func (s *Server) nestEventImage(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	data, ctype, err := s.home.NestEventImage(ctx, r.URL.Query().Get("device"), r.URL.Query().Get("event"))
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	if !strings.HasPrefix(ctype, "image/") {
		ctype = "image/jpeg"
	}
	w.Header().Set("Content-Type", ctype)
	w.Header().Set("Cache-Control", "private, max-age=3600")
	w.Write(data)
}

// startNestEvents pulls Nest events for the life of the process and passes doorbell presses and
// camera events on to every Aura device listening on the remote stream (AuraBox shows them on the TV).
func (s *Server) startNestEvents() {
	go s.home.RunNestEvents(context.Background(), func(e home.HomeEvent) {
		if payload, err := json.Marshal(map[string]any{"type": "HOME_EVENT", "event": e}); err == nil {
			s.remoteHub.Broadcast(payload)
		}
		s.home.Logf("Nest: %s – %s", e.DeviceName, e.Kind)
		s.emit(core.Event{Source: "nest", Kind: "home." + e.Kind, Subject: e.Device, At: e.Time,
			Data: map[string]any{"device_name": e.DeviceName}})
	})
}

// homeEventStream sends home events (doorbell, person, motion, sound) as server-sent events, with a
// comment line every 10 seconds so clients with short read timeouts stay connected.
func (s *Server) homeEventStream(w http.ResponseWriter, r *http.Request) {
	flusher, ok := w.(http.Flusher)
	if !ok {
		writeErr(w, http.StatusInternalServerError, "Streaming unsupported")
		return
	}
	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-store")
	events, stop := s.home.SubscribeEvents()
	defer stop()
	w.Write([]byte(": connected\n\n"))
	flusher.Flush()
	ping := time.NewTicker(10 * time.Second)
	defer ping.Stop()
	for {
		select {
		case <-r.Context().Done():
			return
		case <-ping.C:
			w.Write([]byte(": ping\n\n"))
		case e := <-events:
			data, _ := json.Marshal(map[string]any{"type": "HOME_EVENT", "event": e})
			w.Write([]byte("data: "))
			w.Write(data)
			w.Write([]byte("\n\n"))
		}
		flusher.Flush()
	}
}
