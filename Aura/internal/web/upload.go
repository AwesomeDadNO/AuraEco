package web

// Upload to the music and film folders from the admin page: files go straight into a folder AuraCore already
// manages, so nobody needs Finder, Explorer or the NAS's own tools. Only music, video, subtitle and cover files are
// taken, only inside those folders, and nothing is overwritten unless asked.

import (
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"unicode"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/library"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/core"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/media"
)

const maxUpload = 200 << 30 // 200 GB: a 4K film fits

type uploadTarget struct {
	ID   string `json:"id"`
	Kind string `json:"kind"` // music, movies, series, … (the folder's kind; empty: mixed)
	Path string `json:"path"`
}

// uploadTargets are the folders files may be uploaded to: the music folder and the film and TV folders.
func (s *Server) uploadTargets() []uploadTarget {
	cfg := s.store.Get()
	var out []uploadTarget
	if dir := cfg.EffectiveMusicDir(); dir != "" && cfg.AMC.Enabled {
		out = append(out, uploadTarget{ID: "music", Kind: "music", Path: dir})
	}
	if cfg.MediaManager.Enabled {
		for i, f := range cfg.MediaManager.Folders {
			out = append(out, uploadTarget{ID: "media-" + strconv.Itoa(i), Kind: f.Kind, Path: f.Path})
		}
	}
	return out
}

func (s *Server) getUploadTargets(w http.ResponseWriter, r *http.Request) {
	if !s.mediaOn() {
		http.NotFound(w, r)
		return
	}
	list := s.uploadTargets()
	if list == nil {
		list = []uploadTarget{}
	}
	writeJSON(w, http.StatusOK, map[string]any{"targets": list})
}

var errBadName = errors.New("that file name cannot be used")

// cleanSegment checks one file or folder name: no separators, no "..", no hidden files, no control characters.
func cleanSegment(s string) (string, error) {
	s = strings.TrimSpace(s)
	if s == "" || s == "." || s == ".." || strings.HasPrefix(s, ".") || len(s) > 200 || strings.ContainsAny(s, `/\:*?"<>|`) {
		return "", errBadName
	}
	for _, r := range s {
		if unicode.IsControl(r) {
			return "", errBadName
		}
	}
	return s, nil
}

// uploadAllowed says whether a file of this name belongs in a folder of this kind.
func uploadAllowed(kind, name string) bool {
	ext := strings.ToLower(filepath.Ext(name))
	switch ext {
	case ".jpg", ".jpeg", ".png", ".webp": // covers and posters
		return true
	}
	if kind == "music" {
		return library.IsAudio(name) || ext == ".lrc"
	}
	switch ext {
	case ".srt", ".vtt", ".ass", ".ssa", ".sub", ".nfo":
		return true
	}
	return media.IsVideo(name)
}

// PUT /api/v1/admin/upload?target=music&dir=Artist/Album&name=01.flac[&replace=1], the file as the body.
func (s *Server) uploadFile(w http.ResponseWriter, r *http.Request) {
	if !s.mediaOn() {
		http.NotFound(w, r)
		return
	}
	q := r.URL.Query()
	var target *uploadTarget
	for _, t := range s.uploadTargets() {
		if t.ID == q.Get("target") {
			target = &t
		}
	}
	if target == nil {
		writeErr(w, http.StatusBadRequest, "Pick a music or film folder to upload to.")
		return
	}
	name, err := cleanSegment(q.Get("name"))
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	if !uploadAllowed(target.Kind, name) {
		writeErr(w, http.StatusBadRequest, fmt.Sprintf("%s is not a file this folder takes.", name))
		return
	}
	var parts []string
	for _, seg := range strings.Split(strings.ReplaceAll(q.Get("dir"), `\`, "/"), "/") {
		if strings.TrimSpace(seg) == "" {
			continue
		}
		clean, err := cleanSegment(seg)
		if err != nil {
			writeErr(w, http.StatusBadRequest, "That folder name cannot be used.")
			return
		}
		parts = append(parts, clean)
	}
	if len(parts) > 6 {
		writeErr(w, http.StatusBadRequest, "At most six folders deep.")
		return
	}

	root, err := filepath.EvalSymlinks(target.Path)
	if err != nil {
		writeErr(w, http.StatusConflict, "The folder cannot be reached: "+err.Error())
		return
	}
	dir := filepath.Join(append([]string{root}, parts...)...)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	// The folder (and any link inside it) must still be inside the target.
	real, err := filepath.EvalSymlinks(dir)
	if rel, rerr := filepath.Rel(root, real); err != nil || rerr != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) {
		writeErr(w, http.StatusBadRequest, "That folder is outside the library.")
		return
	}
	dest := filepath.Join(real, name)
	if _, err := os.Lstat(dest); err == nil && q.Get("replace") != "1" {
		writeErr(w, http.StatusConflict, fmt.Sprintf("%s is already there.", name))
		return
	}
	if r.ContentLength > 0 {
		if _, free, err := diskUsage(real); err == nil && uint64(r.ContentLength)+(512<<20) > free {
			writeErr(w, http.StatusInsufficientStorage, "There is not enough free space on that disk.")
			return
		}
	}

	tmp, err := os.CreateTemp(real, ".aura-upload-*")
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	n, err := io.Copy(tmp, http.MaxBytesReader(w, r.Body, maxUpload))
	if cerr := tmp.Close(); err == nil {
		err = cerr
	}
	if err == nil && r.ContentLength > 0 && n != r.ContentLength {
		err = io.ErrUnexpectedEOF
	}
	if err == nil {
		err = os.Rename(tmp.Name(), dest)
	}
	if err != nil {
		_ = os.Remove(tmp.Name())
		writeErr(w, http.StatusBadRequest, "The upload stopped: "+err.Error())
		return
	}
	_ = os.Chmod(dest, 0o644)

	if target.Kind == "music" {
		if s.AMC != nil && s.AMC.Library != nil {
			s.AMC.Library.RequestScan()
		}
	} else if s.media != nil {
		s.media.RequestScan()
	}
	rel := filepath.ToSlash(filepath.Join(append(parts, name)...))
	s.emit(core.Event{Source: "media", Kind: "media.uploaded", Subject: target.ID, Data: map[string]any{"file": rel, "bytes": n}})
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "file": rel, "bytes": n})
}
