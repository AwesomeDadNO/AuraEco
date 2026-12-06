package web

import (
	"context"
	"net"
	"net/http"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/jarvis"
)

func (s *Server) AttachJarvis(worker *jarvis.Supervisor) { s.jarvis.Store(worker) }
func (s *Server) ObserveGuardPairing(id, remote string, publicKey []byte) {
	worker := s.jarvis.Load()
	if worker == nil {
		return
	}
	device, ok := s.store.Get().Devices[id]
	if !ok {
		return
	}
	host, _, err := net.SplitHostPort(remote)
	if err != nil {
		return
	}
	worker.Paired(id, device.Type, host, publicKey)
	worker.Observe("device_paired", host, id)
}

func (s *Server) RegisterJarvisTuyaDevice(id, ip string) {
	if worker := s.jarvis.Load(); worker != nil {
		worker.RegisterLocalDevice(id, "TuyaLAN", ip, true, true)
	}
}
func (s *Server) jarvisStatus(ctx context.Context) jarvis.Status {
	if worker := s.jarvis.Load(); worker != nil {
		return worker.Status(ctx)
	}
	return jarvis.Status{Mode: "DRY_RUN", Error: "Jarvis module is not installed"}
}
func (s *Server) getJarvis(w http.ResponseWriter, r *http.Request) {
	status := s.jarvisStatus(r.Context())
	status.Page = ""
	writeJSON(w, http.StatusOK, status)
}
func (s *Server) jarvisPage(w http.ResponseWriter, r *http.Request) {
	status := s.jarvisStatus(r.Context())
	if !status.Available {
		writeErr(w, http.StatusServiceUnavailable, "Jarvis is unavailable.")
		return
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	_, _ = w.Write([]byte("<!doctype html><html><head><meta charset=\"utf-8\"><title>Sentinel Jarvis</title></head><body>" + status.Page + "</body></html>"))
}
func (s *Server) controlJarvis(w http.ResponseWriter, r *http.Request) {
	var input struct {
		Enabled *bool  `json:"enabled"`
		Mode    string `json:"mode"`
	}
	if !readJSON(w, r, &input) {
		return
	}
	if (input.Enabled == nil) == (input.Mode == "") {
		writeErr(w, http.StatusBadRequest, "Choose one Jarvis action.")
		return
	}
	worker := s.jarvis.Load()
	if worker == nil {
		writeErr(w, http.StatusServiceUnavailable, "Jarvis is not installed.")
		return
	}
	var status jarvis.Status
	var err error
	if input.Enabled != nil {
		value := "false"
		if *input.Enabled {
			value = "true"
		}
		status, err = worker.Request(r.Context(), "ENABLE", value)
	} else {
		if input.Mode != "DRY_RUN" && input.Mode != "LIVE" {
			writeErr(w, http.StatusBadRequest, "Unknown Jarvis mode.")
			return
		}
		status, err = worker.Request(r.Context(), "MODE", input.Mode)
	}
	if err != nil {
		writeErr(w, http.StatusServiceUnavailable, "Jarvis is unavailable; AuraGuard remains active.")
		return
	}
	status.Page = ""
	writeJSON(w, http.StatusOK, status)
}

func (s *Server) ObserveGuardSecurity(kind, from, detail string) { s.guard.Record(kind, from, detail) }
