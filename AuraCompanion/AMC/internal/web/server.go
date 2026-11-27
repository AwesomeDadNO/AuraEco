// Package web serves AMC's admin GUI and its JSON API.
package web

import (
	"context"
	"crypto/subtle"
	_ "embed"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/auth"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/debrid"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/downloads"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/library"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/link"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/metadata"
)

//go:embed index.html
var indexHTML []byte

//go:embed library.html
var libraryHTML []byte

// pageCSP is the Content-Security-Policy of the admin and library pages.
const pageCSP = "default-src 'self'; img-src 'self' https://coverartarchive.org https://archive.org https://*.archive.org; style-src 'unsafe-inline'; script-src 'unsafe-inline'; frame-ancestors 'none'"

func servePage(page []byte) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("Content-Security-Policy", pageCSP)
		w.Write(page)
	}
}

const cookieName = "amc_session"

// Server holds the state behind the HTTP handlers. Create it with New.
type Server struct {
	store     *config.Store
	providers []debrid.Provider
	setupCode string
	sessions  *auth.Sessions
	limiter   *auth.Limiter
	link      *link.Manager
	// linkLimiter is separate from the admin login limiter, so a device
	// typing wrong codes does not lock the admin out (and vice versa).
	linkLimiter *auth.Limiter

	// MusicBrainzURL overrides the MusicBrainz API root (tests).
	MusicBrainzURL string
	// Port is the HTTP port apps should use; shown on the admin page.
	Port int
	// Library is the scanned music library (nil = library API answers 503).
	Library *library.Library
	// Downloads is the download queue (nil = downloads are unavailable).
	Downloads *downloads.Manager
	// IndexerHTTP overrides the HTTP client used for Prowlarr (tests).
	IndexerHTTP *http.Client
	// KnabenURL overrides the Knaben API root (tests).
	KnabenURL string
	// Version is the build version shown on the admin page and to apps.
	Version string
	// OnShutdown stops AMC when the admin presses "Stopp AMC" (nil = not offered).
	OnShutdown func()

	mu       sync.Mutex
	pending  map[string]*pendingLogin // provider id -> login in progress
	mb       *metadata.MusicBrainz
	mbKey    string
	sources  map[string]cachedSource // recent search hits, by id
	events   hub                     // live update streams (/api/events)
	searches map[string]*searchSlot  // device -> its search in progress
}

type pendingLogin struct {
	pin    *debrid.Pin
	status string // waiting | expired | error
	err    string
	cancel context.CancelFunc
}

// New creates a server. setupCode must be entered when creating the admin
// account; it is printed in the server log so only whoever runs AMC can do it.
func New(store *config.Store, providers []debrid.Provider, setupCode string) *Server {
	return &Server{
		store:       store,
		providers:   providers,
		setupCode:   setupCode,
		sessions:    auth.NewSessions(7 * 24 * time.Hour),
		limiter:     auth.NewLimiter(5, 15*time.Minute),
		link:        link.NewManager(store),
		linkLimiter: auth.NewLimiter(10, 15*time.Minute),
		pending:     map[string]*pendingLogin{},
	}
}

// Link is the device pairing manager (used by main for discovery).
func (s *Server) Link() *link.Manager { return s.link }

func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /{$}", servePage(indexHTML))
	mux.HandleFunc("GET /library", servePage(libraryHTML))
	mux.HandleFunc("GET /api/state", s.state)
	mux.HandleFunc("POST /api/setup", s.setup)
	mux.HandleFunc("POST /api/login", s.login)
	mux.HandleFunc("POST /api/logout", s.logout)

	mux.Handle("POST /api/password", s.requireAdmin(s.changePassword))
	mux.Handle("POST /api/admin/shutdown", s.requireAdmin(s.shutdown))
	mux.Handle("GET /api/settings", s.requireAdmin(s.getSettings))
	mux.Handle("PUT /api/settings", s.requireAdmin(s.putSettings))
	mux.Handle("POST /api/debrid/{id}/connect", s.requireAdmin(s.debridConnect))
	mux.Handle("POST /api/debrid/{id}/cancel", s.requireAdmin(s.debridCancel))
	mux.Handle("POST /api/debrid/{id}/enabled", s.requireAdmin(s.debridEnabled))
	mux.Handle("POST /api/debrid/{id}/test", s.requireAdmin(s.debridTest))
	mux.Handle("POST /api/debrid/{id}/disconnect", s.requireAdmin(s.debridDisconnect))
	mux.Handle("GET /api/metadata/search", s.requireAdmin(s.metadataSearch))

	// Aura devices on the admin page.
	mux.Handle("GET /api/devices", s.requireAdmin(s.listDevices))
	mux.Handle("POST /api/devices/code", s.requireAdmin(s.adminNewCode))
	mux.Handle("POST /api/devices/code/cancel", s.requireAdmin(s.adminCancelCode))
	mux.Handle("POST /api/devices/{id}/invite", s.requireAdmin(s.adminSetInvite))
	mux.Handle("POST /api/devices/{id}/downloads", s.requireAdmin(s.adminSetDownloads))
	mux.Handle("POST /api/devices/{id}/remove", s.requireAdmin(s.adminRemoveDevice))

	// The API Aura apps use (see docs/pairing.md).
	mux.HandleFunc("GET /api/link/info", s.linkInfo)
	mux.HandleFunc("POST /api/link/claim", s.linkClaim)
	mux.Handle("GET /api/link/me", s.requireDevice(s.linkMe))
	mux.Handle("POST /api/link/invite", s.requireDevice(s.linkInvite))
	mux.Handle("DELETE /api/link/me", s.requireDevice(s.linkForget))
	s.libraryRoutes(mux)
	return compress(sameOrigin(mux))
}

// sameOrigin rejects state-changing requests from other websites. Requests
// carrying a bearer token come from an app, not a browser, so they cannot
// be cross-site forgeries and skip the check.
func sameOrigin(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet && r.Method != http.MethodHead && bearer(r) == "" {
			if o := r.Header.Get("Origin"); o != "" {
				if u, err := url.Parse(o); err != nil || u.Host != r.Host {
					writeErr(w, http.StatusForbidden, "Forespørsel fra en annen nettside ble avvist.")
					return
				}
			}
			if !strings.HasPrefix(r.Header.Get("Content-Type"), "application/json") {
				writeErr(w, http.StatusUnsupportedMediaType, "Content-Type må være application/json.")
				return
			}
		}
		next.ServeHTTP(w, r)
	})
}

// ---- admin account -------------------------------------------------------

func (s *Server) loggedIn(r *http.Request) (string, bool) {
	c, err := r.Cookie(cookieName)
	if err != nil {
		return "", false
	}
	return c.Value, s.sessions.Valid(c.Value)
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

func (s *Server) startSession(w http.ResponseWriter, r *http.Request) {
	http.SetCookie(w, &http.Cookie{
		Name:     cookieName,
		Value:    s.sessions.Create(),
		Path:     "/",
		HttpOnly: true,
		Secure:   r.TLS != nil,
		SameSite: http.SameSiteStrictMode,
		MaxAge:   int((7 * 24 * time.Hour).Seconds()),
	})
}

func clientIP(r *http.Request) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return host
}

// onThisMachine reports whether the request comes straight from this computer
// (not through a proxy). Whoever sits at the machine running AMC needs no
// setup code: it only keeps others on the network from claiming the server.
func onThisMachine(r *http.Request) bool {
	if r.Header.Get("X-Forwarded-For") != "" || r.Header.Get("Forwarded") != "" || r.Header.Get("X-Real-Ip") != "" {
		return false
	}
	ip := net.ParseIP(clientIP(r))
	return ip != nil && ip.IsLoopback()
}

func (s *Server) state(w http.ResponseWriter, r *http.Request) {
	cfg := s.store.Get()
	_, ok := s.loggedIn(r)
	out := map[string]any{"setup_needed": cfg.Admin == nil, "logged_in": ok && cfg.Admin != nil,
		"setup_code_needed": cfg.Admin == nil && !onThisMachine(r), "version": s.Version, "can_shutdown": s.OnShutdown != nil}
	if ok && cfg.Admin != nil {
		out["username"] = cfg.Admin.Username
	}
	writeJSON(w, http.StatusOK, out)
}

// blocked writes a 429 and returns true if the client has too many failures.
func (s *Server) blocked(w http.ResponseWriter, r *http.Request) bool {
	if b, left := s.limiter.Blocked(clientIP(r)); b {
		mins := int(left.Minutes()) + 1
		writeErr(w, http.StatusTooManyRequests, fmt.Sprintf("For mange feil forsøk. Prøv igjen om %d min.", mins))
		return true
	}
	return false
}

func validCredentials(username, password string) map[string]string {
	errs := map[string]string{}
	if username == "" || len(username) > 64 {
		errs["username"] = "Skriv inn et brukernavn (maks 64 tegn)."
	}
	if len([]rune(password)) < 8 {
		errs["password"] = "Passordet må ha minst 8 tegn."
	}
	return errs
}

func (s *Server) setup(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Username  string `json:"username"`
		Password  string `json:"password"`
		SetupCode string `json:"setup_code"`
	}
	if !readJSON(w, r, &in) || s.blocked(w, r) {
		return
	}
	in.Username = strings.TrimSpace(in.Username)
	errs := validCredentials(in.Username, in.Password)
	if !onThisMachine(r) && subtle.ConstantTimeCompare([]byte(strings.TrimSpace(in.SetupCode)), []byte(s.setupCode)) != 1 {
		s.limiter.Fail(clientIP(r))
		errs["setup_code"] = "Feil oppsettkode. Den står i terminalen der AMC kjører."
	}
	if len(errs) > 0 {
		writeJSON(w, http.StatusBadRequest, map[string]any{"errors": errs})
		return
	}
	hash, salt, iter, err := auth.Hash(in.Password)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	_, err = s.store.Update(func(c *config.Config) error {
		if c.Admin != nil {
			return errAdminExists
		}
		c.Admin = &config.Admin{Username: in.Username, PasswordHash: hash, Salt: salt, Iterations: iter}
		return nil
	})
	if errors.Is(err, errAdminExists) {
		writeErr(w, http.StatusConflict, "Admin-brukeren finnes allerede.")
		return
	}
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Kunne ikke lagre: "+err.Error())
		return
	}
	s.limiter.Reset(clientIP(r))
	log.Printf("admin account %q created", in.Username)
	s.startSession(w, r)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

var errAdminExists = errors.New("admin exists")

func (s *Server) shutdown(w http.ResponseWriter, r *http.Request) {
	if s.OnShutdown == nil {
		writeErr(w, http.StatusNotFound, "Kan ikke stoppes herfra.")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
	if f, ok := w.(http.Flusher); ok {
		f.Flush()
	}
	go func() {
		time.Sleep(300 * time.Millisecond) // let the answer reach the browser
		s.OnShutdown()
	}()
}

func (s *Server) login(w http.ResponseWriter, r *http.Request) {
	var in struct{ Username, Password string }
	if !readJSON(w, r, &in) || s.blocked(w, r) {
		return
	}
	a := s.store.Get().Admin
	if a == nil {
		writeErr(w, http.StatusConflict, "Ingen admin-bruker er opprettet ennå.")
		return
	}
	userOK := subtle.ConstantTimeCompare([]byte(strings.TrimSpace(in.Username)), []byte(a.Username)) == 1
	passOK := auth.Verify(in.Password, a.PasswordHash, a.Salt, a.Iterations) // always run: same timing
	if !userOK || !passOK {
		s.limiter.Fail(clientIP(r))
		writeErr(w, http.StatusUnauthorized, "Feil brukernavn eller passord.")
		return
	}
	s.limiter.Reset(clientIP(r))
	s.startSession(w, r)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) logout(w http.ResponseWriter, r *http.Request) {
	if c, err := r.Cookie(cookieName); err == nil {
		s.sessions.Delete(c.Value)
	}
	http.SetCookie(w, &http.Cookie{Name: cookieName, Value: "", Path: "/", MaxAge: -1, HttpOnly: true, SameSite: http.SameSiteStrictMode})
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) changePassword(w http.ResponseWriter, r *http.Request) {
	var in struct{ Current, New string }
	if !readJSON(w, r, &in) || s.blocked(w, r) {
		return
	}
	a := s.store.Get().Admin
	if a == nil || !auth.Verify(in.Current, a.PasswordHash, a.Salt, a.Iterations) {
		s.limiter.Fail(clientIP(r))
		writeJSON(w, http.StatusBadRequest, map[string]any{"errors": map[string]string{"current": "Feil passord."}})
		return
	}
	if errs := validCredentials(a.Username, in.New); errs["password"] != "" {
		writeJSON(w, http.StatusBadRequest, map[string]any{"errors": map[string]string{"new": errs["password"]}})
		return
	}
	hash, salt, iter, err := auth.Hash(in.New)
	if err == nil {
		_, err = s.store.Update(func(c *config.Config) error {
			c.Admin.PasswordHash, c.Admin.Salt, c.Admin.Iterations = hash, salt, iter
			return nil
		})
	}
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Kunne ikke lagre: "+err.Error())
		return
	}
	tok, _ := s.loggedIn(r)
	s.sessions.DeleteAllExcept(tok)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// ---- settings ------------------------------------------------------------

type pendingView struct {
	UserCode  string    `json:"user_code"`
	VerifyURL string    `json:"verify_url"`
	DirectURL string    `json:"direct_url,omitempty"`
	ExpiresAt time.Time `json:"expires_at"`
	Status    string    `json:"status"`
	Error     string    `json:"error,omitempty"`
}

type providerView struct {
	ID           string       `json:"id"`
	Name         string       `json:"name"`
	Connected    bool         `json:"connected"`
	Enabled      bool         `json:"enabled"`
	Account      string       `json:"account,omitempty"`
	PremiumUntil *time.Time   `json:"premium_until,omitempty"`
	Pending      *pendingView `json:"pending,omitempty"`
}

type indexerView struct {
	Knaben  bool   `json:"knaben"`
	Enabled bool   `json:"enabled"`
	URL     string `json:"url"`
	HasKey  bool   `json:"has_key"` // the key itself is never sent back
}

type settingsView struct {
	ServerName  string          `json:"server_name"`
	Debrid      []providerView  `json:"debrid"`
	Indexer     indexerView     `json:"indexer"`
	Metadata    config.Metadata `json:"metadata"`
	MusicDir    string          `json:"music_dir"`
	DownloadDir string          `json:"download_dir"`
}

func (s *Server) view(cfg config.Config) settingsView {
	v := settingsView{ServerName: cfg.ServerName, Metadata: cfg.Metadata, MusicDir: cfg.MusicDir, DownloadDir: cfg.DownloadDir, Debrid: []providerView{},
		Indexer: indexerView{Knaben: !cfg.Indexer.NoKnaben, Enabled: cfg.Indexer.Enabled, URL: cfg.Indexer.URL, HasKey: cfg.Indexer.APIKey != ""}}
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, p := range s.providers {
		acc, ok := cfg.Debrid[p.ID()]
		pv := providerView{ID: p.ID(), Name: p.Name(), Connected: ok && acc.Token != "", Enabled: acc.Enabled, Account: acc.Account}
		if !acc.PremiumUntil.IsZero() {
			t := acc.PremiumUntil
			pv.PremiumUntil = &t
		}
		if pl := s.pending[p.ID()]; pl != nil {
			pv.Pending = &pendingView{
				UserCode: pl.pin.UserCode, VerifyURL: pl.pin.VerifyURL, DirectURL: pl.pin.DirectURL,
				ExpiresAt: pl.pin.ExpiresAt, Status: pl.status, Error: pl.err,
			}
		}
		v.Debrid = append(v.Debrid, pv)
	}
	return v
}

func (s *Server) getSettings(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.view(s.store.Get()))
}

func (s *Server) putSettings(w http.ResponseWriter, r *http.Request) {
	var in struct {
		ServerName *string `json:"server_name"` // omitted = unchanged
		Indexer    *struct {
			Knaben  *bool   `json:"knaben"` // omitted = unchanged
			Enabled bool    `json:"enabled"`
			URL     string  `json:"url"`
			APIKey  *string `json:"api_key"` // omitted = unchanged, "" = remove
		} `json:"indexer"` // omitted = unchanged
		Metadata    config.Metadata `json:"metadata"`
		MusicDir    string          `json:"music_dir"`
		DownloadDir string          `json:"download_dir"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	errs := map[string]string{}
	var serverName string
	if in.ServerName != nil {
		if serverName = link.CleanName(*in.ServerName); serverName == "" {
			errs["server_name"] = "Gi serveren et navn."
		}
	}
	musicDir, msg := checkDir(in.MusicDir, false)
	if msg != "" {
		errs["music_dir"] = msg
	}
	downloadDir, msg := checkDir(in.DownloadDir, true)
	if msg != "" {
		errs["download_dir"] = msg
	}
	var ix config.Indexer
	if in.Indexer != nil {
		ix.Enabled, ix.URL = in.Indexer.Enabled, strings.TrimRight(strings.TrimSpace(in.Indexer.URL), "/")
		ix.NoKnaben = s.store.Get().Indexer.NoKnaben
		if in.Indexer.Knaben != nil {
			ix.NoKnaben = !*in.Indexer.Knaben
		}
		if u, err := url.Parse(ix.URL); ix.URL != "" && (err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "") {
			errs["indexer_url"] = "Skriv adressen til Prowlarr, f.eks. http://localhost:9696."
		}
		if in.Indexer.APIKey != nil {
			ix.APIKey = strings.TrimSpace(*in.Indexer.APIKey)
		} else {
			ix.APIKey = s.store.Get().Indexer.APIKey
		}
		if len(ix.APIKey) > 200 || strings.ContainsAny(ix.APIKey, " \r\n") {
			errs["indexer_key"] = "Ugyldig API-nøkkel."
		}
		if ix.Enabled && (ix.URL == "" || ix.APIKey == "") {
			errs["indexer_url"] = "Fyll inn adresse og API-nøkkel for å slå på søk."
		}
	}
	in.Metadata.Contact = strings.TrimSpace(in.Metadata.Contact)
	if len(in.Metadata.Contact) > 200 || strings.ContainsAny(in.Metadata.Contact, "\r\n()") {
		errs["contact"] = "Skriv en e-postadresse eller nettadresse uten parenteser."
	}
	if len(errs) > 0 {
		writeJSON(w, http.StatusBadRequest, map[string]any{"errors": errs})
		return
	}
	old := s.store.Get()
	cfg, err := s.store.Update(func(c *config.Config) error {
		c.MusicDir, c.DownloadDir, c.Metadata = musicDir, downloadDir, in.Metadata
		if serverName != "" {
			c.ServerName = serverName
		}
		if in.Indexer != nil {
			c.Indexer = ix
		}
		return nil
	})
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Kunne ikke lagre: "+err.Error())
		return
	}
	if s.Library != nil && (musicDir != old.MusicDir || downloadDir != old.DownloadDir) {
		s.Library.RequestScan()
	}
	writeJSON(w, http.StatusOK, s.view(cfg))
}

// checkDir normalises a folder path and returns a message if it is unusable.
// An empty path is allowed (not configured yet).
func checkDir(p string, mustBeWritable bool) (string, string) {
	p = strings.TrimSpace(p)
	if p == "" {
		return "", ""
	}
	if p == "~" || strings.HasPrefix(p, "~/") {
		if home, err := os.UserHomeDir(); err == nil {
			p = filepath.Join(home, strings.TrimPrefix(p, "~"))
		}
	}
	if !filepath.IsAbs(p) {
		return p, "Banen må være absolutt, f.eks. /Users/navn/Music."
	}
	p = filepath.Clean(p)
	info, err := os.Stat(p)
	if err != nil {
		return p, "Mappen finnes ikke."
	}
	if !info.IsDir() {
		return p, "Dette er en fil, ikke en mappe."
	}
	if mustBeWritable {
		f, err := os.CreateTemp(p, ".amc-write-test-*")
		if err != nil {
			return p, "AMC har ikke skrivetilgang til mappen."
		}
		f.Close()
		os.Remove(f.Name())
	}
	return p, ""
}

// ---- debrid --------------------------------------------------------------

func (s *Server) provider(w http.ResponseWriter, r *http.Request) debrid.Provider {
	id := r.PathValue("id")
	for _, p := range s.providers {
		if p.ID() == id {
			return p
		}
	}
	writeErr(w, http.StatusNotFound, "Ukjent tjeneste.")
	return nil
}

func (s *Server) debridConnect(w http.ResponseWriter, r *http.Request) {
	p := s.provider(w, r)
	if p == nil {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	pin, err := p.StartPin(ctx)
	cancel()
	if err != nil {
		writeErr(w, http.StatusBadGateway, "Fikk ikke startet innlogging: "+err.Error())
		return
	}

	bg, stop := context.WithDeadline(context.Background(), pin.ExpiresAt.Add(30*time.Second))
	pl := &pendingLogin{pin: pin, status: "waiting", cancel: stop}
	s.mu.Lock()
	if old := s.pending[p.ID()]; old != nil {
		old.cancel()
	}
	s.pending[p.ID()] = pl
	s.mu.Unlock()
	go s.waitForPin(bg, p, pl)

	writeJSON(w, http.StatusOK, s.view(s.store.Get()))
}

// waitForPin polls the service until the user has entered the code.
func (s *Server) waitForPin(ctx context.Context, p debrid.Provider, pl *pendingLogin) {
	defer pl.cancel()
	setStatus := func(status, msg string) {
		s.mu.Lock()
		defer s.mu.Unlock()
		if s.pending[p.ID()] == pl {
			pl.status, pl.err = status, msg
		}
	}
	failures := 0
	for {
		select {
		case <-ctx.Done():
			if errors.Is(ctx.Err(), context.DeadlineExceeded) {
				setStatus("expired", "Koden gikk ut. Prøv igjen.")
			}
			return
		case <-time.After(pl.pin.Interval):
		}

		creds, err := p.PollPin(ctx, pl.pin)
		switch {
		case errors.Is(err, debrid.ErrPending):
			failures = 0
			continue
		case errors.Is(err, debrid.ErrExpired):
			setStatus("expired", "Koden gikk ut. Prøv igjen.")
			return
		case ctx.Err() != nil:
			continue // handled at the top of the loop
		case err != nil:
			if failures++; failures >= 5 {
				setStatus("error", err.Error())
				return
			}
			continue
		}

		acc := config.DebridAccount{
			Enabled: true, Token: creds.Token, RefreshToken: creds.RefreshToken,
			ClientID: creds.ClientID, ClientSecret: creds.ClientSecret,
			ExpiresAt: creds.ExpiresAt, ConnectedAt: time.Now().UTC(),
		}
		actx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
		if a, err := p.Account(actx, creds); err == nil {
			acc.Account, acc.PremiumUntil = a.Name, a.PremiumUntil
		}
		cancel()

		s.mu.Lock()
		current := s.pending[p.ID()] == pl
		s.mu.Unlock()
		if !current { // cancelled or restarted meanwhile
			return
		}
		if _, err := s.store.Update(func(c *config.Config) error {
			if c.Debrid == nil {
				c.Debrid = map[string]config.DebridAccount{}
			}
			c.Debrid[p.ID()] = acc
			return nil
		}); err != nil {
			setStatus("error", "Kunne ikke lagre: "+err.Error())
			return
		}
		s.mu.Lock()
		if s.pending[p.ID()] == pl {
			delete(s.pending, p.ID())
		}
		s.mu.Unlock()
		log.Printf("%s connected (%s)", p.Name(), acc.Account)
		return
	}
}

func (s *Server) debridCancel(w http.ResponseWriter, r *http.Request) {
	p := s.provider(w, r)
	if p == nil {
		return
	}
	s.mu.Lock()
	if pl := s.pending[p.ID()]; pl != nil {
		pl.cancel()
		delete(s.pending, p.ID())
	}
	s.mu.Unlock()
	writeJSON(w, http.StatusOK, s.view(s.store.Get()))
}

func (s *Server) debridEnabled(w http.ResponseWriter, r *http.Request) {
	p := s.provider(w, r)
	if p == nil {
		return
	}
	var in struct{ Enabled bool }
	if !readJSON(w, r, &in) {
		return
	}
	cfg, err := s.store.Update(func(c *config.Config) error {
		acc, ok := c.Debrid[p.ID()]
		if !ok || acc.Token == "" {
			return errNotConnected
		}
		acc.Enabled = in.Enabled
		c.Debrid[p.ID()] = acc
		return nil
	})
	if errors.Is(err, errNotConnected) {
		writeErr(w, http.StatusConflict, p.Name()+" er ikke koblet til.")
		return
	}
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Kunne ikke lagre: "+err.Error())
		return
	}
	writeJSON(w, http.StatusOK, s.view(cfg))
}

var errNotConnected = errors.New("not connected")

func (s *Server) debridTest(w http.ResponseWriter, r *http.Request) {
	p := s.provider(w, r)
	if p == nil {
		return
	}
	acc, ok := s.store.Get().Debrid[p.ID()]
	if !ok || acc.Token == "" {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "detail": p.Name() + " er ikke koblet til."})
		return
	}
	creds := &debrid.Credentials{
		Token: acc.Token, RefreshToken: acc.RefreshToken,
		ClientID: acc.ClientID, ClientSecret: acc.ClientSecret, ExpiresAt: acc.ExpiresAt,
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	if _, err := p.Refresh(ctx, creds); err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "detail": err.Error()})
		return
	}
	info, err := p.Account(ctx, creds)
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "detail": err.Error()})
		return
	}
	cfg, err := s.store.Update(func(c *config.Config) error {
		a := c.Debrid[p.ID()]
		if a.Token == "" { // disconnected meanwhile
			return nil
		}
		a.Token, a.RefreshToken, a.ExpiresAt = creds.Token, creds.RefreshToken, creds.ExpiresAt
		a.Account, a.PremiumUntil = info.Name, info.PremiumUntil
		c.Debrid[p.ID()] = a
		return nil
	})
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "detail": "Kunne ikke lagre: " + err.Error()})
		return
	}
	detail := "Tilkoblingen virker."
	if !info.Premium {
		detail = "Tilkoblingen virker, men kontoen har ikke premium."
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "detail": detail, "settings": s.view(cfg)})
}

func (s *Server) debridDisconnect(w http.ResponseWriter, r *http.Request) {
	p := s.provider(w, r)
	if p == nil {
		return
	}
	cfg, err := s.store.Update(func(c *config.Config) error {
		delete(c.Debrid, p.ID())
		return nil
	})
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Kunne ikke lagre: "+err.Error())
		return
	}
	writeJSON(w, http.StatusOK, s.view(cfg))
}

// ---- metadata ------------------------------------------------------------

// musicBrainz returns a client for the current settings, reusing it so the
// 1 request/second limit holds across searches.
func (s *Server) musicBrainz(m config.Metadata) *metadata.MusicBrainz {
	key := fmt.Sprintf("%v|%s", m.CoverArt, m.Contact)
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.mb == nil || s.mbKey != key {
		s.mb = metadata.NewMusicBrainz(m.Contact, m.CoverArt)
		if s.MusicBrainzURL != "" {
			s.mb.BaseURL = s.MusicBrainzURL
		}
		s.mbKey = key
	}
	return s.mb
}

func (s *Server) metadataSearch(w http.ResponseWriter, r *http.Request) {
	m := s.store.Get().Metadata
	if !m.MusicBrainz {
		writeErr(w, http.StatusConflict, "MusicBrainz er slått av.")
		return
	}
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if q == "" || len(q) > 200 {
		writeErr(w, http.StatusBadRequest, "Skriv inn et søk.")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second)
	defer cancel()
	albums, err := s.musicBrainz(m).SearchAlbums(ctx, q, 8)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"albums": albums})
}

// ---- helpers -------------------------------------------------------------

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
