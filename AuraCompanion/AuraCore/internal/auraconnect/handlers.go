package auraconnect

import (
	"encoding/json"
	"fmt"
	"net/http"
	"time"
)

// RegisterRoutes registers AuraCore's single unified AuraConnect API surface:
//   - GET  /api/auraconnect/hello
//   - GET  /api/auraconnect/snapshot
//   - POST /api/auraconnect/snapshot
//   - POST /api/auraconnect/dispatch
//   - GET  /api/auraconnect/stream
func (h *Hub) RegisterRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /api/auraconnect/hello", h.guard(h.handleHello))
	mux.HandleFunc("GET /api/auraconnect/snapshot", h.guard(h.handleGetSnapshot))
	mux.HandleFunc("POST /api/auraconnect/snapshot", h.guard(h.handlePushSnapshot))
	mux.HandleFunc("POST /api/auraconnect/dispatch", h.guard(h.handleDispatch))
	mux.HandleFunc("GET /api/auraconnect/stream", h.guard(h.handleStream))
}

func (h *Hub) guard(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("X-Content-Type-Options", "nosniff")
		if h.authorizer != nil && !h.authorizer(w, r) {
			return
		}
		next(w, r)
	}
}

// Hello is the read-only AuraConnect description shared by authenticated transports.
type Hello struct {
	Protocol        string   `json:"protocol"`
	Role            string   `json:"role"`
	ActiveProfileID string   `json:"activeProfileId"`
	SnapshotAt      int64    `json:"snapshotAt"`
	Capabilities    []string `json:"capabilities"`
}

func (h *Hub) Hello() (Hello, error) {
	snap, err := h.store.GetSnapshot()
	if err != nil {
		return Hello{}, err
	}
	return Hello{
		Protocol:        "AuraConnect/1.0",
		Role:            "core",
		ActiveProfileID: snap.Core.ActiveProfileID,
		SnapshotAt:      snap.CreatedAt,
		Capabilities:    []string{"sync", "play", "remote", "backup", "music", "media", "home", "sports"},
	}, nil
}

func (h *Hub) handleHello(w http.ResponseWriter, r *http.Request) {
	hello, err := h.Hello()
	if err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(hello)
}

func (h *Hub) handleGetSnapshot(w http.ResponseWriter, r *http.Request) {
	scope, guarded, allowed := currentDeviceScope(r)
	if !allowed {
		http.Error(w, "Profile access denied", http.StatusForbidden)
		return
	}
	snap, err := h.store.GetSnapshot()
	if err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	if guarded {
		view := scope.snapshot(snap)
		snap = &view
	}
	_ = json.NewEncoder(w).Encode(snap)
}

func (h *Hub) handlePushSnapshot(w http.ResponseWriter, r *http.Request) {
	var incoming AuraSnapshot
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4<<20)).Decode(&incoming); err != nil {
		http.Error(w, "ugyldig snapshot JSON", http.StatusBadRequest)
		return
	}

	scope, guarded, allowed := currentDeviceScope(r)
	if !allowed || guarded && !scope.incoming(&incoming) {
		http.Error(w, "Snapshot access denied", http.StatusForbidden)
		return
	}
	merged, err := h.store.mergeAndSave(incoming, !guarded)
	if err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}

	payload, _ := json.Marshal(merged)
	h.Broadcast(Envelope{
		ID:        merged.SnapshotID,
		Timestamp: merged.CreatedAt,
		SenderID:  incoming.SourceDeviceID,
		TargetID:  "broadcast",
		Module:    "sync",
		Action:    "snapshotUpdated",
		Payload:   payload,
	})

	w.Header().Set("Content-Type", "application/json")
	if guarded {
		view := scope.snapshot(merged)
		merged = &view
	}
	_ = json.NewEncoder(w).Encode(merged)
}

// handleDispatch routes module envelopes (AuraPlay cast, AuraRemote D-pad, AuraHome scene triggers, etc.).
func (h *Hub) handleDispatch(w http.ResponseWriter, r *http.Request) {
	var env Envelope
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 2<<20)).Decode(&env); err != nil {
		http.Error(w, "ugyldig envelope", http.StatusBadRequest)
		return
	}
	scope, guarded, allowed := currentDeviceScope(r)
	if !allowed || guarded && !scope.authorizeEvent(&env) {
		http.Error(w, "Event access denied", http.StatusForbidden)
		return
	}

	if !guarded && (env.Module == "media" && (env.Action == "progress" || env.Action == "watchlist") || env.Module == "sync" && env.Action == "like") {
		if resolve, exists := r.Context().Value(profileEventScopeKey{}).(func() (DeviceScope, bool)); exists {
			profileScope, valid := resolve()
			if !valid || len(profileScope.Profiles) == 0 || !profileScope.authorizeEvent(&env) {
				http.Error(w, "Profile access denied", http.StatusForbidden)
				return
			}
		}
	}
	if env.Timestamp == 0 {
		env.Timestamp = time.Now().UnixMilli()
	}
	if env.ID == "" {
		env.ID = fmt.Sprintf("env_%d", env.Timestamp)
	}
	if err := h.store.ApplyProfileEvent(env); err != nil {
		http.Error(w, "Could not save profile event", http.StatusBadRequest)
		return
	}
	h.Broadcast(env)
	w.WriteHeader(http.StatusAccepted)
}

func (h *Hub) handleStream(w http.ResponseWriter, r *http.Request) {
	deviceID := r.URL.Query().Get("deviceId")
	scope, guarded, allowed := currentDeviceScope(r)
	if !allowed || guarded && deviceID != scope.ID {
		http.Error(w, "Stream access denied", http.StatusForbidden)
		return
	}
	if deviceID == "" {
		http.Error(w, "mangler deviceId", http.StatusBadRequest)
		return
	}

	flusher, ok := w.(http.Flusher)
	if !ok {
		http.Error(w, "streaming ikke støttet", http.StatusInternalServerError)
		return
	}

	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-cache")
	w.Header().Set("Connection", "keep-alive")
	flusher.Flush()

	ch, unsubscribe := h.subscribe(deviceID, guarded)
	defer unsubscribe()

	ticker := time.NewTicker(20 * time.Second)
	defer ticker.Stop()

	for {
		select {
		case <-r.Context().Done():
			return
		case env := <-ch:
			if guarded {
				scope, _, ok := currentDeviceScope(r)
				if !ok {
					return
				}
				if env.guardedProfile != "" {
					if !AllowsProfile(scope.Profiles, env.guardedProfile) {
						continue
					}
				} else {
					if env.Module != "sync" || env.Action != "snapshotUpdated" {
						continue
					}
					snapshot, err := h.store.GetSnapshot()
					if err != nil {
						return
					}
					payload, err := json.Marshal(scope.snapshot(snapshot))
					if err != nil {
						return
					}
					env = Envelope{ID: snapshot.SnapshotID, Timestamp: snapshot.CreatedAt, Module: "sync", Action: "snapshotUpdated", Payload: payload}
				}
			}
			data, _ := json.Marshal(env)
			fmt.Fprintf(w, "data: %s\n\n", data)
			flusher.Flush()
		case <-ticker.C:
			fmt.Fprintf(w, ": ping\n\n")
			flusher.Flush()
		}
	}
}
