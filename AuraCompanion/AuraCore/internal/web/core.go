package web

import (
	"context"
	"encoding/json"
	"fmt"
	"log"
	"net/http"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/core"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/remote"
)

// startCore sets up the kernel: the event log, the home model and the module interface. What AuraCore already
// does (smart home, playback, pairing, security) is reported to the log alongside its own handling, so the log
// starts filling before the modules move behind the interface.
func (s *Server) startCore() {
	if s.db == nil {
		return
	}
	events, err := core.NewLog(s.db.SQL(), 0)
	if err != nil {
		log.Printf("Event log is not available: %v", err)
		return
	}
	model, err := core.NewHome(s.db.SQL(), events)
	if err != nil {
		log.Printf("Home model is not available: %v", err)
		return
	}
	s.kernel = core.NewKernel(events, model, filepath.Dir(s.store.Path()), s.moduleGate, s.store)
	for _, m := range []core.Module{homeModule{s}, mediaModule{s}, energyModule{s}, dnsModule{s}} {
		if err := s.kernel.Add(m); err != nil {
			log.Printf("Module %s: %v", m.Name(), err)
		}
	}
	if v := s.guardVault(); v != nil {
		if err := events.Encrypt(v); err != nil {
			log.Printf("Event log: could not encrypt the stored events: %v", err)
		}
	}
	s.guard.OnEvent(func(kind, from, detail string) {
		if worker := s.jarvis.Load(); worker != nil {
			worker.Observe(kind, from, detail)
		}
		s.emit(core.Event{Source: "guard", Kind: "guard." + kind, Data: map[string]any{"from": from, "detail": detail}})
	})
	go s.watchHome(context.Background())
	s.kernel.Start(context.Background())
}

// emit writes an event to the log (nothing happens before the core is up, or in tests without it).
func (s *Server) emit(e core.Event) {
	if s.kernel == nil {
		return
	}
	if _, err := s.kernel.Events.Emit(e); err != nil {
		log.Printf("Event log: %s: %v", e.Kind, err)
	}
}

// moduleGate is the access check every module route goes through: the same login, device token and
// encrypted-connection rules as AuraCore's own routes.
func (s *Server) moduleGate(a core.Access, fn http.HandlerFunc) http.Handler {
	asDevice := func(w http.ResponseWriter, r *http.Request) {
		dev := deviceFrom(r)
		fn(w, r.WithContext(core.WithWho(r.Context(), core.Who{DeviceID: dev.ID, DeviceName: dev.Name, DeviceType: dev.Type})))
	}
	asAdmin := func(w http.ResponseWriter, r *http.Request) {
		fn(w, r.WithContext(core.WithWho(r.Context(), core.Who{Admin: true})))
	}
	switch a {
	case core.Public:
		return fn
	case core.Admin:
		return s.requireAdmin(asAdmin)
	case core.Device:
		return s.requireDevice(asDevice)
	case core.AdminOrRemote:
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if _, ok := s.loggedIn(r); ok {
				asAdmin(w, r)
				return
			}
			dev, ok := s.devices.AuthenticateToken(auth.BearerToken(r))
			if !ok || !dev.CanRemote {
				writeErr(w, http.StatusUnauthorized, "Log in first.")
				return
			}
			if !s.deviceTransportOK(w, r, dev) {
				return
			}
			fn(w, r.WithContext(core.WithWho(r.Context(), core.Who{DeviceID: dev.ID, DeviceName: dev.Name, DeviceType: dev.Type})))
		})
	default:
		device := s.requireDevice(asDevice)
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if _, ok := s.loggedIn(r); ok {
				asAdmin(w, r)
				return
			}
			device.ServeHTTP(w, r)
		})
	}
}

func (s *Server) registerCoreRoutes(mux *http.ServeMux) {
	mux.Handle("GET /api/v1/eventlog", s.requireAdmin(s.getEvents))
	mux.Handle("DELETE /api/v1/eventlog", s.requireAdmin(s.clearEvents))
	mux.Handle("GET /api/v1/eventlog/stream", s.requireAdmin(s.eventStream))
	mux.Handle("GET /api/v1/model", s.requireAdmin(s.getModel))
	mux.Handle("GET /api/v1/modules", s.requireAdmin(s.getModules))
	mux.Handle("PUT /api/v1/modules/{id}", s.requireAdmin(s.putModule))
	if s.kernel != nil {
		s.kernel.Mount(mux)
		return
	}
	s.mountMediaAlone(mux)
}

var eventKindFilter = regexp.MustCompile(`^[a-z][a-z0-9_]*(\.[a-z0-9_]*)*$`)

// getEvents: ?after=<id> (catch up, oldest first) or the newest first; kinds=home.,media.play; subject; since
// and until (RFC 3339); limit (at most 1000).
func (s *Server) getEvents(w http.ResponseWriter, r *http.Request) {
	if s.kernel == nil {
		writeErr(w, http.StatusServiceUnavailable, "The event log is not available.")
		return
	}
	q := r.URL.Query()
	f := core.Filter{Subject: q.Get("subject")}
	f.AfterID, _ = strconv.ParseInt(q.Get("after"), 10, 64)
	f.Limit, _ = strconv.Atoi(q.Get("limit"))
	for _, k := range strings.Split(q.Get("kinds"), ",") {
		if k = strings.TrimSpace(k); k != "" {
			if !eventKindFilter.MatchString(k) {
				writeErr(w, http.StatusBadRequest, "Unknown event kind.")
				return
			}
			f.Kinds = append(f.Kinds, k)
		}
	}
	for name, dst := range map[string]*time.Time{"since": &f.Since, "until": &f.Until} {
		if v := q.Get(name); v != "" {
			t, err := time.Parse(time.RFC3339, v)
			if err != nil {
				writeErr(w, http.StatusBadRequest, "Times must be RFC 3339, like 2026-12-02T18:00:00Z.")
				return
			}
			*dst = t
		}
	}
	list, err := s.kernel.Events.Query(r.Context(), f)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Could not read the event log.")
		return
	}
	n, _ := s.kernel.Events.Count()
	writeJSON(w, http.StatusOK, map[string]any{"events": list, "total": n})
}

// clearEvents forgets everything the log has collected.
func (s *Server) clearEvents(w http.ResponseWriter, r *http.Request) {
	if s.kernel == nil {
		writeErr(w, http.StatusServiceUnavailable, "The event log is not available.")
		return
	}
	if err := s.kernel.Events.Clear(); err != nil {
		writeErr(w, http.StatusInternalServerError, "Could not clear the event log.")
		return
	}
	log.Printf("Event log cleared by the admin")
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

// eventStream sends new events as server-sent events, with a comment every 10 seconds to keep the line open.
func (s *Server) eventStream(w http.ResponseWriter, r *http.Request) {
	flusher, ok := w.(http.Flusher)
	if !ok || s.kernel == nil {
		writeErr(w, http.StatusInternalServerError, "Streaming unsupported")
		return
	}
	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-store")
	live, stop := s.kernel.Events.Subscribe()
	defer stop()
	tick := time.NewTicker(10 * time.Second)
	defer tick.Stop()
	fmt.Fprint(w, ": aura events\n\n")
	flusher.Flush()
	for {
		select {
		case <-r.Context().Done():
			return
		case <-tick.C:
			fmt.Fprint(w, ": keep-alive\n\n")
		case e, open := <-live:
			if !open {
				return
			}
			b, _ := json.Marshal(e)
			fmt.Fprintf(w, "id: %d\ndata: %s\n\n", e.ID, b)
		}
		flusher.Flush()
	}
}

func (s *Server) getModel(w http.ResponseWriter, r *http.Request) {
	if s.kernel == nil {
		writeErr(w, http.StatusServiceUnavailable, "The home model is not available.")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"rooms": s.kernel.Home.Rooms(), "things": s.kernel.Home.Things()})
}

func (s *Server) getModules(w http.ResponseWriter, r *http.Request) {
	if s.kernel == nil {
		writeJSON(w, http.StatusOK, map[string]any{"modules": []core.ModuleInfo{}})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"modules": s.kernel.Modules()})
}

func (s *Server) putModule(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Enabled bool `json:"enabled"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if s.kernel == nil {
		writeErr(w, http.StatusServiceUnavailable, "Modules are not available.")
		return
	}
	if err := s.kernel.SetEnabled(r.PathValue("id"), in.Enabled); err != nil {
		writeErr(w, http.StatusNotFound, err.Error())
		return
	}
	s.emit(core.Event{Source: "core", Kind: "core.module", Subject: r.PathValue("id"), Data: map[string]any{"enabled": in.Enabled}})
	writeJSON(w, http.StatusOK, map[string]any{"modules": s.kernel.Modules()})
}

// ---- Feeding the home model ----------------------------------------------------------------------------------

// homeSnapshot reads the smart home (as the handlers always did) and reports it to the home model on the way.
func (s *Server) homeSnapshot(ctx context.Context) home.Snapshot {
	snap := s.home.Snapshot(ctx)
	s.reportHome(snap)
	return snap
}

var homeReported struct {
	sync.Mutex
	at time.Time
}

// watchHome keeps the model current when nobody has the home page open: a look once a minute, skipped when
// a page or app just did it.
func (s *Server) watchHome(ctx context.Context) {
	tick := time.NewTicker(time.Minute)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
		}
		if !s.kernel.Enabled("home") {
			continue
		}
		homeReported.Lock()
		recent := time.Since(homeReported.at) < 50*time.Second
		homeReported.Unlock()
		if recent {
			continue
		}
		sctx, cancel := context.WithTimeout(ctx, 30*time.Second)
		s.homeSnapshot(sctx)
		cancel()
	}
}

// reportHome turns a smart-home snapshot into the core's things, one report per integration.
func (s *Server) reportHome(snap home.Snapshot) {
	if s.kernel == nil {
		return
	}
	homeReported.Lock()
	homeReported.at = time.Now()
	homeReported.Unlock()
	bySource := map[string][]core.Thing{}
	for _, d := range snap.Devices {
		if d.Custom || d.Kind == "scene" || d.Kind == "script" {
			continue // actions, not things in the home
		}
		src := "homeassistant"
		if i := strings.IndexByte(d.ID, ':'); i > 0 {
			src = d.ID[:i]
		}
		bySource[src] = append(bySource[src], core.Thing{ID: d.ID, Name: d.Name, Kind: d.Kind, Room: d.Room,
			On: d.On, Available: d.Available, State: d.State, Value: d.Value, Unit: d.Unit})
	}
	// An integration that reports nothing now (switched off, or not answering) still gets a report, so its
	// devices turn unavailable and, after a day, leave the model.
	for _, t := range s.kernel.Home.Things() {
		if _, ok := bySource[t.Source]; !ok {
			bySource[t.Source] = nil
		}
	}
	for src, things := range bySource {
		s.kernel.Home.Report(src, things)
	}
}

// ---- Playback ------------------------------------------------------------------------------------------------

var playbackSeen = struct {
	sync.Mutex
	m map[string]string // device id -> "play", "pause", "stop"
}{m: map[string]string{}}

// reportPlayback logs when something starts, pauses or stops on an Aura device (not every position update).
func (s *Server) reportPlayback(st remote.SessionState) {
	now := "stop"
	if st.MediaID != "" || st.Title != "" {
		now = "pause"
		if st.IsPlaying {
			now = "play"
		}
	}
	playbackSeen.Lock()
	before := playbackSeen.m[st.DeviceID]
	playbackSeen.m[st.DeviceID] = now
	playbackSeen.Unlock()
	if before == now || (before == "" && now == "stop") {
		return
	}
	data := map[string]any{"device_name": st.DeviceName}
	for k, v := range map[string]string{"title": st.Title, "media_id": st.MediaID, "series_id": st.SeriesID} {
		if v != "" {
			data[k] = v
		}
	}
	if st.Season > 0 {
		data["season"], data["episode"] = st.Season, st.Episode
	}
	if st.DurationMS > 0 {
		data["position_ms"], data["duration_ms"] = st.PositionMS, st.DurationMS
	}
	s.emit(core.Event{Source: "media", Kind: "media." + now, Subject: st.DeviceID, Data: data})
}
