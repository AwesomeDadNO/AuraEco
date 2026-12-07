// Package web delivers AuraCore's admin dashboard, setup wizard, REST APIs, and ARC remote WebSocket/SSE streams.
package web

import (
	"context"
	"embed"
	"encoding/json"
	"errors"
	"io/fs"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auraconnect"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/automate"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/core"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/database"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/energy"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/guard"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/info"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/jarvis"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/liveguard"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/media"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/network"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/remote"
)

// The current dashboard (ui/index.html, app.css, app.js), served at / and /ui/.
//
//go:embed ui
var uiFiles embed.FS

//go:embed setup.html
var setupHTML []byte

// Server represents the master HTTP server for AuraCore.
type Server struct {
	codePairs            codePairState
	EnableHTTPS          func() error
	tlsStartupError      string
	GuardDeviceHTTPS     *liveguard.DeviceHTTPS
	GuardPairingHTTPS    *liveguard.PairingHTTPS
	store                *config.Store
	db                   *database.DB
	devices              *auth.DeviceManager
	sessions             *auth.Sessions
	remoteHub            *remote.Hub
	kernel               *core.Kernel // event log, home model, modules (nil in tests that do not need it)
	automationsMu        sync.Mutex
	twoFA                twoFactorState
	automations          *automate.Engine // while AuraHome runs
	dns                  dnsState         // AuraGuard's DNS filter
	home                 *home.Service
	matter               MatterControl
	bridge               BridgeControl
	bridgeState          bridgeState
	guard                *guard.Guard
	jarvis               atomic.Pointer[jarvis.Supervisor]
	jarvisAgent          atomic.Pointer[jarvis.Agent]
	seen                 *deviceSeen
	nest                 nestStates
	tailnet              tailnetState
	energy               *energy.Service
	info                 *info.Service
	media                *media.Service
	TailscaleNode        *network.TailscaleNode
	TailnetAdvertisement func() string
	AMC                  *amc.Service
	// root is the whole handler, so an AuraConnect operation is carried out exactly as its route would be.
	root        atomic.Pointer[http.Handler]
	photos      photoStore
	AuraConnect *auraconnect.Hub

	Port                    int
	TLSPort                 int    // HTTPS on the home network (0: off)
	TLSPin                  string // base64 SHA-256 of AuraCore\'s public key, which devices pin
	Version                 string
	OnShutdown              func()
	OnServerAction          func(string)
	maintenanceBackupActive atomic.Bool
	mu                      sync.Mutex
}

// New makes the web server. g is AuraGuard, opened before the settings (it decrypts them); nil makes one
// without encryption (tests).
func New(store *config.Store, db *database.DB, g *guard.Guard) *Server {
	if g == nil {
		g = guard.New()
	}
	s := &Server{
		store:     store,
		db:        db,
		devices:   auth.NewDeviceManager(store),
		sessions:  auth.NewSessions(7 * 24 * time.Hour),
		remoteHub: remote.NewHub(),
		guard:     g,
		seen:      newDeviceSeen(),
		home:      home.New(store),
		energy:    energy.New(store),
		info:      info.New(store),
		media:     media.New(store, filepath.Dir(store.Path())),
	}
	go s.runBackups(context.Background())
	s.startCore()
	if s.kernel == nil { // no database: films and TV still work, without the module switch
		go s.media.Run(context.Background())
	}
	// Cinema mode: Aura playback devices publish their state here; AuraHome reacts to it when it is on.
	s.remoteHub.OnState(func(st remote.SessionState) {
		if s.kernel == nil || s.kernel.Enabled("home") {
			s.home.OnPlayback(st.DeviceID, st.IsPlaying, st.MediaID != "" || st.Title != "")
		}
		s.reportPlayback(st)
	})
	return s
}

func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()

	// Web UI Pages
	mux.HandleFunc("GET /{$}", s.serveIndex)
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
	// Unified AuraConnect Hub API (/api/auraconnect/hello, /snapshot, /dispatch, /stream)
	if s.AuraConnect != nil {
		s.AuraConnect.SetAuthorizer(s.authorizeAuraConnect)
		syncMux := http.NewServeMux()
		s.AuraConnect.RegisterRoutes(syncMux)
		mux.Handle("/api/auraconnect/", s.guardedSyncRoute(syncMux))
	}
	mux.HandleFunc("GET /api/v1/photos", s.photosList)
	mux.HandleFunc("GET /api/v1/photos/sorted", s.photosSorted)
	mux.HandleFunc("POST /api/v1/photos", s.photoUpload)
	mux.HandleFunc("GET /api/v1/photos/{id}", s.photoFile)
	mux.HandleFunc("DELETE /api/v1/photos/{id}", s.photoDelete)
	mux.HandleFunc("GET /api/v1/photos/{id}/thumb", s.photoThumb)
	mux.HandleFunc("PUT /api/v1/photos/{id}/thumb", s.photoPutThumb)
	mux.HandleFunc("GET /api/v1/photo-links/{profile}/{id}", s.photoLink(false))
	mux.HandleFunc("GET /api/v1/photo-links/{profile}/{id}/thumb", s.photoLink(true))
	mux.Handle("GET /api/v1/system/status", s.requireAdmin(s.getSystemStatus))
	mux.Handle("GET /api/v1/jarvis/reviews", s.requireAdmin(s.jarvisReviews))
	mux.Handle("GET /api/v1/jarvis/intel", s.requireAdmin(s.jarvisIntel))
	mux.Handle("GET /api/v1/jarvis/stream", s.requireAdmin(s.jarvisStream))
	mux.Handle("GET /api/v1/jarvis/terminal", s.requireAdmin(s.jarvisTerminal))
	mux.Handle("POST /api/v1/jarvis/patches/{id}", s.requireAdmin(s.jarvisPatchDecision))
	mux.Handle("GET /api/v1/jarvis", s.requireAdmin(s.getJarvis))
	mux.Handle("GET /api/v1/jarvis/page", s.requireAdmin(s.jarvisPage))
	mux.Handle("POST /api/v1/jarvis", s.requireAdmin(s.controlJarvis))
	mux.HandleFunc("POST /api/v1/setup", s.setup)
	mux.HandleFunc("POST /api/v1/login", s.login)
	mux.HandleFunc("POST /api/v1/logout", s.logout)
	mux.Handle("POST /api/v1/admin/2fa/start", s.requireAdmin(s.twoFactorStart))
	mux.Handle("POST /api/v1/admin/2fa/confirm", s.requireAdmin(s.twoFactorConfirm))
	mux.Handle("POST /api/v1/admin/2fa/off", s.requireAdmin(s.twoFactorOff))
	mux.Handle("GET /api/v1/admin/upload", s.requireAdmin(s.getUploadTargets))
	mux.Handle("PUT /api/v1/admin/upload", s.requireAdmin(s.uploadFile))

	// Admin API
	mux.Handle("GET /api/v1/settings", s.requireAdmin(s.getSettings))
	mux.Handle("GET /api/v1/dashboard", s.requireAdmin(s.getDashboard))
	mux.Handle("PUT /api/v1/dashboard", s.requireAdmin(s.putDashboard))
	mux.Handle("PUT /api/v1/settings", s.requireAdmin(s.putSettings))
	mux.Handle("GET /api/v1/tailscale/status", s.requireAdmin(s.tailscaleStatus))
	mux.Handle("POST /api/v1/admin/tailscale/oauth/test", s.requireAdmin(s.tailnetOAuthTest))
	mux.Handle("POST /api/v1/tailnet/join", s.requireDevice(s.tailnetJoin))
	mux.Handle("GET /api/v1/link/auraguard", s.requireDevice(s.guardConnectionStatus))
	mux.Handle("POST /api/v1/link/auraguard/enroll", s.requireDevice(s.selfGuardEnrollment))
	mux.Handle("POST /api/v1/link/apps", s.requireDevice(s.registerSiblingApp))
	mux.Handle("PUT /api/v1/link/auraguard", s.requireDevice(s.setConnectionGuard))
	mux.Handle("GET /api/v1/admin/tailnet/devices", s.requireAdmin(s.adminTailnetDevices))
	mux.Handle("DELETE /api/v1/admin/tailnet/devices/{id}", s.requireAdmin(s.adminTailnetDelete))
	mux.Handle("POST /api/v1/admin/devices/{id}/tailnet", s.requireAdmin(s.adminDeviceTailnet))
	mux.Handle("PUT /api/v1/admin/devices/{id}/profiles", s.requireAdmin(s.adminDeviceProfiles))
	mux.Handle("POST /api/v1/admin/devices/{id}/auraguard/offer", s.requireAdmin(s.offerGuardPairing))
	mux.Handle("DELETE /api/v1/admin/devices/{id}", s.requireAdmin(s.adminDeviceRemove))
	mux.Handle("POST /api/v1/admin/server/restart", s.requireAdmin(s.adminServerAction("restart")))
	mux.Handle("POST /api/v1/admin/server/quit", s.requireAdmin(s.adminServerAction("quit")))
	mux.Handle("POST /api/v1/devices/code", s.requireAdmin(s.adminNewCode))
	mux.Handle("GET /api/v1/logs", s.requireAdmin(s.getLogs))

	// AuraConnect Device Pairing API
	mux.HandleFunc("GET /api/v1/link/info", s.linkInfo)
	mux.HandleFunc("GET /api/link/info", s.linkInfo)
	mux.HandleFunc("POST /api/v1/link/code/start", s.codePairStart)
	mux.HandleFunc("POST /api/v1/link/code/finish", s.codePairFinish)
	mux.HandleFunc("POST /api/v1/link/claim", s.linkClaim)
	mux.HandleFunc("POST /api/link/claim", s.linkClaim)
	mux.Handle("POST /api/v1/link/invite", s.requireDevice(s.deviceNewCode))
	mux.Handle("GET /api/v1/link/me", s.requireDevice(s.linkMe))
	mux.Handle("DELETE /api/v1/link/me", s.requireDevice(s.deviceUnpair))
	mux.Handle("DELETE /api/link/me", s.requireDevice(s.deviceUnpair))
	mux.Handle("GET /api/link/me", s.requireDevice(s.linkMe))
	mux.Handle("GET /api/v1/link/devices", s.requireDevice(s.linkDevices))

	// Profiles & TMDB Rules API
	mux.Handle("GET /api/v1/profiles/{id}/state", s.requireProfileReader(s.profileContent))
	mux.Handle("GET /api/v1/profiles", s.requireProfileReader(s.listProfiles))
	mux.Handle("POST /api/v1/profiles", s.requireProfileManager(s.saveProfile))
	mux.Handle("PUT /api/v1/profiles/{id}", s.requireProfileManager(s.putProfile))
	mux.Handle("GET /api/v1/profiles/{id}/tmdb_rules", s.requireProfileReader(s.getProfileTMDBRules))
	mux.Handle("PUT /api/v1/profiles/{id}/tmdb_rules", s.requireProfileManager(s.putProfileTMDBRules))

	// Smart home (Home Assistant) and cinema mode
	s.registerInfoRoutes(mux)
	s.registerFolderRoutes(mux)
	s.registerSecurityRoutes(mux)
	s.registerCoreRoutes(mux)
	s.registerBackupRoutes(mux)
	s.registerMaintenance(mux)

	// AuraRemote (ARC) Stream
	mux.Handle("GET /api/v1/remote/devices", s.requireDevice(s.guardedRemoteDevices))
	mux.Handle("GET /api/v1/remote/stream", s.requireDevice(s.remoteStream))
	mux.Handle("POST /api/v1/remote/command", s.requireDevice(s.remoteCommand))
	mux.Handle("POST /api/v1/remote/state", s.requireDevice(s.remotePublishState))

	// Embedded AMC Module
	if s.AMC != nil {
		s.AMC.RegisterRoutes(gatedMux{mux, s.mediaOn}, s.requireDevice, s.requireAdmin, func(r *http.Request) config.Device {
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

	var root http.Handler = securityHeaders(s.enforceDeviceGuard(mux))
	s.root.Store(&root)
	return root
}

// ---- UI Handlers ---------------------------------------------------------

func (s *Server) serveIndex(w http.ResponseWriter, r *http.Request) {
	if !s.store.Get().SetupComplete {
		http.Redirect(w, r, "/setup", http.StatusFound)
		return
	}
	page, err := uiFiles.ReadFile("ui/index.html")
	if err != nil {
		http.Error(w, "dashboard missing", http.StatusInternalServerError)
		return
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Security-Policy", adminPagePolicy)
	w.Write(s.versioned(page))
}

// versioned adds AuraCore's version to the page's script and style addresses, so a browser never keeps
// running the old ones after an update.
func (s *Server) versioned(page []byte) []byte {
	v := "?v=" + url.QueryEscape(s.Version)
	out := string(page)
	for _, f := range []string{"/ui/app.css", "/ui/app.js", "/ui/i18n.js", "/ui/setup.js"} {
		out = strings.ReplaceAll(out, `"`+f+`"`, `"`+f+v+`"`)
	}
	return []byte(out)
}

func (s *Server) serveSetup(w http.ResponseWriter, r *http.Request) {
	if s.store.Get().SetupComplete {
		http.Redirect(w, r, "/", http.StatusFound)
		return
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Security-Policy", adminPagePolicy)
	w.Write(s.versioned(setupHTML))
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
		tag, _ := config.TailnetDeviceTag(d)
		devs = append(devs, map[string]any{
			"id":          d.ID,
			"name":        d.Name,
			"type":        d.Type,
			"platform":    d.Platform,
			"tailnet_tag": tag,
			"paired_via":  d.PairedVia,
		})
	}

	writeJSON(w, http.StatusOK, map[string]any{
		"server_id":          cfg.ServerID,
		"server_name":        cfg.ServerName,
		"setup_complete":     cfg.SetupComplete,
		"devices_count":      len(cfg.Devices),
		"devices":            devs,
		"tailscale_active":   tsActive,
		"version":            s.Version,
		"amc_active":         s.AMC != nil && cfg.AMC.Enabled,
		"auraconnect_active": s.AuraConnect != nil,
		"auraguard_pairing":  s.GuardPairingHTTPS != nil,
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
		writeErr(w, http.StatusBadRequest, "Setup is already done.")
		return
	}
	if crossSite(r) { // a web page on another site must never set up the admin account
		writeErr(w, http.StatusForbidden, "Refused: the request came from another site.")
		return
	}
	var in setupRequest
	if !readJSON(w, r, &in) {
		return
	}
	if in.Username == "" || in.Password == "" {
		writeErr(w, http.StatusBadRequest, "Enter a user name and a password.")
		return
	}
	if len(in.Password) < 8 {
		writeErr(w, http.StatusBadRequest, "The password needs at least 8 characters.")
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
	Code     string `json:"code"` // the authenticator code (or a recovery code) when two-factor is on
}

func (s *Server) login(w http.ResponseWriter, r *http.Request) {
	var in loginRequest
	if !readJSON(w, r, &in) {
		return
	}
	ip := clientIP(r)
	if wait := s.guard.LockedFor("login:" + ip); wait > 0 {
		writeJSON(w, http.StatusTooManyRequests, map[string]string{"error": "too_many_attempts",
			"detail": "Too many wrong passwords. Try again in " + wait.String() + "."})
		return
	}
	admin := s.store.Get().Admin
	if admin == nil || !strings.EqualFold(strings.TrimSpace(in.Username), admin.Username) || !auth.VerifyPassword(in.Password, admin.PasswordHash, admin.Salt, admin.Iterations) {
		s.guard.Record("login_failed", ip, "user "+strconv.Quote(truncate(in.Username, 40)))
		if s.guard.Fail("login:"+ip, 5, time.Minute) {
			s.guard.Record("login_locked", ip, "after 5 wrong passwords")
		}
		writeErr(w, http.StatusUnauthorized, "Wrong user name or password.")
		return
	}
	if !s.secondFactor(w, admin, in.Code, ip) {
		return
	}

	s.guard.Succeed("login:" + clientIP(r))
	sessID := s.sessions.Create()
	http.SetCookie(w, &http.Cookie{
		Name:     "auracore_session",
		Value:    sessID,
		Path:     "/",
		HttpOnly: true,
		Secure:   r.TLS != nil,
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

func (s *Server) advertisedTailnet() string {
	if s.TailnetAdvertisement != nil {
		return network.DiscoveryTailnetAddress(s.TailnetAdvertisement())
	}
	if s.TailscaleNode == nil {
		return ""
	}
	return network.DiscoveryTailnetAddress(s.TailscaleNode.Address())
}

func (s *Server) linkInfo(w http.ResponseWriter, r *http.Request) {
	cfg := s.store.Get()
	serverType := "CORE"
	if strings.HasPrefix(r.URL.Path, "/api/link") && !strings.HasPrefix(r.URL.Path, "/api/v1/link") {
		serverType = "SERVER"
	}
	info := map[string]any{
		"application": "auracore",
		"server_id":   cfg.ServerID,
		"server_name": cfg.ServerName,
		"type":        serverType,
		"api":         1,
		"version":     s.Version,
		"tls":         s.tlsInfo(),
	}
	if endpoint := s.advertisedTailnet(); endpoint != "" {
		info["tailscale_url"] = endpoint
	}
	writeJSON(w, http.StatusOK, info)
}

type claimRequest struct {
	Application string `json:"application"`
	Platform    string `json:"platform"`
	GuardEnroll bool   `json:"guard_enroll"`
	Code        string `json:"code"`
	DeviceID    string `json:"device_id"`
	Name        string `json:"name"`
	Type        string `json:"type"`
}

func (s *Server) linkClaim(w http.ResponseWriter, r *http.Request) {
	if !encrypted(r) && s.store.Get().Security.RequireTLS {
		writeJSON(w, http.StatusUpgradeRequired, map[string]any{"error": "tls_required", "tls": s.tlsInfo()})
		return
	}
	var in claimRequest
	if !readJSON(w, r, &in) {
		return
	}
	ip := clientIP(r)
	if wait := s.guard.LockedFor("claim:" + ip); wait > 0 {
		writeJSON(w, http.StatusTooManyRequests, map[string]string{"error": "too_many_attempts",
			"detail": "Too many wrong pairing codes. Try again in " + wait.String() + "."})
		return
	}
	token, dev, err := s.devices.ClaimCode(in.Code, in.DeviceID, in.Name, in.Type, in.Application, in.Platform)
	if err != nil {
		if errors.Is(err, auth.ErrBadCode) {
			// A six-digit code can be guessed with enough tries: lock the address out, and cancel every open
			// code when wrong codes come from many addresses at once.
			s.guard.Record("pairing_failed", ip, "wrong code")
			if s.guard.Fail("claim:"+ip, 8, 5*time.Minute) {
				s.guard.Record("pairing_locked", ip, "after 8 wrong codes")
			}
			if s.guard.TooManyClaims() {
				s.devices.CancelCodes()
				s.guard.Record("codes_cancelled", ip, "30 wrong codes in 10 minutes; make a new code")
			}
			writeJSON(w, http.StatusForbidden, map[string]string{
				"error":  "wrong_code",
				"detail": "The pairing code is wrong or has expired.",
			})
			return
		}
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}

	s.emit(core.Event{Source: "core", Kind: "link.paired", Subject: dev.ID, Data: map[string]any{"name": dev.Name, "type": dev.Type}})
	cfg := s.store.Get()
	serverType := "CORE"
	if strings.HasPrefix(r.URL.Path, "/api/link") && !strings.HasPrefix(r.URL.Path, "/api/v1/link") {
		serverType = "SERVER"
	}

	response := map[string]any{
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
	}
	w.Header().Set("Cache-Control", "no-store")
	if in.GuardEnroll && r.TLS != nil && s.GuardPairingHTTPS != nil {
		if offer, err := s.GuardPairingHTTPS.Offer(dev.ID); err == nil {
			response["guard_offer"] = offer
		}
	}
	if endpoint := s.advertisedTailnet(); endpoint != "" {
		response["tailscale_url"] = endpoint
	}
	writeJSON(w, http.StatusOK, response)
}

func (s *Server) linkMe(w http.ResponseWriter, r *http.Request) {
	dev := deviceFrom(r)
	writeJSON(w, http.StatusOK, map[string]any{"device": dev})
}

func (s *Server) deviceNewCode(w http.ResponseWriter, r *http.Request) {
	dev := deviceFrom(r)
	if !dev.CanInvite {
		writeErr(w, http.StatusForbidden, "This device may not invite others.")
		return
	}
	code, err := s.devices.NewCode(dev.ID)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Could not make a pairing code.")
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	s.writePairingCode(w, r, &code)
}

func (s *Server) adminNewCode(w http.ResponseWriter, r *http.Request) {
	code, err := s.devices.NewAdminCode()
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	s.writePairingCode(w, r, &code)
}

func (s *Server) getSettings(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, viewSettings(s.store.Get()))
}

func (s *Server) putSettings(w http.ResponseWriter, r *http.Request) {
	var in config.Config
	if !readJSON(w, r, &in) {
		return
	}
	before := s.store.Get().Tailscale
	cfg, err := s.store.Update(func(c *config.Config) error {
		if in.ServerName != "" {
			c.ServerName = in.ServerName
		}
		c.MusicDir, c.MediaDir, c.DownloadDir = in.MusicDir, in.MediaDir, in.DownloadDir
		if in.Tailscale.AuthKey == "" && c.Tailscale.AuthKey != "" {
			in.Tailscale.AuthKey = c.Tailscale.AuthKey
		}
		if in.Tailscale.OAuthClientSecret == "" && c.Tailscale.OAuthClientSecret != "" {
			in.Tailscale.OAuthClientSecret = c.Tailscale.OAuthClientSecret
		}
		c.Tailscale = in.Tailscale
		c.AMC = in.AMC
		c.AuraSync = in.AuraSync
		if in.MusicQuality != "" {
			c.MusicQuality = in.MusicQuality
		}
		if in.SyncFrequency > 0 {
			c.SyncFrequency = in.SyncFrequency
		}
		c.SubtitlesEnabled = in.SubtitlesEnabled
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
	// Restart the tailnet node only when its own settings changed: a restart drops remote devices for a moment.
	after := cfg.Tailscale
	if s.TailscaleNode != nil && (before.Enabled != after.Enabled || before.Hostname != after.Hostname ||
		before.AuthKey != after.AuthKey || before.HTTPS != after.HTTPS) {
		if err := s.TailscaleNode.UpdateConfig(r.Context(), cfg.Tailscale, s.Handler()); err != nil {
			_, _ = s.store.Update(func(c *config.Config) error { c.Tailscale = before; return nil })
			writeErr(w, http.StatusConflict, err.Error())
			return
		}
	}
	writeJSON(w, http.StatusOK, viewSettings(cfg))
}

func (s *Server) getLogs(w http.ResponseWriter, r *http.Request) {
	logPath := filepath.Join(filepath.Dir(s.store.Path()), "auracore.log")
	b, err := os.ReadFile(logPath)
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"logs": "No log file yet."})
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
		writeJSON(w, http.StatusOK, map[string]any{"running": false, "error": "The Tailscale module is not started."})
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

// ---- User Profiles & TMDB Rules APIs --------------------------------------

func (s *Server) listProfiles(w http.ResponseWriter, r *http.Request) {
	profiles, err := s.db.GetUserProfiles(r.Context())
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	visible := make([]database.UserProfile, 0, len(profiles))
	for _, p := range profiles {
		if canReadProfile(r, p.ProfileID) {
			visible = append(visible, p)
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"profiles": visible})
}

func (s *Server) saveProfile(w http.ResponseWriter, r *http.Request) {
	var in database.UserProfile
	if !readJSON(w, r, &in) {
		return
	}
	if in.ProfileID == "" {
		writeErr(w, http.StatusBadRequest, "profile_id is missing")
		return
	}
	if err := s.db.SaveUserProfile(r.Context(), in); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "profile": in})
}

// putProfile lets clients idempotently create or update a profile before
// reading/writing its profile-scoped TMDB settings.
func (s *Server) putProfile(w http.ResponseWriter, r *http.Request) {
	profileID := strings.TrimSpace(r.PathValue("id"))
	if profileID == "" || profileID == "me" || profileID == "default" {
		profileID = auraconnect.MainProfile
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
	if err := s.db.SaveUserProfile(r.Context(), in); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "profile": in})
}

func (s *Server) getProfileTMDBRules(w http.ResponseWriter, r *http.Request) {
	profileID := strings.TrimSpace(r.PathValue("id"))
	if profileID == "" || profileID == "me" || profileID == "default" {
		profileID = "p_admin"
	}
	if !canReadProfile(r, profileID) {
		writeErr(w, http.StatusForbidden, "This device does not have access to that profile.")
		return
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

// ---- AuraRemote (ARC) APIs -----------------------------------------------

func (s *Server) remoteStream(w http.ResponseWriter, r *http.Request) {
	dev := deviceFrom(r)
	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Connection", "keep-alive")

	guarded := liveguard.DeviceOnly(r.Context())
	var ch <-chan []byte
	if guarded {
		events, close := s.remoteHub.SubscribeGuarded(dev.ID)
		defer close()
		ch = events
	} else {
		ch = s.remoteHub.Subscribe(dev.ID)
	}
	flusher, ok := w.(http.Flusher)
	if !ok {
		writeErr(w, http.StatusInternalServerError, "Streaming unsupported")
		return
	}

	flusher.Flush()
	heartbeat := time.NewTicker(20 * time.Second)
	defer heartbeat.Stop()
	for {
		select {
		case <-r.Context().Done():
			return
		case <-heartbeat.C:
			_, _ = w.Write([]byte(": ping\n\n"))
			flusher.Flush()
		case msg, ok := <-ch:
			if !ok {
				return
			}
			if guarded {
				current, valid := s.devices.AuthenticateToken(auth.BearerToken(r))
				if !valid || current.ID != dev.ID {
					return
				}
				if !s.guardedRemoteMessageAllowed(current, msg) {
					continue
				}
			}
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
	publish := s.remoteHub.PublishState
	if liveguard.DeviceOnly(r.Context()) {
		profile, ok := remoteDeviceProfile(dev, state.ProfileID)
		if !ok {
			writeErr(w, http.StatusForbidden, "This device cannot publish that profile.")
			return
		}
		state.ProfileID = profile
		publish = s.remoteHub.PublishGuardedState
	}
	if err := publish(state); err != nil {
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
	send := s.remoteHub.SendCommand
	if liveguard.DeviceOnly(r.Context()) {
		if !s.guardedRemoteCommandAllowed(dev, cmd) {
			writeErr(w, http.StatusForbidden, "This device cannot control that playback session.")
			return
		}
		send = s.remoteHub.SendGuardedCommand
	}
	if err := send(cmd); err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// ---- Middleware & Helpers ------------------------------------------------

type contextKey string

const deviceKey contextKey = "device"

// loggedIn reports whether the request is the admin: a valid session cookie, or someone on this very machine
// opening AuraCore at a localhost address. A browser request from another site never counts (it would let any
// web page act as the admin), and neither does a Host header that merely says "localhost": only the
// connection's own address proves the request comes from this machine.
func (s *Server) loggedIn(r *http.Request) (string, bool) {
	if liveguard.DeviceOnly(r.Context()) {
		return "", false
	}
	cross := crossSite(r)
	if cross && !safeMethod(r.Method) {
		if s.guard != nil {
			s.guard.Record("cross_site", clientIP(r), r.Method+" "+r.URL.Path+" from "+r.Header.Get("Origin"))
		}
		return "", false
	}
	c, err := r.Cookie("auracore_session")
	if err == nil && s.sessions.Valid(c.Value) {
		return c.Value, true
	}
	if isLoopbackIP(clientIP(r)) && isLoopbackHost(r.Host) && !cross {
		return "local", true
	}
	return "", false
}

func (s *Server) requireAdmin(h http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if _, ok := s.loggedIn(r); !ok {
			writeErr(w, http.StatusUnauthorized, "Log in first.")
			return
		}
		h(w, r)
	})
}

func (s *Server) requireDevice(h http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		token := auth.BearerToken(r)
		dev, ok := s.devices.AuthenticateToken(token)
		if ok && !s.deviceTransportOK(w, r, dev) {
			return
		}
		if !ok {
			writeJSON(w, http.StatusUnauthorized, map[string]string{
				"error":  "unpaired",
				"detail": "Pair this device with AuraCore first.",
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
		writeErr(w, http.StatusBadRequest, "Invalid JSON.")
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

func truncate(s string, n int) string {
	if len(s) > n {
		return s[:n]
	}
	return s
}

// tlsInfo tells devices where HTTPS is and which key to trust, or nil when HTTPS is off.
func (s *Server) tlsInfo() map[string]any {
	port, pin, _ := s.TLSStatus()
	if port == 0 || pin == "" {
		return nil
	}
	return map[string]any{"port": port, "pin": pin}
}
