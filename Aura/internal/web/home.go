package web

import (
	"context"
	"errors"
	"net/http"
	"path/filepath"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"
)

// The smart home's handlers. AuraHome (homemodule.go) gives them their addresses and access rules.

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
	writeJSON(w, http.StatusOK, s.homeSnapshot(r.Context()))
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
	writeJSON(w, http.StatusOK, s.homeSnapshot(ctx))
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
	writeJSON(w, http.StatusOK, s.homeSnapshot(ctx))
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
	writeJSON(w, http.StatusOK, s.homeSnapshot(ctx))
}

func (s *Server) forgetHue(w http.ResponseWriter, r *http.Request) {
	if _, err := s.store.Update(func(c *config.Config) error { c.SmartHome.Hue = config.HueBridge{}; return nil }); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, s.homeSnapshot(r.Context()))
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
	writeJSON(w, http.StatusOK, s.homeSnapshot(ctx))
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
	writeJSON(w, http.StatusOK, s.homeSnapshot(ctx))
}

// Tuya LAN: add/update and delete local Ledvance Smart+ Wi-Fi plugs
func (s *Server) saveTuyaDevice(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Name     string `json:"name"`
		DeviceID string `json:"device_id"`
		LocalKey string `json:"local_key"`
		IP       string `json:"ip"`
		Version  string `json:"version"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	devID := strings.TrimSpace(in.DeviceID)
	locKey := strings.TrimSpace(in.LocalKey)
	name := strings.TrimSpace(in.Name)
	ip := strings.TrimSpace(in.IP)
	ver := strings.TrimSpace(in.Version)
	if ver == "" {
		ver = "3.3"
	}

	if devID == "" {
		writeErr(w, http.StatusBadRequest, "Device ID is required.")
		return
	}

	// Update store
	var saved config.TuyaDevice
	_, err := s.store.Update(func(c *config.Config) error {
		found := false
		for i, d := range c.SmartHome.Tuya {
			if d.DeviceID == devID {
				if name != "" {
					d.Name = name
				}
				if locKey != "" {
					d.LocalKey = locKey
				}
				if ip != "" {
					d.IP = ip
				}
				d.Version = ver
				c.SmartHome.Tuya[i] = d
				saved = d
				found = true
				break
			}
		}
		if !found {
			if locKey == "" {
				return errors.New("Local Key is required for new device.")
			}
			if name == "" {
				name = "Ledvance Plug " + devID
			}
			saved = config.TuyaDevice{
				Name:     name,
				DeviceID: devID,
				LocalKey: locKey,
				IP:       ip,
				Version:  ver,
			}
			c.SmartHome.Tuya = append(c.SmartHome.Tuya, saved)
		}
		return nil
	})
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}

	// Register in Sentinel Jarvis with LAN allowed and WAN blocked
	s.RegisterJarvisTuyaDevice(saved.DeviceID, saved.IP)

	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "device": saved})
}

func (s *Server) deleteTuyaDevice(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	if id == "" {
		writeErr(w, http.StatusBadRequest, "Device ID missing.")
		return
	}
	_, err := s.store.Update(func(c *config.Config) error {
		list := make([]config.TuyaDevice, 0, len(c.SmartHome.Tuya))
		for _, d := range c.SmartHome.Tuya {
			if d.DeviceID != id {
				list = append(list, d)
			}
		}
		c.SmartHome.Tuya = list
		return nil
	})
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

