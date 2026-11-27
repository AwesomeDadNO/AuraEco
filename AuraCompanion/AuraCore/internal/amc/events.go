package amc

import (
	"encoding/json"
	"fmt"
	"net/http"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/downloads"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/library"
)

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

func (s *Service) LibraryChanged(ix *library.Index) {
	st := ix.Stats()
	s.events.publish(event{name: "library", data: map[string]any{
		"version":    st.Version,
		"artists":    st.Artists,
		"albums":     st.Albums,
		"tracks":     st.Tracks,
		"scanned_at": st.ScannedAt.Format(time.RFC3339),
	}})
}

func (s *Service) DownloadChanged(j downloads.Job) {
	s.events.publish(event{name: "download", job: &j})
}

// appEvents is the GET /api/events SSE stream.
func (s *Service) appEvents(w http.ResponseWriter, r *http.Request) {
	flusher, ok := w.(http.Flusher)
	if !ok {
		writeErr(w, http.StatusInternalServerError, "Streaming støttes ikke.")
		return
	}
	dev := s.deviceFrom(r)

	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-cache")
	w.Header().Set("Connection", "keep-alive")
	w.Header().Set("X-Accel-Buffering", "no")

	sub := s.events.add(dev.ID)
	defer s.events.remove(sub)

	// Every stream starts with a "hello" carrying the full state.
	hello := map[string]any{
		"server": map[string]any{
			"server_id":   s.serverID(),
			"server_name": s.serverName(),
			"version":     s.version,
		},
		"music": map[string]any{
			"download": s.canDownload(),
			"service":  s.downloadServiceName(),
		},
	}
	if s.Library != nil {
		if ix := s.Library.Index(); ix != nil {
			st := ix.Stats()
			hello["library"] = map[string]any{
				"version":    st.Version,
				"tracks":     st.Tracks,
				"albums":     st.Albums,
				"artists":    st.Artists,
				"scanned_at": st.ScannedAt.Format(time.RFC3339),
			}
		}
	}
	if s.Downloads != nil {
		all := s.Downloads.List()
		var list []downloads.Job
		for _, j := range all {
			if dev.ID == "" || dev.ID == "admin" || j.RequestedBy == dev.ID {
				list = append(list, j)
			}
		}
		hello["downloads"] = list
	}

	fmt.Fprintf(w, "event: hello\ndata: %s\n\n", mustJSON(hello))
	flusher.Flush()

	ticker := time.NewTicker(25 * time.Second)
	defer ticker.Stop()

	for {
		select {
		case <-r.Context().Done():
			return
		case <-ticker.C:
			fmt.Fprint(w, ": ping\n\n")
			flusher.Flush()
		case ev, ok := <-sub.ch:
			if !ok {
				return
			}
			var b []byte
			if ev.job != nil {
				if dev.ID != "" && dev.ID != "admin" && ev.job.RequestedBy != dev.ID {
					continue
				}
				b = []byte(mustJSON(ev.job))
			} else {
				b = []byte(mustJSON(ev.data))
			}
			fmt.Fprintf(w, "event: %s\ndata: %s\n\n", ev.name, b)
			flusher.Flush()
		}
	}
}

func mustJSON(v any) string {
	b, _ := json.Marshal(v)
	return string(b)
}
