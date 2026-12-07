package web

// The folder picker on the admin page: lists folders on the machine AuraCore runs on, so the admin picks
// media, music, tidy and backup folders instead of typing paths. Only folders are listed, never files.

import (
	"net/http"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"strings"
)

type folderEntry struct {
	Name string `json:"name"`
	Path string `json:"path"`
}

func (s *Server) registerFolderRoutes(mux *http.ServeMux) {
	// Before setup there is no admin yet; the first-start page needs the picker too.
	mux.Handle("GET /api/v1/folders", s.adminOrSetup(s.listFolders))
}

// folderRoots are the starting points: the home folder, mounted disks and the file system root.
func folderRoots() []folderEntry {
	var out []folderEntry
	if home, err := os.UserHomeDir(); err == nil {
		out = append(out, folderEntry{Name: filepath.Base(home), Path: home})
	}
	switch runtime.GOOS {
	case "darwin":
		if entries, err := os.ReadDir("/Volumes"); err == nil {
			for _, e := range entries {
				if e.IsDir() || e.Type()&os.ModeSymlink != 0 {
					out = append(out, folderEntry{Name: e.Name(), Path: filepath.Join("/Volumes", e.Name())})
				}
			}
		}
	case "linux":
		for _, base := range []string{"/mnt", "/media", "/srv"} {
			if entries, err := os.ReadDir(base); err == nil {
				for _, e := range entries {
					if e.IsDir() {
						out = append(out, folderEntry{Name: e.Name(), Path: filepath.Join(base, e.Name())})
					}
				}
			}
		}
	case "windows":
		for c := 'A'; c <= 'Z'; c++ {
			d := string(c) + `:\`
			if _, err := os.Stat(d); err == nil {
				out = append(out, folderEntry{Name: d, Path: d})
			}
		}
		return out
	}
	return append(out, folderEntry{Name: "/", Path: "/"})
}

func (s *Server) listFolders(w http.ResponseWriter, r *http.Request) {
	p := strings.TrimSpace(r.URL.Query().Get("path"))
	roots := folderRoots()
	if p == "" {
		if len(roots) > 0 {
			p = roots[0].Path
		} else {
			p = "/"
		}
	}
	if !filepath.IsAbs(p) {
		writeErr(w, http.StatusBadRequest, "Use a full folder path.")
		return
	}
	p = filepath.Clean(p)
	entries, err := os.ReadDir(p)
	if err != nil {
		status := http.StatusBadRequest
		msg := "AuraCore cannot open this folder."
		if os.IsPermission(err) {
			status, msg = http.StatusForbidden, "AuraCore is not allowed to read this folder."
		} else if os.IsNotExist(err) {
			status, msg = http.StatusNotFound, "The folder does not exist."
		}
		writeErr(w, status, msg)
		return
	}
	dirs := []folderEntry{}
	for _, e := range entries {
		name := e.Name()
		if strings.HasPrefix(name, ".") || strings.HasPrefix(name, "$") || name == "@eaDir" || name == "#recycle" {
			continue
		}
		full := filepath.Join(p, name)
		isDir := e.IsDir()
		if !isDir && e.Type()&os.ModeSymlink != 0 { // a link to a folder (common for disks and shares)
			if st, err := os.Stat(full); err == nil && st.IsDir() {
				isDir = true
			}
		}
		if isDir {
			dirs = append(dirs, folderEntry{Name: name, Path: full})
		}
		if len(dirs) >= 2000 {
			break
		}
	}
	slices.SortFunc(dirs, func(a, b folderEntry) int { return strings.Compare(strings.ToLower(a.Name), strings.ToLower(b.Name)) })
	parent := filepath.Dir(p)
	if parent == p {
		parent = ""
	}
	writeJSON(w, http.StatusOK, map[string]any{"path": p, "parent": parent, "folders": dirs, "roots": roots, "separator": string(filepath.Separator)})
}
