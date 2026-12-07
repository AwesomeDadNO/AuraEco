package web

import (
	"errors"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

func (s *Server) registerMaintenance(mux *http.ServeMux) {
	mux.HandleFunc("PUT /api/v1/admin/devices/{id}/maintenance", s.grantMaintenance)
	mux.Handle("GET /api/v1/link/maintenance", s.requireMaintenance(s.maintenanceStatus))
	mux.Handle("GET /api/v1/link/maintenance/errors", s.requireMaintenance(s.maintenanceErrors))
	mux.Handle("POST /api/v1/link/maintenance/backup", s.requireMaintenance(s.maintenanceBackup))
	mux.Handle("POST /api/v1/link/maintenance/restart", s.requireMaintenance(s.adminServerAction("restart")))
}

func (s *Server) grantMaintenance(w http.ResponseWriter, r *http.Request) {
	cookie, err := r.Cookie("auracore_session")
	host, _, _ := net.SplitHostPort(r.RemoteAddr)
	// Require an admin session or a direct loopback request, independent of the Host header.
	if (cookie == nil || err != nil || !s.sessions.Valid(cookie.Value)) && !net.ParseIP(host).IsLoopback() {
		writeErr(w, http.StatusUnauthorized, "AuraCore admin login required.")
		return
	}
	if !strings.HasPrefix(strings.ToLower(r.Header.Get("Content-Type")), "application/json") {
		writeErr(w, http.StatusUnsupportedMediaType, "Expected JSON.")
		return
	}
	var in struct {
		Enabled *bool `json:"enabled"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if in.Enabled == nil {
		writeErr(w, http.StatusBadRequest, "Missing enabled.")
		return
	}
	_, err = s.store.Update(func(c *config.Config) error {
		id := r.PathValue("id")
		device, ok := c.Devices[id]
		if !ok || !strings.EqualFold(device.Type, "TV") {
			return errNoDevice
		}
		device.CanMaintain = *in.Enabled
		c.Devices[id] = device
		return nil
	})
	if errors.Is(err, errNoDevice) {
		writeErr(w, http.StatusNotFound, "Paired TV not found.")
		return
	}
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Could not save the permission.")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"enabled": *in.Enabled})
}

func (s *Server) requireMaintenance(h http.HandlerFunc) http.Handler {
	return s.requireDevice(func(w http.ResponseWriter, r *http.Request) {
		device := deviceFrom(r)
		if !device.CanMaintain || !strings.EqualFold(device.Type, "TV") {
			writeErr(w, http.StatusForbidden, "Maintenance is disabled for this TV.")
			return
		}
		w.Header().Set("Cache-Control", "no-store")
		h(w, r)
	})
}

func (s *Server) maintenanceStatus(w http.ResponseWriter, _ *http.Request) {
	running := s.maintenanceBackupActive.Load()
	backup := s.store.Get().Backup
	writeJSON(w, http.StatusOK, map[string]any{
		"restart_available":  s.OnServerAction != nil,
		"backup_configured":  backup.Key != "",
		"backup_running":     running,
		"last_backup_at":     backup.LastAt,
		"last_backup_failed": backup.LastErr != "",
	})
}

func (s *Server) maintenanceBackup(w http.ResponseWriter, _ *http.Request) {
	if s.store.Get().Backup.Key == "" {
		writeErr(w, http.StatusBadRequest, "Set a backup password in AuraCore first.")
		return
	}
	if !s.maintenanceBackupActive.CompareAndSwap(false, true) {
		writeErr(w, http.StatusConflict, "A TV-requested backup is already running.")
		return
	}
	go func() {
		defer s.maintenanceBackupActive.Store(false)
		_, _ = s.runBackupNow()
	}()
	writeJSON(w, http.StatusAccepted, map[string]any{"ok": true})
}

func (s *Server) maintenanceErrors(w http.ResponseWriter, _ *http.Request) {
	file, err := os.Open(filepath.Join(filepath.Dir(s.store.Path()), "auracore.log"))
	if errors.Is(err, os.ErrNotExist) {
		writeJSON(w, http.StatusOK, map[string]any{"lines": []string{}})
		return
	}
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Could not read the AuraCore log.")
		return
	}
	defer file.Close()
	info, err := file.Stat()
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Could not read the AuraCore log.")
		return
	}
	const limit = 64 * 1024
	offset := max(int64(0), info.Size()-limit)
	if _, err := file.Seek(offset, io.SeekStart); err != nil {
		writeErr(w, http.StatusInternalServerError, "Could not read the AuraCore log.")
		return
	}
	data, err := io.ReadAll(io.LimitReader(file, limit))
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Could not read the AuraCore log.")
		return
	}
	lines := strings.Split(string(data), "\n")
	if offset > 0 {
		lines = lines[1:]
	}
	recent := []string{}
	for _, line := range lines {
		lower := strings.ToLower(line)
		if strings.Contains(lower, "error") || strings.Contains(lower, "warn") || strings.Contains(lower, "failed") {
			recent = append(recent, line)
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"lines": recent[max(0, len(recent)-60):]})
}
