package web

// Backup and restore: a password-protected file with everything AuraCore knows (settings, paired devices,
// user profiles, AuraSync history, Matter pairings, media corrections). Made on demand or every night;
// restored on the same or a new machine, with the folder paths changed to the new machine's.

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/backup"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/guard"
)

var (
	backupName  = regexp.MustCompile(`^AuraCore-[\w.-]+\.aurabackup$`)
	notFileSafe = regexp.MustCompile(`[^\w.-]+`)
)

var backupMu sync.Mutex // one backup or restore at a time

func (s *Server) registerBackupRoutes(mux *http.ServeMux) {
	mux.Handle("GET /api/v1/backup", s.requireAdmin(s.getBackup))
	mux.Handle("PUT /api/v1/backup", s.requireAdmin(s.putBackup))
	mux.Handle("POST /api/v1/backup/now", s.requireAdmin(s.backupNow))
	mux.Handle("POST /api/v1/backup/download", s.requireAdmin(s.backupDownload))
	mux.Handle("GET /api/v1/backup/files/{name}", s.requireAdmin(s.backupFile))
	// Restore also works before setup, so a new machine can start from a backup.
	mux.Handle("POST /api/v1/restore/inspect", s.adminOrSetup(s.restoreInspect))
	mux.Handle("POST /api/v1/restore/apply", s.adminOrSetup(s.restoreApply))
}

func (s *Server) adminOrSetup(h http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !s.store.Get().SetupComplete {
			if crossSite(r) && !safeMethod(r.Method) { // the first-start page only works from itself
				writeErr(w, http.StatusForbidden, "Refused: the request came from another site.")
				return
			}
			h(w, r)
			return
		}
		s.requireAdmin(h).ServeHTTP(w, r)
	})
}

func (s *Server) dataDir() string { return filepath.Dir(s.store.Path()) }

func (s *Server) backupDir(c config.Config) string {
	if d := strings.TrimSpace(c.Backup.Dir); d != "" {
		return d
	}
	return filepath.Join(s.dataDir(), "backups")
}

// backupItems lists what goes into a backup.
func (s *Server) backupItems() []backup.Item {
	dd := s.dataDir()
	cfg, _ := json.MarshalIndent(s.store.Get(), "", "  ")
	items := []backup.Item{{Name: "config.json", Data: cfg}}
	if v := s.guardVault(); v != nil {
		// The key goes along (inside the password-protected file), so a restored server can read the encrypted
		// event log. The settings in the backup are already decrypted.
		items = append(items, backup.Item{Name: guard.KeyFile, Data: v.KeyFileForBackup()})
	}
	if s.db != nil {
		items = append(items, backup.Item{Name: "auracore.db", Make: s.db.BackupTo})
	}
	if s.AuraConnect != nil && s.AuraConnect.Store() != nil {
		items = append(items, backup.Item{Name: "auraconnect.db", Make: s.AuraConnect.Store().BackupTo})
	}
	return append(items,
		backup.Item{Name: "matter", Dir: filepath.Join(dd, "matter")},
		backup.Item{Name: "matter-bridge", Dir: filepath.Join(dd, "matter-bridge")},
		backup.Item{Name: "modules/home/rooms", Dir: filepath.Join(dd, "modules", "home", "rooms")},
		backup.Item{Name: "media/media-overrides.json", File: filepath.Join(dd, "media", "media-overrides.json")},
		backup.Item{Name: "media/media-moves.json", File: filepath.Join(dd, "media", "media-moves.json")},
		backup.Item{Name: "media/tmdb-cache.json", File: filepath.Join(dd, "media", "tmdb-cache.json")},
	)
}

func (s *Server) manifest() backup.Manifest {
	c := s.store.Get()
	m := backup.Manifest{Version: s.Version, ServerID: c.ServerID, ServerName: c.ServerName, Devices: len(c.Devices)}
	if s.db != nil {
		if p, err := s.db.GetUserProfiles(context.Background()); err == nil {
			m.Profiles = len(p)
		}
	}
	return m
}

// writeBackup makes a backup in the backup folder with the stored key and removes the oldest beyond Keep.
func (s *Server) writeBackup() (string, error) {
	backupMu.Lock()
	defer backupMu.Unlock()
	c := s.store.Get()
	key, salt := backup.DecodeKey(c.Backup.Key), backup.DecodeKey(c.Backup.Salt)
	if len(key) != 32 || len(salt) != 16 {
		return "", errors.New("set a backup password first")
	}
	dir := s.backupDir(c)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return "", err
	}
	name := fmt.Sprintf("AuraCore-%s-%s.aurabackup", safeFileName(c.ServerName), time.Now().Format("2006-01-02-1504"))
	tmp, err := os.CreateTemp(dir, ".aurabackup-*")
	if err != nil {
		return "", err
	}
	_, err = backup.Create(tmp, s.manifest(), s.backupItems(), key, salt)
	if cerr := tmp.Close(); err == nil {
		err = cerr
	}
	if err != nil {
		os.Remove(tmp.Name())
		return "", err
	}
	if err := os.Rename(tmp.Name(), filepath.Join(dir, name)); err != nil {
		os.Remove(tmp.Name())
		return "", err
	}
	keep := c.Backup.Keep
	if keep <= 0 {
		keep = 14
	}
	files := s.backupFiles(dir)
	for _, f := range files[min(keep, len(files)):] {
		_ = os.Remove(filepath.Join(dir, f.Name)) // only AuraCore's own backup files, oldest first
	}
	return name, nil
}

func safeFileName(s string) string {
	s = notFileSafe.ReplaceAllString(strings.TrimSpace(s), "-")
	if s = strings.Trim(s, "-."); s == "" {
		return "server"
	}
	return s
}

type backupFile struct {
	Name string    `json:"name"`
	Size int64     `json:"size"`
	At   time.Time `json:"at"`
}

// backupFiles lists AuraCore's backups in dir, newest first.
func (s *Server) backupFiles(dir string) []backupFile {
	entries, _ := os.ReadDir(dir)
	out := []backupFile{}
	for _, e := range entries {
		if !backupName.MatchString(e.Name()) {
			continue
		}
		if info, err := e.Info(); err == nil {
			out = append(out, backupFile{Name: e.Name(), Size: info.Size(), At: info.ModTime()})
		}
	}
	slices.SortFunc(out, func(a, b backupFile) int { return b.At.Compare(a.At) })
	return out
}

// runBackups makes the nightly backup: once a day, between 02:00 and 06:00, or whenever more than
// 30 hours have passed (a machine that sleeps at night).
func (s *Server) runBackups(ctx context.Context) {
	tick := time.NewTicker(10 * time.Minute)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
		}
		c := s.store.Get().Backup
		if !c.Auto || c.Key == "" {
			continue
		}
		last, _ := time.Parse(time.RFC3339, c.LastAt)
		since := time.Since(last)
		if h := time.Now().Hour(); !(since > 20*time.Hour && h >= 2 && h < 6) && since < 30*time.Hour {
			continue
		}
		name, err := s.writeBackup()
		_, _ = s.store.Update(func(cfg *config.Config) error {
			cfg.Backup.LastAt, cfg.Backup.LastErr = time.Now().UTC().Format(time.RFC3339), ""
			if err != nil {
				cfg.Backup.LastErr = err.Error()
			}
			return nil
		})
		if err != nil {
			log.Printf("Backup: %v", err)
		} else {
			log.Printf("Backup: %s", name)
		}
	}
}

func (s *Server) backupStatus() map[string]any {
	c := s.store.Get()
	dir := s.backupDir(c)
	keep := c.Backup.Keep
	if keep <= 0 {
		keep = 14
	}
	return map[string]any{"auto": c.Backup.Auto, "dir": c.Backup.Dir, "effective_dir": dir, "default_dir": filepath.Join(s.dataDir(), "backups"),
		"keep": keep, "password_set": c.Backup.Key != "", "last_at": c.Backup.LastAt, "last_error": c.Backup.LastErr, "files": s.backupFiles(dir)}
}

func (s *Server) getBackup(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.backupStatus())
}

func (s *Server) putBackup(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Auto     *bool   `json:"auto"`
		Dir      *string `json:"dir"`
		Keep     *int    `json:"keep"`
		Password *string `json:"password"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	var key, salt []byte
	if in.Password != nil {
		salt = backup.NewSalt()
		var err error
		if key, err = backup.DeriveKey(*in.Password, salt); err != nil {
			writeErr(w, http.StatusBadRequest, err.Error())
			return
		}
	}
	if in.Dir != nil && strings.TrimSpace(*in.Dir) != "" {
		d := filepath.Clean(strings.TrimSpace(*in.Dir))
		if !filepath.IsAbs(d) {
			writeErr(w, http.StatusBadRequest, "Use a full folder path, like /Volumes/Backup/AuraCore.")
			return
		}
		if err := os.MkdirAll(d, 0o700); err != nil {
			writeErr(w, http.StatusBadRequest, "AuraCore cannot write to "+d+".")
			return
		}
		*in.Dir = d
	}
	if _, err := s.store.Update(func(c *config.Config) error {
		if in.Auto != nil {
			c.Backup.Auto = *in.Auto
		}
		if in.Dir != nil {
			c.Backup.Dir = strings.TrimSpace(*in.Dir)
		}
		if in.Keep != nil {
			c.Backup.Keep = max(1, min(*in.Keep, 365))
		}
		if key != nil {
			c.Backup.Key, c.Backup.Salt = backup.EncodeKey(key), backup.EncodeKey(salt)
		}
		return nil
	}); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, s.backupStatus())
}

func (s *Server) runBackupNow() (string, error) {
	name, err := s.writeBackup()
	_, _ = s.store.Update(func(c *config.Config) error {
		c.Backup.LastAt, c.Backup.LastErr = time.Now().UTC().Format(time.RFC3339), ""
		if err != nil {
			c.Backup.LastErr = err.Error()
		}
		return nil
	})
	return name, err
}

func (s *Server) backupNow(w http.ResponseWriter, r *http.Request) {
	name, err := s.runBackupNow()
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	out := s.backupStatus()
	out["made"] = name
	writeJSON(w, http.StatusOK, out)
}

// backupDownload makes a backup and sends it, with the given password or else the stored one.
func (s *Server) backupDownload(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Password string `json:"password"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	c := s.store.Get()
	key, salt := backup.DecodeKey(c.Backup.Key), backup.DecodeKey(c.Backup.Salt)
	if in.Password != "" {
		salt = backup.NewSalt()
		var err error
		if key, err = backup.DeriveKey(in.Password, salt); err != nil {
			writeErr(w, http.StatusBadRequest, err.Error())
			return
		}
	} else if len(key) != 32 {
		writeErr(w, http.StatusBadRequest, "Choose a password for the backup.")
		return
	}
	backupMu.Lock()
	defer backupMu.Unlock()
	tmp, err := os.CreateTemp("", "aurabackup-*")
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	defer os.Remove(tmp.Name())
	defer tmp.Close()
	if _, err := backup.Create(tmp, s.manifest(), s.backupItems(), key, salt); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	name := fmt.Sprintf("AuraCore-%s-%s.aurabackup", safeFileName(c.ServerName), time.Now().Format("2006-01-02-1504"))
	w.Header().Set("Content-Type", "application/octet-stream")
	w.Header().Set("Content-Disposition", `attachment; filename="`+name+`"`)
	w.Header().Set("Cache-Control", "no-store")
	_, _ = tmp.Seek(0, io.SeekStart)
	_, _ = io.Copy(w, tmp)
}

func (s *Server) backupFile(w http.ResponseWriter, r *http.Request) {
	name := r.PathValue("name")
	if !backupName.MatchString(name) {
		writeErr(w, http.StatusNotFound, "No such backup.")
		return
	}
	w.Header().Set("Content-Type", "application/octet-stream")
	w.Header().Set("Content-Disposition", `attachment; filename="`+name+`"`)
	http.ServeFile(w, r, filepath.Join(s.backupDir(s.store.Get()), name))
}

// ---- Restore -----------------------------------------------------------------

// pathRef is a folder setting that may need a new path on a new machine.
type pathRef struct {
	Key    string `json:"key"`
	Label  string `json:"label"`
	Path   string `json:"path"`
	Exists bool   `json:"exists"`
}

func pathRefs(c *config.Config) ([]pathRef, map[string]*string) {
	ptrs := map[string]*string{}
	var refs []pathRef
	add := func(key, label string, p *string) {
		if strings.TrimSpace(*p) == "" {
			return
		}
		ptrs[key] = p
		_, err := os.Stat(*p)
		refs = append(refs, pathRef{Key: key, Label: label, Path: *p, Exists: err == nil})
	}
	add("music_dir", "Music folder", &c.MusicDir)
	add("amc.music_dir", "Music folder", &c.AMC.MusicDir)
	add("download_dir", "Download folder", &c.DownloadDir)
	add("amc.download_dir", "Download folder", &c.AMC.DownloadDir)
	add("media_dir", "Media folder", &c.MediaDir)
	for i := range c.MediaManager.Folders {
		add(fmt.Sprintf("media_manager.folders.%d", i), "Media folder", &c.MediaManager.Folders[i].Path)
	}
	add("media_manager.organize.root", "Tidy folder", &c.MediaManager.Organize.Root)
	add("backup.dir", "Backup folder", &c.Backup.Dir)
	return refs, ptrs
}

func (s *Server) uploadPath() string { return filepath.Join(s.dataDir(), "restore-upload.aurabackup") }

// restoreInspect takes the uploaded file (password in X-Backup-Password) and says what is in it.
func (s *Server) restoreInspect(w http.ResponseWriter, r *http.Request) {
	data, err := io.ReadAll(http.MaxBytesReader(w, r.Body, backup.MaxSize+1024))
	if err != nil {
		writeErr(w, http.StatusRequestEntityTooLarge, "The file is too large.")
		return
	}
	b, err := backup.Open(data, r.Header.Get("X-Backup-Password"))
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	var c config.Config
	cfgData, err := b.Read("config.json")
	if err != nil || json.Unmarshal(cfgData, &c) != nil {
		writeErr(w, http.StatusBadRequest, "The backup has no readable settings.")
		return
	}
	if err := os.WriteFile(s.uploadPath(), data, 0o600); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	refs, _ := pathRefs(&c)
	if refs == nil {
		refs = []pathRef{}
	}
	writeJSON(w, http.StatusOK, map[string]any{"manifest": b.Manifest, "paths": refs, "same_server": c.ServerID == s.store.Get().ServerID,
		"bridge": c.SmartHome.Bridge.Enabled, "tailscale": c.Tailscale.Enabled})
}

// restoreApply stages the uploaded backup (with new folder paths) and restarts AuraCore, which puts it in place.
func (s *Server) restoreApply(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Password string            `json:"password"`
		Paths    map[string]string `json:"paths"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	backupMu.Lock()
	defer backupMu.Unlock()
	data, err := os.ReadFile(s.uploadPath())
	if err != nil {
		writeErr(w, http.StatusBadRequest, "Choose the backup file again.")
		return
	}
	b, err := backup.Open(data, in.Password)
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	var c config.Config
	cfgData, err := b.Read("config.json")
	if err != nil || json.Unmarshal(cfgData, &c) != nil {
		writeErr(w, http.StatusBadRequest, "The backup has no readable settings.")
		return
	}
	_, ptrs := pathRefs(&c)
	for k, v := range in.Paths {
		if p, ok := ptrs[k]; ok {
			v = strings.TrimSpace(v)
			if v != "" && !filepath.IsAbs(v) {
				writeErr(w, http.StatusBadRequest, "Use full folder paths: "+v)
				return
			}
			*p = filepath.Clean(v)
			if v == "" {
				*p = ""
			}
		}
	}
	c.AuraSync.DBPath = "" // the database is restored into the data folder
	out, err := json.MarshalIndent(c, "", "  ")
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	if err := b.Stage(backup.PendingDir(s.dataDir()), out); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	_ = os.Remove(s.uploadPath())
	log.Printf("Restore: %s from %s is staged; restarting", b.Manifest.ServerName, b.Manifest.Created.Format(time.RFC3339))
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "restarting": s.OnServerAction != nil})
	if s.OnServerAction != nil {
		go func() {
			time.Sleep(500 * time.Millisecond)
			s.OnServerAction("restart")
		}()
	}
}
