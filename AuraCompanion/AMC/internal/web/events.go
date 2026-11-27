package web

import (
	"encoding/json"
	"fmt"
	"net/http"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/downloads"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/library"
)

// Live updates for apps: GET /api/events is a Server-Sent Events stream
// that tells a paired app when the library changed and how downloads are
// going, so it never has to poll. See docs/events.md.

// event is one message; job events are rendered per device ("mine").
type event struct {
	name string
	data any
	job  *downloads.Job
}

type subscriber struct {
	device string
	ch     chan event
}

type hub struct {
	mu   sync.Mutex
	subs map[*subscriber]struct{}
}

func (h *hub) add(device string) *subscriber {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.subs == nil {
		h.subs = map[*subscriber]struct{}{}
	}
	s := &subscriber{device: device, ch: make(chan event, 64)}
	h.subs[s] = struct{}{}
	return s
}

func (h *hub) remove(s *subscriber) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if _, ok := h.subs[s]; ok {
		delete(h.subs, s)
		close(s.ch)
	}
}

// publish sends ev to every subscriber. One that has fallen 64 events
// behind is dropped; its app reconnects and gets a fresh "hello".
func (h *hub) publish(ev event) {
	h.mu.Lock()
	defer h.mu.Unlock()
	for s := range h.subs {
		select {
		case s.ch <- ev:
		default:
			delete(h.subs, s)
			close(s.ch)
		}
	}
}

// dropDevice disconnects a removed device's streams.
func (h *hub) dropDevice(device string) {
	h.mu.Lock()
	defer h.mu.Unlock()
	for s := range h.subs {
		if s.device == device {
			delete(h.subs, s)
			close(s.ch)
		}
	}
}

// live reports which devices have a stream open.
func (h *hub) live() map[string]bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	out := map[string]bool{}
	for s := range h.subs {
		out[s.device] = true
	}
	return out
}

func libraryEvent(st library.Stats) map[string]any {
	return map[string]any{"version": st.Version, "artists": st.Artists, "albums": st.Albums, "tracks": st.Tracks, "scanned_at": st.ScannedAt}
}

// LibraryChanged is called by the library after a scan that changed it.
func (s *Server) LibraryChanged(ix *library.Index) {
	s.events.publish(event{name: "library", data: libraryEvent(ix.Stats())})
	// Downloads that just finished can now point at their albums.
	if s.Downloads == nil {
		return
	}
	for _, j := range s.Downloads.List() {
		if j.State == downloads.Done && j.FinishedAt != nil && time.Since(*j.FinishedAt) < 15*time.Minute {
			s.events.publish(event{name: "download", job: &j})
		}
	}
}

// DownloadChanged is called by the download queue whenever a job changes.
func (s *Server) DownloadChanged(j downloads.Job) {
	s.events.publish(event{name: "download", job: &j})
}

const eventPing = 25 * time.Second

func (s *Server) appEvents(w http.ResponseWriter, r *http.Request) {
	fl, ok := w.(http.Flusher)
	if !ok {
		writeErr(w, http.StatusInternalServerError, "Streaming is not supported.")
		return
	}
	dev := deviceFrom(r)
	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Accel-Buffering", "no")
	w.WriteHeader(http.StatusOK)

	sub := s.events.add(dev.ID)
	defer s.events.remove(sub)

	send := func(name string, data any) bool {
		b, err := json.Marshal(data)
		if err != nil {
			return true
		}
		if _, err := fmt.Fprintf(w, "event: %s\ndata: %s\n\n", name, b); err != nil {
			return false
		}
		fl.Flush()
		return true
	}

	// "hello" carries the current state, so an app that reconnects after
	// being offline knows whether to refresh.
	hello := map[string]any{"server": s.info(), "music": s.musicCaps()}
	if s.Library != nil {
		hello["library"] = libraryEvent(s.Library.Index().Stats())
	}
	active := []jobView{}
	for _, j := range s.jobList(dev.ID) {
		if downloads.State(j.State).Active() {
			active = append(active, j)
		}
	}
	hello["downloads"] = active
	fmt.Fprintf(w, "retry: 5000\n")
	if !send("hello", hello) {
		return
	}

	ping := time.NewTicker(eventPing)
	defer ping.Stop()
	for {
		select {
		case <-r.Context().Done():
			return
		case <-ping.C:
			if _, err := fmt.Fprint(w, ": ping\n\n"); err != nil {
				return
			}
			fl.Flush()
		case ev, ok := <-sub.ch:
			if !ok {
				return // dropped (too slow) or device removed
			}
			data := ev.data
			if ev.job != nil {
				if ev.job.State == downloads.Removed {
					data = map[string]any{"id": ev.job.ID, "state": "removed"}
				} else {
					data = s.viewJob(*ev.job, dev.ID)
				}
			}
			if !send(ev.name, data) {
				return
			}
		}
	}
}
