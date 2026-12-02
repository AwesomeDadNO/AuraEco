package web

import (
	"context"
	"errors"
	"net"
	"net/http"
	"path/filepath"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"
)

// Smart home API (Home Assistant). Reading and controlling is open to the admin page and to
// paired devices with remote-control rights (AuraBox, AuraAmp); changing the setup is admin only.

func (s *Server) registerHomeRoutes(mux *http.ServeMux) {
	mux.Handle("GET /api/v1/home", s.requireAdminOrRemote(s.getHome))
	mux.Handle("POST /api/v1/home/action", s.requireAdminOrRemote(s.homeAction))
	mux.Handle("PUT /api/v1/home/scenes", s.requireAdmin(s.putScene))
	mux.Handle("DELETE /api/v1/home/scenes/{id}", s.requireAdmin(s.deleteScene))
	mux.Handle("POST /api/v1/home/scenes/capture", s.requireAdmin(s.captureScene))
	mux.Handle("PUT /api/v1/home/config", s.requireAdmin(s.putHomeConfig))
	mux.Handle("POST /api/v1/home/hue/discover", s.requireAdmin(s.discoverHue))
	mux.Handle("POST /api/v1/home/hue/pair", s.requireAdmin(s.pairHue))
	mux.Handle("DELETE /api/v1/home/hue", s.requireAdmin(s.forgetHue))
	mux.Handle("PUT /api/v1/home/matter", s.requireAdmin(s.putMatter))
	s.registerNestRoutes(mux)
	mux.Handle("POST /api/v1/home/matter/commission", s.requireAdmin(s.commissionMatter))
	mux.Handle("DELETE /api/v1/home/matter/{node}", s.requireAdmin(s.removeMatter))
	mux.Handle("POST /api/v1/home/gree/scan", s.requireAdmin(s.scanGree))
	mux.Handle("PUT /api/v1/home/gree/{mac}", s.requireAdmin(s.updateGree))
	mux.Handle("DELETE /api/v1/home/gree/{mac}", s.requireAdmin(s.removeGree))
	mux.Handle("PUT /api/v1/home/tuya", s.requireAdmin(s.connectTuya))
	mux.Handle("DELETE /api/v1/home/tuya", s.requireAdmin(s.forgetTuya))
	mux.Handle("PUT /api/v1/home/heating/{which}", s.requireAdmin(s.connectHeating))
	mux.Handle("DELETE /api/v1/home/heating/{which}", s.requireAdmin(s.forgetHeating))
	mux.Handle("POST /api/v1/home/shelly/scan", s.requireAdmin(s.scanShelly))
	mux.Handle("POST /api/v1/home/shelly", s.requireAdmin(s.addShelly))
	mux.Handle("PUT /api/v1/home/shelly/{mac}", s.requireAdmin(s.updateShelly))
	mux.Handle("DELETE /api/v1/home/shelly/{mac}", s.requireAdmin(s.removeShelly))
	mux.Handle("POST /api/v1/home/dirigera/start", s.requireAdmin(s.startDirigera))
	mux.Handle("POST /api/v1/home/dirigera/finish", s.requireAdmin(s.finishDirigera))
	mux.Handle("DELETE /api/v1/home/dirigera", s.requireAdmin(s.forgetDirigera))
	mux.Handle("PUT /api/v1/home/mqtt", s.requireAdmin(s.connectMQTT))
	mux.Handle("DELETE /api/v1/home/mqtt", s.requireAdmin(s.forgetMQTT))
	mux.Handle("PUT /api/v1/home/indoor/{which}", s.requireAdmin(s.connectIndoor))
	mux.Handle("DELETE /api/v1/home/indoor/{which}", s.requireAdmin(s.forgetIndoor))
	mux.Handle("POST /api/v1/home/media/{which}/scan", s.requireAdmin(s.scanMedia))
	mux.Handle("POST /api/v1/home/media/sonos", s.requireAdmin(s.addSonos))
	mux.Handle("DELETE /api/v1/home/media/{which}", s.requireAdmin(s.forgetMedia))
}

// Sonos and Chromecast on the home network.
func (s *Server) scanMedia(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	var n int
	var err error
	switch r.PathValue("which") {
	case "sonos":
		n, err = s.home.DiscoverSonos(ctx)
	case "cast":
		n, err = s.home.DiscoverCast(ctx)
	default:
		writeErr(w, http.StatusNotFound, "Unknown system.")
		return
	}
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "devices": n})
}

func (s *Server) addSonos(w http.ResponseWriter, r *http.Request) {
	var in struct {
		IP string `json:"ip"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	n, err := s.home.AddSonos(ctx, strings.TrimSpace(in.IP))
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "devices": n})
}

func (s *Server) forgetMedia(w http.ResponseWriter, r *http.Request) {
	var err error
	switch r.PathValue("which") {
	case "sonos":
		err = s.home.ForgetSonos()
	case "cast":
		err = s.home.ForgetCast()
	default:
		writeErr(w, http.StatusNotFound, "Unknown system.")
		return
	}
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// Airthings and Netatmo: keys checked by reading the devices.
func (s *Server) connectIndoor(w http.ResponseWriter, r *http.Request) {
	var in struct {
		ClientID string `json:"client_id"`
		Secret   string `json:"secret"`
		Refresh  string `json:"refresh"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	in.ClientID, in.Secret, in.Refresh = strings.TrimSpace(in.ClientID), strings.TrimSpace(in.Secret), strings.TrimSpace(in.Refresh)
	if in.ClientID == "" || in.Secret == "" || len(in.ClientID) > 200 || len(in.Secret) > 200 || len(in.Refresh) > 400 {
		writeErr(w, http.StatusBadRequest, "Enter the client ID and secret.")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 30*time.Second)
	defer cancel()
	var n int
	var err error
	switch r.PathValue("which") {
	case "airthings":
		n, err = s.home.ConnectAirthings(ctx, config.AirthingsAccount{ClientID: in.ClientID, Secret: in.Secret})
	case "netatmo":
		if in.Refresh == "" {
			writeErr(w, http.StatusBadRequest, "Enter the refresh token from Netatmo's token generator.")
			return
		}
		n, err = s.home.ConnectNetatmo(ctx, config.NetatmoAccount{ClientID: in.ClientID, Secret: in.Secret, Refresh: in.Refresh})
	default:
		writeErr(w, http.StatusNotFound, "Unknown system.")
		return
	}
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "devices": n})
}

func (s *Server) forgetIndoor(w http.ResponseWriter, r *http.Request) {
	if err := s.home.ForgetIndoor(r.PathValue("which")); err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// MQTT broker for zigbee2mqtt and Z-Wave JS UI: checked by connecting, then kept open in the background.
func (s *Server) connectMQTT(w http.ResponseWriter, r *http.Request) {
	var in config.MQTTConfig
	if !readJSON(w, r, &in) {
		return
	}
	in.Broker, in.User, in.Prefix = strings.TrimSpace(in.Broker), strings.TrimSpace(in.User), strings.Trim(strings.TrimSpace(in.Prefix), "/")
	if in.Password == "" {
		in.Password = s.store.Get().SmartHome.MQTT.Password
	}
	if in.Broker == "" || len(in.Broker) > 200 || len(in.User) > 100 || len(in.Password) > 200 || len(in.Prefix) > 60 {
		writeErr(w, http.StatusBadRequest, "Enter the broker, like mqtt://192.168.1.10:1883.")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	if err := s.home.ConnectMQTT(ctx, in); err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) forgetMQTT(w http.ResponseWriter, r *http.Request) {
	if err := s.home.ForgetMQTT(); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// IKEA Dirigera: start pairing, then finish once the action button on the hub was pressed.
func (s *Server) startDirigera(w http.ResponseWriter, r *http.Request) {
	var in struct {
		IP string `json:"ip"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	if err := s.home.StartDirigera(ctx, strings.TrimSpace(in.IP)); err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) finishDirigera(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	done, n, err := s.home.FinishDirigera(ctx)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"done": done, "devices": n})
}

func (s *Server) forgetDirigera(w http.ResponseWriter, r *http.Request) {
	if err := s.home.ForgetDirigera(); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// Shelly on the home network: scan, add by IP, name and room, remove.
func (s *Server) scanShelly(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 30*time.Second)
	defer cancel()
	found, err := s.home.ScanShelly(ctx)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"devices": found})
}

func (s *Server) addShelly(w http.ResponseWriter, r *http.Request) {
	var in struct {
		IP string `json:"ip"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	d, err := s.home.AddShelly(ctx, strings.TrimSpace(in.IP))
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, d)
}

func (s *Server) updateShelly(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Name string `json:"name"`
		Room string `json:"room"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if len(in.Name) > 60 || len(in.Room) > 60 {
		writeErr(w, http.StatusBadRequest, "Name and room can be at most 60 characters.")
		return
	}
	if err := s.home.UpdateShelly(r.PathValue("mac"), in.Name, in.Room); err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) removeShelly(w http.ResponseWriter, r *http.Request) {
	if err := s.home.RemoveShelly(r.PathValue("mac")); err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// Norwegian panel heaters: Nobø (local hub), Adax and Mill (cloud). The accounts are checked before saving.
func (s *Server) connectHeating(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Serial    string `json:"serial"`
		IP        string `json:"ip"`
		AccountID string `json:"account_id"`
		Secret    string `json:"secret"`
		User      string `json:"user"`
		Password  string `json:"password"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	for _, v := range []string{in.Serial, in.IP, in.AccountID, in.Secret, in.User, in.Password} {
		if len(v) > 200 {
			writeErr(w, http.StatusBadRequest, "Too long.")
			return
		}
	}
	ctx, cancel := context.WithTimeout(r.Context(), 30*time.Second)
	defer cancel()
	var n int
	var err error
	switch r.PathValue("which") {
	case "nobo":
		ip := strings.TrimSpace(in.IP)
		if ip != "" && net.ParseIP(ip) == nil {
			writeErr(w, http.StatusBadRequest, "Enter the hub's IP address, like 192.168.1.20, or leave it empty.")
			return
		}
		n, err = s.home.ConnectNobo(ctx, in.Serial, ip)
	case "adax":
		n, err = s.home.ConnectAdax(ctx, config.AdaxAccount{AccountID: strings.TrimSpace(in.AccountID), Secret: strings.TrimSpace(in.Secret)})
	case "mill":
		if strings.TrimSpace(in.User) == "" || in.Password == "" {
			writeErr(w, http.StatusBadRequest, "Enter the Mill e-mail and password.")
			return
		}
		n, err = s.home.ConnectMill(ctx, strings.TrimSpace(in.User), in.Password)
	default:
		writeErr(w, http.StatusNotFound, "Unknown heater system.")
		return
	}
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "devices": n})
}

func (s *Server) forgetHeating(w http.ResponseWriter, r *http.Request) {
	var err error
	switch which := r.PathValue("which"); which {
	case "nobo":
		err = s.home.ForgetNoboHub()
	case "adax", "mill":
		err = s.home.ForgetHeat(which)
	default:
		writeErr(w, http.StatusNotFound, "Unknown heater system.")
		return
	}
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// Tuya (Smart Life) through a Tuya cloud project: the keys are checked by listing the devices before saving.
func (s *Server) connectTuya(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Region       string `json:"region"`
		AccessID     string `json:"access_id"`
		AccessSecret string `json:"access_secret"` // empty keeps the saved secret
	}
	if !readJSON(w, r, &in) {
		return
	}
	c := config.TuyaConfig{Region: strings.TrimSpace(in.Region), AccessID: strings.TrimSpace(in.AccessID), AccessSecret: strings.TrimSpace(in.AccessSecret)}
	if c.AccessSecret == "" {
		c.AccessSecret = s.store.Get().SmartHome.Tuya.AccessSecret
	}
	if len(c.AccessID) > 64 || len(c.AccessSecret) > 128 {
		writeErr(w, http.StatusBadRequest, "The access ID or secret is too long.")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 30*time.Second)
	defer cancel()
	n, err := s.home.ConnectTuya(ctx, c)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "devices": n})
}

func (s *Server) forgetTuya(w http.ResponseWriter, r *http.Request) {
	if err := s.home.ForgetTuya(); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// Gree heat pumps (EWPE Smart / Gree+): found and paired on the home network, no account needed.

func (s *Server) scanGree(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	found, err := s.home.ScanGree(ctx)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"devices": found})
}

func (s *Server) updateGree(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Name string `json:"name"`
		Room string `json:"room"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if len(in.Name) > 60 || len(in.Room) > 60 {
		writeErr(w, http.StatusBadRequest, "Name and room can be at most 60 characters.")
		return
	}
	if err := s.home.UpdateGree(r.PathValue("mac"), in.Name, in.Room); err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) removeGree(w http.ResponseWriter, r *http.Request) {
	if err := s.home.RemoveGree(r.PathValue("mac")); err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// MatterControl is AuraCore's Matter controller helper (internal/matter.Helper).
type MatterControl interface {
	home.MatterBackend
	Start(appDataDir string) error
	Stop()
	Commission(ctx context.Context, code string) (string, error)
	Remove(ctx context.Context, node string) error
}

// SetMatter connects the Matter controller and starts it if Matter is turned on.
func (s *Server) SetMatter(m MatterControl) {
	s.matter = m
	s.home.SetMatter(m)
	if s.store.Get().SmartHome.Matter {
		_ = m.Start(filepath.Dir(s.store.Path()))
	}
}

// putMatter turns AuraCore's Matter controller on or off.
func (s *Server) putMatter(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Enabled bool `json:"enabled"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if s.matter == nil {
		writeErr(w, http.StatusServiceUnavailable, "Matter is not included in this AuraCore.")
		return
	}
	if _, err := s.store.Update(func(c *config.Config) error { c.SmartHome.Matter = in.Enabled; return nil }); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	if in.Enabled {
		if err := s.matter.Start(filepath.Dir(s.store.Path())); err != nil {
			writeErr(w, http.StatusServiceUnavailable, err.Error())
			return
		}
	} else {
		s.matter.Stop()
	}
	writeJSON(w, http.StatusOK, s.home.Snapshot(r.Context()))
}

// commissionMatter adds a Matter device to AuraCore by its pairing code (shared from Google Home or Apple Home).
func (s *Server) commissionMatter(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Code string `json:"code"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if s.matter == nil {
		writeErr(w, http.StatusServiceUnavailable, "Matter is not included in this AuraCore.")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 2*time.Minute)
	defer cancel()
	if _, err := s.matter.Commission(ctx, strings.TrimSpace(in.Code)); err != nil {
		status := http.StatusBadGateway
		if errors.Is(err, home.ErrMatterOff) {
			status = http.StatusConflict
		}
		writeErr(w, status, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, s.home.Snapshot(ctx))
}

func (s *Server) removeMatter(w http.ResponseWriter, r *http.Request) {
	node := r.PathValue("node")
	if s.matter == nil || strings.Trim(node, "0123456789") != "" || node == "" {
		writeErr(w, http.StatusBadRequest, "Unknown device.")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 30*time.Second)
	defer cancel()
	if err := s.matter.Remove(ctx, node); err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, s.home.Snapshot(ctx))
}

func (s *Server) discoverHue(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	found, err := s.home.DiscoverHue(ctx)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"bridges": found})
}

// pairHue asks the bridge for a key (the link button must have been pressed) and saves it.
func (s *Server) pairHue(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Address string `json:"address"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	addr, err := home.NormalizeHueAddress(in.Address)
	if err != nil || addr == "" {
		writeErr(w, http.StatusBadRequest, "Enter the IP address of the Hue bridge.")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	bridge, err := s.home.PairHue(ctx, addr)
	if errors.Is(err, home.ErrHueLinkButton) {
		writeJSON(w, http.StatusConflict, map[string]string{"error": "link_button", "detail": err.Error()})
		return
	}
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	if _, err := s.store.Update(func(c *config.Config) error { c.SmartHome.Hue = bridge; return nil }); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, s.home.Snapshot(ctx))
}

func (s *Server) forgetHue(w http.ResponseWriter, r *http.Request) {
	if _, err := s.store.Update(func(c *config.Config) error { c.SmartHome.Hue = config.HueBridge{}; return nil }); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, s.home.Snapshot(r.Context()))
}

// requireAdminOrRemote lets in a logged-in admin, or a paired device that may use remote control.
func (s *Server) requireAdminOrRemote(h http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if _, ok := s.loggedIn(r); ok {
			h(w, r)
			return
		}
		dev, ok := s.devices.AuthenticateToken(auth.BearerToken(r))
		if !ok || !dev.CanRemote {
			writeErr(w, http.StatusUnauthorized, "Log in first.")
			return
		}
		if !s.deviceTransportOK(w, r, dev) {
			return
		}
		h(w, r)
	})
}

func (s *Server) getHome(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
	defer cancel()
	writeJSON(w, http.StatusOK, s.home.Snapshot(ctx))
}

func (s *Server) homeAction(w http.ResponseWriter, r *http.Request) {
	var in home.Action
	if !readJSON(w, r, &in) {
		return
	}
	limit := 10 * time.Second
	if strings.HasPrefix(in.EntityID, home.ScenePrefix) {
		limit = 35 * time.Second // a scene runs many steps
	}
	ctx, cancel := context.WithTimeout(r.Context(), limit)
	defer cancel()
	if err := s.home.Do(ctx, in); err != nil {
		status := http.StatusBadGateway
		if errors.Is(err, home.ErrBadArgs) {
			status = http.StatusBadRequest
		} else if errors.Is(err, home.ErrSetup) {
			status = http.StatusConflict
		}
		writeErr(w, status, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

type homeConfigRequest struct {
	Enabled *bool              `json:"enabled"`
	Address *string            `json:"address"`
	APIKey  string             `json:"api_key"` // empty keeps the saved token
	Cinema  *config.CinemaMode `json:"cinema"`
}

func (s *Server) putHomeConfig(w http.ResponseWriter, r *http.Request) {
	var in homeConfigRequest
	if !readJSON(w, r, &in) {
		return
	}
	next := s.store.Get().SmartHome
	if in.Address != nil {
		addr, err := home.NormalizeAddress(*in.Address)
		if err != nil {
			writeErr(w, http.StatusBadRequest, err.Error())
			return
		}
		next.Address = addr
	}
	if key := strings.TrimSpace(in.APIKey); key != "" {
		next.APIKey = key
	}
	if in.Enabled != nil {
		next.Enabled = *in.Enabled
	}
	if in.Cinema != nil {
		c := *in.Cinema
		for _, id := range []string{c.OnPlay, c.OnPause, c.OnStop} {
			if id != "" && !strings.HasPrefix(id, "scene.") && !strings.HasPrefix(id, "script.") && !strings.HasPrefix(id, "hue:scene:") {
				writeErr(w, http.StatusBadRequest, "Cinema mode can only run scenes and scripts.")
				return
			}
		}
		next.Cinema = c
	}
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	// A new address or token is checked before it is saved, so a typo never replaces a working setup.
	if (in.Address != nil || in.APIKey != "") && next.Enabled && next.Address != "" && next.APIKey != "" {
		if _, err := s.home.Test(ctx, next); err != nil {
			writeErr(w, http.StatusBadGateway, err.Error())
			return
		}
	}
	if _, err := s.store.Update(func(c *config.Config) error { c.SmartHome = next; return nil }); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	s.home.Forget()
	writeJSON(w, http.StatusOK, s.home.Snapshot(ctx))
}
