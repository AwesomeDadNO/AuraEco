package web

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/jarvis"
	"github.com/coder/websocket"
	"github.com/coder/websocket/wsjson"
)

func (s *Server) AttachJarvisAgent(agent *jarvis.Agent) { s.jarvisAgent.Store(agent) }

func (s *Server) jarvisStream(w http.ResponseWriter, r *http.Request) {
	agent := s.jarvisAgent.Load()
	if agent == nil {
		writeErr(w, http.StatusServiceUnavailable, "Jarvis assistant is unavailable.")
		return
	}
	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Accel-Buffering", "no")
	controller := http.NewResponseController(w)
	tick := time.NewTicker(time.Second)
	defer tick.Stop()
	var previous []byte
	impact := s.jarvisStatus(r.Context())
	updateWorker := time.Now().Add(4 * time.Second)
	for {
		if _, ok := s.loggedIn(r); !ok {
			return
		}
		if time.Now().After(updateWorker) {
			impact = s.jarvisStatus(r.Context())
			updateWorker = time.Now().Add(4 * time.Second)
		}
		impact.Page = ""
		state, err := agent.Snapshot(r.Context())
		if err != nil {
			return
		}
		data, err := json.Marshal(struct {
			jarvis.AgentState
			Sentinel jarvis.Status `json:"sentinel"`
		}{state, impact})
		if err != nil {
			return
		}
		_ = controller.SetWriteDeadline(time.Now().Add(8 * time.Second))
		if !bytes.Equal(data, previous) {
			if _, err := fmt.Fprintf(w, "data: %s\n\n", data); err != nil {
				return
			}
			previous = data
		} else if _, err := fmt.Fprint(w, ": keepalive\n\n"); err != nil {
			return
		}
		if err := controller.Flush(); err != nil {
			return
		}
		select {
		case <-r.Context().Done():
			return
		case <-tick.C:
		}
	}
}

func (s *Server) jarvisTerminal(w http.ResponseWriter, r *http.Request) {
	agent := s.jarvisAgent.Load()
	if agent == nil {
		writeErr(w, http.StatusServiceUnavailable, "Jarvis assistant is unavailable.")
		return
	}
	if !jarvisOriginOK(r) {
		writeErr(w, http.StatusForbidden, "Origin denied.")
		return
	}
	conn, err := websocket.Accept(w, r, nil)
	if err != nil {
		return
	}
	defer conn.CloseNow()
	conn.SetReadLimit(8192)
	var history []string
	for {
		var input struct {
			Message string `json:"message"`
		}
		if err := wsjson.Read(r.Context(), conn, &input); err != nil {
			return
		}
		if _, ok := s.loggedIn(r); !ok {
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 4*time.Minute)
		reply, err := agent.Converse(ctx, input.Message, strings.Join(history, "\n"))
		cancel()
		result := map[string]string{"reply": reply, "error": ""}
		if err != nil {
			result["reply"] = ""
			result["error"] = err.Error()
		} else if !strings.HasPrefix(strings.TrimSpace(input.Message), "/") {
			history = append(history, "User: "+truncate(input.Message, 1500)+"\nJarvis: "+truncate(reply, 1500))
			if len(history) > 4 {
				history = history[len(history)-4:]
			}
		}
		ctx, cancel = context.WithTimeout(r.Context(), 8*time.Second)
		err = wsjson.Write(ctx, conn, result)
		cancel()
		if err != nil {
			return
		}
	}
}

func jarvisOriginOK(r *http.Request) bool {
	origin := r.Header.Get("Origin")
	if origin == "" {
		return true
	} // Authenticated CLI client.
	u, err := url.Parse(origin)
	return err == nil && (u.Scheme == "http" || u.Scheme == "https") && strings.EqualFold(u.Host, r.Host)
}

func (s *Server) jarvisPatchDecision(w http.ResponseWriter, r *http.Request) {
	agent := s.jarvisAgent.Load()
	if agent == nil {
		writeErr(w, http.StatusServiceUnavailable, "Jarvis assistant is unavailable.")
		return
	}
	if !jarvisOriginOK(r) {
		writeErr(w, http.StatusForbidden, "Origin denied.")
		return
	}
	id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if err != nil || id < 1 {
		writeErr(w, http.StatusBadRequest, "Invalid patch ID.")
		return
	}
	r.Body = http.MaxBytesReader(w, r.Body, 512)
	var input struct {
		Decision string `json:"decision"`
	}
	if !readJSON(w, r, &input) {
		return
	}
	if input.Decision != "approved" && input.Decision != "rejected" {
		writeErr(w, http.StatusBadRequest, "Unknown patch decision.")
		return
	}
	if err := agent.Decide(r.Context(), id, input.Decision); err != nil {
		writeErr(w, http.StatusConflict, "Patch decision could not be recorded.")
		return
	}
	writeJSON(w, http.StatusOK, map[string]string{"decision": input.Decision})
}

func (s *Server) jarvisReviews(w http.ResponseWriter, r *http.Request) {
	agent := s.jarvisAgent.Load()
	if agent == nil {
		writeErr(w, http.StatusServiceUnavailable, "Jarvis assistant is unavailable.")
		return
	}
	reviews, err := agent.RecentReviews(r.Context(), 20)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Jarvis reviews could not be read.")
		return
	}
	writeJSON(w, http.StatusOK, reviews)
}

func (s *Server) jarvisIntel(w http.ResponseWriter, r *http.Request) {
	agent := s.jarvisAgent.Load()
	if agent == nil {
		writeErr(w, http.StatusServiceUnavailable, "Jarvis assistant is unavailable.")
		return
	}
	snapshot, err := agent.IntelSnapshot(r.Context())
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Local threat information could not be read.")
		return
	}
	for i := range snapshot.Records {
		snapshot.Records[i].RawBody = nil
	}
	writeJSON(w, http.StatusOK, snapshot)
}
