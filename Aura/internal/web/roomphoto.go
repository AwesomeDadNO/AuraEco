package web

import (
	"crypto/sha256"
	"encoding/hex"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/core"
)

// Room photos: the picture behind a room on the overview (and in AuraBox and AuraAmp). They are kept in
// AuraHome's own folder, one file per room, named by a hash of the room name, and encrypted by AuraGuard.

const maxRoomPhoto = 12 << 20

func roomPhotoPath(h *core.Host, room string) (string, error) {
	dir, err := h.DataDir()
	if err != nil {
		return "", err
	}
	sum := sha256.Sum256([]byte(strings.ToLower(strings.TrimSpace(room))))
	return filepath.Join(dir, "rooms", hex.EncodeToString(sum[:12])), nil
}

func roomFrom(w http.ResponseWriter, r *http.Request) (string, bool) {
	room := strings.TrimSpace(r.URL.Query().Get("room"))
	if room == "" || len(room) > 120 {
		writeErr(w, http.StatusBadRequest, "Name the room.")
		return "", false
	}
	return room, true
}

func (s *Server) getRoomPhoto(h *core.Host) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		room, ok := roomFrom(w, r)
		if !ok {
			return
		}
		p, err := roomPhotoPath(h, room)
		if err != nil {
			writeErr(w, http.StatusInternalServerError, err.Error())
			return
		}
		data, err := os.ReadFile(p)
		if err != nil {
			http.NotFound(w, r)
			return
		}
		if strings.HasPrefix(string(data[:min(len(data), 6)]), "aura1:") { // encrypted by AuraGuard
			v := s.guardVault()
			if v == nil {
				http.NotFound(w, r)
				return
			}
			if data, err = v.Open(string(data), "room-photo:"+filepath.Base(p)); err != nil {
				http.NotFound(w, r)
				return
			}
		}
		w.Header().Set("Content-Type", http.DetectContentType(data[:min(len(data), 512)]))
		w.Header().Set("Cache-Control", "private, max-age=300")
		_, _ = w.Write(data)
	}
}

// putRoomPhoto takes the picture as the request body (JPEG, PNG or WebP).
func (s *Server) putRoomPhoto(h *core.Host) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		room, ok := roomFrom(w, r)
		if !ok {
			return
		}
		data, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxRoomPhoto+1))
		if err != nil || len(data) > maxRoomPhoto {
			writeErr(w, http.StatusRequestEntityTooLarge, "The picture is too large (at most 12 MB).")
			return
		}
		switch http.DetectContentType(data) {
		case "image/jpeg", "image/png", "image/webp":
		default:
			writeErr(w, http.StatusUnsupportedMediaType, "Use a JPEG, PNG or WebP picture.")
			return
		}
		p, err := roomPhotoPath(h, room)
		if err == nil {
			err = os.MkdirAll(filepath.Dir(p), 0o700)
		}
		if v := s.guardVault(); err == nil && v != nil { // kept encrypted, like everything else AuraGuard stores
			data = []byte(v.Seal(data, "room-photo:"+filepath.Base(p)))
		}
		if err == nil {
			err = os.WriteFile(p, data, 0o600)
		}
		if err != nil {
			writeErr(w, http.StatusInternalServerError, err.Error())
			return
		}
		writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
	}
}

func (s *Server) deleteRoomPhoto(h *core.Host) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		room, ok := roomFrom(w, r)
		if !ok {
			return
		}
		if p, err := roomPhotoPath(h, room); err == nil {
			_ = os.Remove(p)
		}
		writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
	}
}
