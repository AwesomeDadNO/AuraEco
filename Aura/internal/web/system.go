package web

import (
	"net/http"
	"path/filepath"
	"time"
)

var startedAt = time.Now()

// diskInfo is one disk AuraCore keeps things on.
type diskInfo struct {
	Path  string `json:"path"`
	Total uint64 `json:"total"`
	Free  uint64 `json:"free"`
	Media bool   `json:"media"` // holds a music or film folder
}

// getSystemStatus is the server status on the overview: the disks AuraCore uses (largest first), uptime and the
// last backup.
func (s *Server) getSystemStatus(w http.ResponseWriter, r *http.Request) {
	c := s.store.Get()
	paths := []struct {
		path  string
		media bool
	}{{s.dataDir(), false}, {c.EffectiveMusicDir(), true}, {c.MediaDir, true}}
	for _, f := range c.MediaManager.Folders {
		paths = append(paths, struct {
			path  string
			media bool
		}{f.Path, true})
	}
	var disks []diskInfo
	seen := map[[2]uint64]int{} // the same disk under another folder
	for _, p := range paths {
		if p.path == "" || !filepath.IsAbs(p.path) {
			continue
		}
		total, free, err := diskUsage(p.path)
		if err != nil || total == 0 {
			continue
		}
		if i, ok := seen[[2]uint64{total, free}]; ok {
			disks[i].Media = disks[i].Media || p.media
			continue
		}
		seen[[2]uint64{total, free}] = len(disks)
		disks = append(disks, diskInfo{Path: p.path, Total: total, Free: free, Media: p.media})
	}
	for i := 1; i < len(disks); i++ { // largest first
		for j := i; j > 0 && disks[j].Total > disks[j-1].Total; j-- {
			disks[j], disks[j-1] = disks[j-1], disks[j]
		}
	}
	if disks == nil {
		disks = []diskInfo{}
	}
	writeJSON(w, http.StatusOK, map[string]any{"disks": disks, "uptime_s": int64(time.Since(startedAt).Seconds()),
		"version": s.Version, "backup_at": c.Backup.LastAt, "backup_error": c.Backup.LastErr, "backup_auto": c.Backup.Auto})
}
