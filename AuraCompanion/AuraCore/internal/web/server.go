// Package web delivers AuraCore's admin dashboard, setup wizard, REST APIs, and ARC remote WebSocket/SSE streams.
package web

import (
	"context"
	"embed"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/aurasync"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/database"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/debrid"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/network"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/remote"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/stream"
)

// The previous dashboard, kept unchanged at /legacy until the new one covers everything.
//
//go:embed index.html
var indexHTML []byte

// The current dashboard (ui/index.html, app.css, app.js), served at / and /ui/.
//
//go:embed ui
var uiFiles embed.FS

//go:embed setup.html
var setupHTML []byte

// Server represents the master HTTP server for AuraCore.
type Server struct {
	store          *config.Store
	db             *database.DB
	devices        *auth.DeviceManager
	providers      []debrid.Provider
	sessions       *auth.Sessions
	remoteHub      *remote.Hub
	home           *home.Service
	matter         MatterControl
	nest           nestStates
	streamEngine   *stream.Engine
	streamsRuntime *stream.Runtime
	TailscaleNode  *network.TailscaleNode
	AMC            *amc.Service
	AuraSync       *aurasync.Service

	Port           int
	Version        string
	OnShutdown     func()
	OnServerAction func(string)
	mu             sync.Mutex
}

func New(store *config.Store, db *database.DB, providers []debrid.Provider, managed ...*stream.Runtime) *Server {
	var runtime *stream.Runtime
	if len(managed) > 0 {
		runtime = managed[0]
	}
	s := &Server{
		store:          store,
		db:             db,
		devices:        auth.NewDeviceManager(store),
		providers:      providers,
		sessions:       auth.NewSessions(7 * 24 * time.Hour),
		remoteHub:      remote.NewHub(),
		streamEngine:   stream.NewEngine(store, db, runtime),
		streamsRuntime: runtime,
		home:           home.New(store),
	}
	// Cinema mode: Aura playback devices publish their state here; the home module reacts to it.
	s.startNestEvents()
	s.remoteHub.OnState(func(st remote.SessionState) {
		s.home.OnPlayback(st.DeviceID, st.IsPlaying, st.MediaID != "" || st.Title != "")
	})
	return s
}

func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()

	// Web UI Pages
	mux.HandleFunc("GET /{$}", s.serveIndex)
	mux.HandleFunc("GET /legacy", s.serveLegacy)
	if ui, err := fs.Sub(uiFiles, "ui"); err == nil {
		files := http.StripPrefix("/ui/", http.FileServerFS(ui))
		mux.HandleFunc("GET /ui/", func(w http.ResponseWriter, r *http.Request) {
			// Embedded files carry no modification time, so make browsers revalidate after an update.
			w.Header().Set("Cache-Control", "no-cache")
			files.ServeHTTP(w, r)
		})
	}
	mux.HandleFunc("GET /setup", s.serveSetup)

	// API Status & Setup
	mux.HandleFunc("GET /api/v1/state", s.state)
	mux.HandleFunc("POST /api/v1/setup", s.setup)
	mux.HandleFunc("POST /api/v1/login", s.login)
	mux.HandleFunc("POST /api/v1/logout", s.logout)

	// Admin API
	mux.Handle("GET /api/v1/settings", s.requireAdmin(s.getSettings))
	mux.Handle("PUT /api/v1/settings", s.requireAdmin(s.putSettings))
	mux.Handle("GET /api/v1/tailscale/status", s.requireAdmin(s.tailscaleStatus))
	mux.Handle("GET /api/v1/admin/aiostreams/test", s.requireAdmin(s.adminAIOStreamsTest))
	mux.Handle("GET /api/v1/admin/aiostreams/config", s.requireAdmin(s.getAdminAIOConfig))
	mux.Handle("GET /api/v1/admin/aiostreams/runtime", s.requireAdmin(s.getAIOStreamsRuntime))
	mux.Handle("PUT /api/v1/admin/aiostreams/config", s.requireAdmin(s.putAIOConfig))
	mux.Handle("POST /api/v1/admin/server/restart", s.requireAdmin(s.adminServerAction("restart")))
	mux.Handle("POST /api/v1/admin/server/quit", s.requireAdmin(s.adminServerAction("quit")))
	mux.Handle("POST /api/v1/devices/code", s.requireAdmin(s.adminNewCode))
	mux.Handle("GET /api/v1/logs", s.requireAdmin(s.getLogs))

	// AuraConnect Device Pairing API
	mux.HandleFunc("GET /api/v1/link/info", s.linkInfo)
	mux.HandleFunc("GET /api/link/info", s.linkInfo)
	mux.HandleFunc("POST /api/v1/link/claim", s.linkClaim)
	mux.HandleFunc("POST /api/link/claim", s.linkClaim)
	mux.Handle("POST /api/v1/link/invite", s.requireDevice(s.deviceNewCode))
	mux.Handle("GET /api/v1/link/me", s.requireDevice(s.linkMe))
	mux.Handle("GET /api/link/me", s.requireDevice(s.linkMe))

	// Delta Sync API & AuraSync Module
	if s.AuraSync != nil {
		s.AuraSync.SetAdminChecker(func(r *http.Request) bool {
			_, ok := s.loggedIn(r)
			return ok
		})
		s.AuraSync.RegisterRoutes(mux)
	} else {
		mux.Handle("GET /api/v1/sync", s.requireDevice(s.getSyncEvents))
		mux.Handle("POST /api/v1/sync/progress", s.requireDevice(s.postProgress))
	}

	// AuraStreams API
	mux.Handle("GET /api/v1/aiostreams/profile", s.requireDevice(s.aiostreamsProfile))
	mux.Handle("GET /api/v1/aiostreams/resolve", s.requireDevice(s.aiostreamsResolve))
	mux.Handle("GET /api/v1/aiostreams/config", s.requireDevice(s.getAIOConfig))
	mux.Handle("PUT /api/v1/aiostreams/config", s.requireAdmin(s.putAIOConfig))

	// Profiles & TMDB Rules API
	mux.Handle("GET /api/v1/profiles", s.requireProfileManager(s.listProfiles))
	mux.Handle("GET /api/v1/sync/manage/profiles", s.requireProfileManager(s.listManagedProfiles))
	mux.Handle("DELETE /api/v1/sync/manage/profiles/{id}", s.requireProfileManager(s.manageSyncProfile))
	mux.Handle("DELETE /api/v1/sync/manage/profiles/{id}/{operation}", s.requireProfileManager(s.manageSyncProfile))
	mux.Handle("POST /api/v1/sync/manage/profiles/{id}/restore", s.requireProfileManager(s.restoreDeletedSyncProfile))
	mux.Handle("POST /api/v1/sync/manage/merge", s.requireProfileManager(s.mergeSyncProfiles))
	mux.Handle("POST /api/v1/profiles", s.requireDevice(s.saveProfile))
	mux.Handle("PUT /api/v1/profiles/{id}", s.requireDevice(s.putProfile))
	mux.Handle("GET /api/v1/profiles/{id}/aiostreams", s.requireDevice(s.getProfileAIOStreams))
	mux.Handle("PUT /api/v1/profiles/{id}/aiostreams", s.requireDevice(s.putProfileAIOStreams))
	mux.Handle("GET /api/v1/profiles/{id}/tmdb_rules", s.requireDevice(s.getProfileTMDBRules))
	mux.Handle("PUT /api/v1/profiles/{id}/tmdb_rules", s.requireDevice(s.putProfileTMDBRules))

	// Smart home (Home Assistant) and cinema mode
	s.registerHomeRoutes(mux)

	// AuraRemote (ARC) Stream
	mux.Handle("GET /api/v1/remote/stream", s.requireDevice(s.remoteStream))
	mux.Handle("POST /api/v1/remote/command", s.requireDevice(s.remoteCommand))
	mux.Handle("POST /api/v1/remote/state", s.requireDevice(s.remotePublishState))

	// Embedded AMC Module
	if s.AMC != nil {
		s.AMC.RegisterRoutes(mux, s.requireDevice, s.requireAdmin, func(r *http.Request) config.Device {
			dev := deviceFrom(r)
			if dev.ID == "" {
				if _, ok := s.loggedIn(r); ok {
					return config.Device{
						ID:          "admin",
						Name:        "Administrator",
						Type:        "ADMIN",
						CanStream:   true,
						CanDownload: true,
						CanRemote:   true,
					}
				}
			}
			return dev
		}, func(r *http.Request) bool {
			_, ok := s.loggedIn(r)
			return ok
		})
	}

	return mux
}

// ---- UI Handlers ---------------------------------------------------------

func (s *Server) serveIndex(w http.ResponseWriter, r *http.Request) {
	if !s.store.Get().SetupComplete {
		http.Redirect(w, r, "/setup", http.StatusFound)
		return
	}
	page, err := uiFiles.ReadFile("ui/index.html")
	if err != nil {
		page = indexHTML
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.Write(page)
}

func (s *Server) serveLegacy(w http.ResponseWriter, r *http.Request) {
	if !s.store.Get().SetupComplete {
		http.Redirect(w, r, "/setup", http.StatusFound)
		return
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Write(indexHTML)
}

func (s *Server) serveSetup(w http.ResponseWriter, r *http.Request) {
	if s.store.Get().SetupComplete {
		http.Redirect(w, r, "/", http.StatusFound)
		return
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Write(setupHTML)
}

// ---- API Handlers --------------------------------------------------------

func (s *Server) state(w http.ResponseWriter, r *http.Request) {
	cfg := s.store.Get()
	tsActive := false
	if s.TailscaleNode != nil {
		tsActive = s.TailscaleNode.Status().Running
	}

	devs := make([]map[string]any, 0, len(cfg.Devices))
	for _, d := range cfg.Devices {
		devs = append(devs, map[string]any{
			"id":         d.ID,
			"name":       d.Name,
			"type":       d.Type,
			"paired_via": d.PairedVia,
		})
	}

	writeJSON(w, http.StatusOK, map[string]any{
		"server_id":        cfg.ServerID,
		"server_name":      cfg.ServerName,
		"setup_complete":   cfg.SetupComplete,
		"devices_count":    len(cfg.Devices),
		"devices":          devs,
		"tailscale_active": tsActive,
		"debrid_count":     len(cfg.Debrid),
		"version":          s.Version,
		"amc_active":       s.AMC != nil && cfg.AMC.Enabled,
		"aurasync_active":  s.AuraSync != nil && cfg.AuraSync.Enabled,
	})
}

type setupRequest struct {
	ServerName  string `json:"server_name"`
	Username    string `json:"username"`
	Password    string `json:"password"`
	MusicDir    string `json:"music_dir"`
	DownloadDir string `json:"download_dir"`
}

func (s *Server) setup(w http.ResponseWriter, r *http.Request) {
	if s.store.Get().SetupComplete {
		writeErr(w, http.StatusBadRequest, "Oppsett er allerede fullført.")
		return
	}
	var in setupRequest
	if !readJSON(w, r, &in) {
		return
	}
	if in.Username == "" || in.Password == "" {
		writeErr(w, http.StatusBadRequest, "Oppgi brukernavn og passord.")
		return
	}

	hash, salt, iter, err := auth.HashPassword(in.Password)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}

	_, err = s.store.Update(func(c *config.Config) error {
		c.ServerName = strings.TrimSpace(in.ServerName)
		if c.ServerName == "" {
			c.ServerName = "AuraCore"
		}
		c.Admin = &config.Admin{
			Username:     in.Username,
			PasswordHash: hash,
			Salt:         salt,
			Iterations:   iter,
		}
		c.MusicDir = in.MusicDir
		c.DownloadDir = in.DownloadDir
		c.SetupComplete = true
		return nil
	})
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}

	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

type loginRequest struct {
	Username string `json:"username"`
	Password string `json:"password"`
}

func (s *Server) login(w http.ResponseWriter, r *http.Request) {
	var in loginRequest
	if !readJSON(w, r, &in) {
		return
	}
	admin := s.store.Get().Admin
	if admin == nil || !auth.VerifyPassword(in.Password, admin.PasswordHash, admin.Salt, admin.Iterations) {
		writeErr(w, http.StatusUnauthorized, "Feil brukernavn eller passord.")
		return
	}

	sessID := s.sessions.Create()
	http.SetCookie(w, &http.Cookie{
		Name:     "auracore_session",
		Value:    sessID,
		Path:     "/",
		HttpOnly: true,
		SameSite: http.SameSiteStrictMode,
	})

	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) logout(w http.ResponseWriter, r *http.Request) {
	c, err := r.Cookie("auracore_session")
	if err == nil {
		s.sessions.Delete(c.Value)
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// ---- AuraConnect & Device APIs -------------------------------------------

func (s *Server) linkInfo(w http.ResponseWriter, r *http.Request) {
	cfg := s.store.Get()
	serverType := "CORE"
	if strings.HasPrefix(r.URL.Path, "/api/link") && !strings.HasPrefix(r.URL.Path, "/api/v1/link") {
		serverType = "SERVER"
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"server_id":   cfg.ServerID,
		"server_name": cfg.ServerName,
		"type":        serverType,
		"api":         1,
		"version":     s.Version,
	})
}

type claimRequest struct {
	Code     string `json:"code"`
	DeviceID string `json:"device_id"`
	Name     string `json:"name"`
	Type     string `json:"type"`
}

func (s *Server) linkClaim(w http.ResponseWriter, r *http.Request) {
	var in claimRequest
	if !readJSON(w, r, &in) {
		return
	}
	token, dev, err := s.devices.ClaimCode(in.Code, in.DeviceID, in.Name, in.Type)
	if err != nil {
		if errors.Is(err, auth.ErrBadCode) {
			writeJSON(w, http.StatusForbidden, map[string]string{
				"error":  "wrong_code",
				"detail": "Ugyldig eller utløpt paringskode.",
			})
			return
		}
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}

	cfg := s.store.Get()
	serverType := "CORE"
	if strings.HasPrefix(r.URL.Path, "/api/link") && !strings.HasPrefix(r.URL.Path, "/api/v1/link") {
		serverType = "SERVER"
	}

	writeJSON(w, http.StatusOK, map[string]any{
		"token": token,
		"server": map[string]any{
			"server_id":   cfg.ServerID,
			"server_name": cfg.ServerName,
			"type":        serverType,
			"api":         1,
			"version":     s.Version,
		},
		"device": map[string]any{
			"device_id":    dev.ID,
			"name":         dev.Name,
			"type":         dev.Type,
			"can_invite":   dev.CanInvite,
			"can_download": dev.CanDownload,
			"can_stream":   dev.CanStream,
			"can_remote":   dev.CanRemote,
		},
	})
}

func (s *Server) linkMe(w http.ResponseWriter, r *http.Request) {
	dev := deviceFrom(r)
	writeJSON(w, http.StatusOK, map[string]any{"device": dev})
}

func (s *Server) deviceNewCode(w http.ResponseWriter, r *http.Request) {
	dev := deviceFrom(r)
	if !dev.CanInvite {
		writeErr(w, http.StatusForbidden, "Enheten har ikke tilgang til å invitere.")
		return
	}
	code, err := s.devices.NewCode(dev.ID)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Kunne ikke generere enhetskode.")
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	writeJSON(w, http.StatusOK, code)
}

func (s *Server) adminNewCode(w http.ResponseWriter, r *http.Request) {
	code, err := s.devices.NewCode("admin")
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, code)
}

func (s *Server) getSettings(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.store.Get())
}

func (s *Server) putSettings(w http.ResponseWriter, r *http.Request) {
	var in config.Config
	if !readJSON(w, r, &in) {
		return
	}
	cfg, err := s.store.Update(func(c *config.Config) error {
		if in.ServerName != "" {
			c.ServerName = in.ServerName
		}
		c.MusicDir, c.MediaDir, c.DownloadDir = in.MusicDir, in.MediaDir, in.DownloadDir
		if in.Tailscale.AuthKey == "" && c.Tailscale.AuthKey != "" {
			in.Tailscale.AuthKey = c.Tailscale.AuthKey
		}
		c.Tailscale = in.Tailscale
		c.AIOStreams = in.AIOStreams
		if in.AMC.Indexer.APIKey == "" && c.AMC.Indexer.APIKey != "" {
			in.AMC.Indexer.APIKey = c.AMC.Indexer.APIKey
		}
		if in.AMC.Indexer.SlskdAPIKey == "" && c.AMC.Indexer.SlskdAPIKey != "" {
			in.AMC.Indexer.SlskdAPIKey = c.AMC.Indexer.SlskdAPIKey
		}
		c.AMC = in.AMC
		c.AuraSync = in.AuraSync
		if in.MusicQuality != "" {
			c.MusicQuality = in.MusicQuality
		}
		if in.SyncFrequency > 0 {
			c.SyncFrequency = in.SyncFrequency
		}
		c.SubtitlesEnabled = in.SubtitlesEnabled
		if in.StreamsMode != "" {
			c.StreamsMode = in.StreamsMode
		}
		c.EnableLocalSync = in.EnableLocalSync
		if in.AuraBox.DisplayOutput != "" {
			c.AuraBox = in.AuraBox
		}
		return nil
	})
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	if s.TailscaleNode != nil {
		_ = s.TailscaleNode.UpdateConfig(r.Context(), cfg.Tailscale, s.Handler())
	}
	writeJSON(w, http.StatusOK, cfg)
}

func (s *Server) getLogs(w http.ResponseWriter, r *http.Request) {
	logPath := filepath.Join(filepath.Dir(s.store.Path()), "auracore.log")
	b, err := os.ReadFile(logPath)
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"logs": "Ingen loggfil funnet enda."})
		return
	}
	lines := strings.Split(string(b), "\n")
	if len(lines) > 200 {
		lines = lines[len(lines)-200:]
	}
	writeJSON(w, http.StatusOK, map[string]any{"logs": strings.Join(lines, "\n")})
}

func (s *Server) tailscaleStatus(w http.ResponseWriter, r *http.Request) {
	if s.TailscaleNode == nil {
		writeJSON(w, http.StatusOK, map[string]any{"running": false, "error": "Tailscale modul ikke initialisert."})
		return
	}
	writeJSON(w, http.StatusOK, s.TailscaleNode.Status())
}

func (s *Server) adminServerAction(action string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if s.OnServerAction == nil {
			writeErr(w, http.StatusServiceUnavailable, "AuraCore server control is unavailable.")
			return
		}
		writeJSON(w, http.StatusAccepted, map[string]any{"ok": true, "action": action})
		go func() {
			time.Sleep(250 * time.Millisecond)
			s.OnServerAction(action)
		}()
	}
}

// ---- Delta Sync APIs -----------------------------------------------------

func (s *Server) getSyncEvents(w http.ResponseWriter, r *http.Request) {
	var since int64
	fmtS := r.URL.Query().Get("since")
	if fmtS != "" {
		fmt.Sscanf(fmtS, "%d", &since)
	}
	events, err := s.db.GetEventsSince(r.Context(), since)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"events": events})
}

func (s *Server) postProgress(w http.ResponseWriter, r *http.Request) {
	dev := deviceFrom(r)
	var p database.MediaProgress
	if !readJSON(w, r, &p) {
		return
	}
	if err := s.db.SaveProgress(r.Context(), dev.ID, p); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// ---- AIOStreams APIs -----------------------------------------------------

func (s *Server) aiostreamsProfile(w http.ResponseWriter, r *http.Request) {
	dev := deviceFrom(r)
	profile, err := s.streamEngine.GetDeviceSyncProfile(r.Context(), dev.ID)
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, profile)
}

func (s *Server) getAIOConfig(w http.ResponseWriter, r *http.Request) {
	aioCfg, err := s.db.GetAIOConfig(r.Context())
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	debridAccounts, _ := s.db.GetDebridAccounts(r.Context())
	writeJSON(w, http.StatusOK, map[string]any{
		"aiostreams":      publicAIOConfig(aioCfg),
		"debrid_accounts": publicDebridAccounts(debridAccounts),
	})
}

func (s *Server) getAdminAIOConfig(w http.ResponseWriter, r *http.Request) {
	aioCfg, err := s.db.GetAIOConfig(r.Context())
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	debridAccounts, _ := s.db.GetDebridAccounts(r.Context())
	public := publicAIOConfig(aioCfg)
	state, localURL := "not bundled", ""
	if s.streamsRuntime != nil {
		state, localURL = s.streamsRuntime.Status()
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"aiostreams":      public,
		"debrid_accounts": publicDebridAccounts(debridAccounts),
		"runtime":         map[string]any{"state": state, "local": localURL},
	})
}

func (s *Server) getAIOStreamsRuntime(w http.ResponseWriter, _ *http.Request) {
	state, localURL := "not bundled", ""
	if s.streamsRuntime != nil {
		state, localURL = s.streamsRuntime.Status()
	}
	writeJSON(w, http.StatusOK, map[string]any{"state": state, "local": localURL, "managed": true})
}

func publicDebridAccounts(accounts []database.DebridDBAccount) []map[string]any {
	result := make([]map[string]any, 0, len(accounts))
	for _, account := range accounts {
		result = append(result, map[string]any{
			"provider_id":  account.ProviderID,
			"enabled":      account.Enabled,
			"account_name": account.AccountName,
			"is_premium":   account.IsPremium,
			"configured":   strings.TrimSpace(account.APIKey) != "" || strings.TrimSpace(account.RefreshToken) != "",
		})
	}
	return result
}

type updateAIOConfigReq struct {
	AIOConfig             *database.AIOConfigDB      `json:"aiostreams"`
	Debrid                []database.DebridDBAccount `json:"debrid_accounts"`
	ClearUpstreamURL      bool                       `json:"clear_upstream_url"`
	ClearUpstreamUserData bool                       `json:"clear_upstream_user_data"`
}

func (s *Server) putAIOConfig(w http.ResponseWriter, r *http.Request) {
	var in updateAIOConfigReq
	if !readJSON(w, r, &in) {
		return
	}

	if in.AIOConfig != nil {
		current, err := s.db.GetAIOConfig(r.Context())
		if err != nil {
			writeErr(w, http.StatusInternalServerError, err.Error())
			return
		}
		updated := *in.AIOConfig
		if in.ClearUpstreamURL {
			updated.UpstreamURL = ""
		} else if updated.UpstreamURL == "" {
			updated.UpstreamURL = current.UpstreamURL
		}
		if updated.UpstreamUserData == "" {
			updated.UpstreamUserData = current.UpstreamUserData
		}
		if in.ClearUpstreamUserData {
			updated.UpstreamUserData = ""
		}
		if err := s.db.SaveAIOConfig(r.Context(), updated); err != nil {
			writeErr(w, http.StatusInternalServerError, err.Error())
			return
		}
	}

	for _, acc := range in.Debrid {
		_ = s.db.SaveDebridAccount(r.Context(), acc)
	}

	s.getAdminAIOConfig(w, r)
}

func publicAIOConfig(cfg *database.AIOConfigDB) map[string]any {
	if cfg == nil {
		return map[string]any{}
	}
	return map[string]any{
		"enabled":                cfg.Enabled,
		"sync_on_pairing":        cfg.SyncOnPairing,
		"max_resolution":         cfg.MaxResolution,
		"preferred_audio":        cfg.PreferredAudio,
		"preferred_subtitles":    cfg.PreferredSubtitles,
		"enabled_scrapers":       cfg.EnabledScrapers,
		"sorter_keys":            cfg.SorterKeys,
		"filter_dupes":           cfg.FilterDupes,
		"has_upstream_url":       strings.TrimSpace(cfg.UpstreamURL) != "",
		"has_upstream_user_data": strings.TrimSpace(cfg.UpstreamUserData) != "",
		"updated_at":             cfg.UpdatedAt,
	}
}

func (s *Server) aiostreamsResolve(w http.ResponseWriter, r *http.Request) {
	mediaID := r.URL.Query().Get("media_id")
	profileID := r.URL.Query().Get("profile_id")
	imdbID := r.URL.Query().Get("imdb_id")
	preferredAudio := r.URL.Query().Get("preferred_audio")
	preferredSubtitles := r.URL.Query().Get("preferred_subtitles")
	if mediaID == "" {
		writeErr(w, http.StatusBadRequest, "Skriv inn media_id.")
		return
	}
	streams, err := s.streamEngine.ResolveStreamsForProfileWithPreferences(r.Context(), mediaID, profileID, preferredAudio, preferredSubtitles, imdbID)
	if err != nil {
		if errors.Is(err, stream.ErrRestricted) {
			writeErr(w, http.StatusForbidden, err.Error())
			return
		}
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"streams": streams})
}

// ---- User Profiles & TMDB Rules APIs --------------------------------------

func (s *Server) listProfiles(w http.ResponseWriter, r *http.Request) {
	profiles, err := s.db.GetUserProfiles(r.Context())
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	if s.AuraSync != nil {
		aliases, err := s.AuraSync.ProfileAliases(r.Context())
		if err != nil {
			writeErr(w, 500, "Kunne ikke lese profilkoblinger.")
			return
		}
		active := profiles[:0]
		for _, profile := range profiles {
			if _, retired := aliases[profile.ProfileID]; !retired {
				active = append(active, profile)
			}
		}
		profiles = active
	}
	writeJSON(w, http.StatusOK, map[string]any{"profiles": profiles})
}

func (s *Server) saveProfile(w http.ResponseWriter, r *http.Request) {
	var in database.UserProfile
	if !readJSON(w, r, &in) {
		return
	}
	if in.ProfileID == "" {
		writeErr(w, http.StatusBadRequest, "Mangler profile_id")
		return
	}
	if !s.activeSyncProfile(w, r, in.ProfileID) {
		return
	}
	if err := s.db.SaveUserProfile(r.Context(), in); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "profile": in})
}

// putProfile lets clients idempotently create or update a profile before
// reading/writing its profile-scoped AuraStreams and TMDB settings.
func (s *Server) putProfile(w http.ResponseWriter, r *http.Request) {
	profileID := strings.TrimSpace(r.PathValue("id"))
	if profileID == "" || profileID == "me" || profileID == "default" {
		profileID = "p_admin"
	}
	var in database.UserProfile
	if !readJSON(w, r, &in) {
		return
	}
	in.ProfileID = profileID
	if strings.TrimSpace(in.Name) == "" {
		in.Name = profileID
	}
	if len(in.Name) > 80 {
		in.Name = in.Name[:80]
	}
	if !s.activeSyncProfile(w, r, in.ProfileID) {
		return
	}
	if err := s.db.SaveUserProfile(r.Context(), in); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "profile": in})
}

func (s *Server) getProfileAIOStreams(w http.ResponseWriter, r *http.Request) {
	profileID := strings.TrimSpace(r.PathValue("id"))
	if profileID == "" || profileID == "me" || profileID == "default" {
		profileID = "p_admin"
	}
	prefs, err := s.db.GetProfileAIOPrefs(r.Context(), profileID)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, prefs)
}

func (s *Server) putProfileAIOStreams(w http.ResponseWriter, r *http.Request) {
	profileID := strings.TrimSpace(r.PathValue("id"))
	if profileID == "" || profileID == "me" || profileID == "default" {
		profileID = "p_admin"
	}
	var in database.ProfileAIOStreamPrefs
	if !readJSON(w, r, &in) {
		return
	}
	in.ProfileID = profileID
	if err := s.db.SaveProfileAIOPrefs(r.Context(), in); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, in)
}

func (s *Server) getProfileTMDBRules(w http.ResponseWriter, r *http.Request) {
	profileID := strings.TrimSpace(r.PathValue("id"))
	if profileID == "" || profileID == "me" || profileID == "default" {
		profileID = "p_admin"
	}
	rules, err := s.db.GetProfileTMDBRules(r.Context(), profileID)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, rules)
}

func (s *Server) putProfileTMDBRules(w http.ResponseWriter, r *http.Request) {
	profileID := strings.TrimSpace(r.PathValue("id"))
	if profileID == "" || profileID == "me" || profileID == "default" {
		profileID = "p_admin"
	}
	var in database.ProfileTMDBRules
	if !readJSON(w, r, &in) {
		return
	}
	in.ProfileID = profileID
	if err := s.db.SaveProfileTMDBRules(r.Context(), in); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, in)
}

func (s *Server) adminAIOStreamsTest(w http.ResponseWriter, r *http.Request) {
	mediaID := strings.TrimSpace(r.URL.Query().Get("media_id"))
	imdbID := strings.TrimSpace(r.URL.Query().Get("imdb_id"))
	if mediaID == "" {
		mediaID = "tmdb:movie:550"
	}
	streams, err := s.streamEngine.ResolveStreams(r.Context(), mediaID, imdbID)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	aioCfg, _ := s.db.GetAIOConfig(r.Context())
	cfg := s.store.Get()
	activeDebrid := []string{}
	for id, acc := range cfg.Debrid {
		if acc.Enabled && acc.Token != "" {
			activeDebrid = append(activeDebrid, id)
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"media_id":         mediaID,
		"aiostreams":       publicAIOConfig(aioCfg),
		"active_debrid":    activeDebrid,
		"resolved_streams": streams,
	})
}

// ---- AuraRemote (ARC) APIs -----------------------------------------------

func (s *Server) remoteStream(w http.ResponseWriter, r *http.Request) {
	dev := deviceFrom(r)
	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Connection", "keep-alive")

	ch := s.remoteHub.Subscribe(dev.ID)
	flusher, ok := w.(http.Flusher)
	if !ok {
		writeErr(w, http.StatusInternalServerError, "Streaming unsupported")
		return
	}

	for {
		select {
		case <-r.Context().Done():
			return
		case msg := <-ch:
			w.Write([]byte("data: "))
			w.Write(msg)
			w.Write([]byte("\n\n"))
			flusher.Flush()
		}
	}
}

func (s *Server) remotePublishState(w http.ResponseWriter, r *http.Request) {
	dev := deviceFrom(r)
	var state remote.SessionState
	if !readJSON(w, r, &state) {
		return
	}
	state.DeviceID = dev.ID
	state.DeviceName = dev.Name
	if err := s.remoteHub.PublishState(state); err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) remoteCommand(w http.ResponseWriter, r *http.Request) {
	dev := deviceFrom(r)
	var cmd remote.RemoteCommand
	if !readJSON(w, r, &cmd) {
		return
	}
	cmd.SenderDeviceID = dev.ID
	if err := s.remoteHub.SendCommand(cmd); err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// ---- Middleware & Helpers ------------------------------------------------

type contextKey string

const deviceKey contextKey = "device"

func (s *Server) loggedIn(r *http.Request) (string, bool) {
	c, err := r.Cookie("auracore_session")
	if err == nil && s.sessions.Valid(c.Value) {
		return c.Value, true
	}
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		host = r.RemoteAddr
	}
	if host == "127.0.0.1" || host == "::1" || host == "localhost" || strings.HasPrefix(r.Host, "localhost:") || strings.HasPrefix(r.Host, "127.0.0.1:") {
		return "local", true
	}
	return "", false
}

func (s *Server) requireAdmin(h http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if _, ok := s.loggedIn(r); !ok {
			writeErr(w, http.StatusUnauthorized, "Du må logge inn.")
			return
		}
		h(w, r)
	})
}

func (s *Server) requireDevice(h http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		token := auth.BearerToken(r)
		dev, ok := s.devices.AuthenticateToken(token)
		if !ok {
			writeJSON(w, http.StatusUnauthorized, map[string]string{
				"error":  "unpaired",
				"detail": "Du må koble til enheten via AuraCore.",
			})
			return
		}
		r = r.WithContext(context.WithValue(r.Context(), deviceKey, dev))
		h(w, r)
	})
}

func deviceFrom(r *http.Request) config.Device {
	dev, _ := r.Context().Value(deviceKey).(config.Device)
	return dev
}

func readJSON(w http.ResponseWriter, r *http.Request, v any) bool {
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<16)).Decode(v); err != nil {
		writeErr(w, http.StatusBadRequest, "Ugyldig JSON.")
		return false
	}
	return true
}

func writeErr(w http.ResponseWriter, status int, msg string) {
	writeJSON(w, status, map[string]string{"error": msg})
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	json.NewEncoder(w).Encode(v)
}
