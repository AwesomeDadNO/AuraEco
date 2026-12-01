package web

// AuraCore as a Matter bridge: its lights, switches and temperature/humidity sensors show up in Google
// Home, Apple Home, Alexa and SmartThings after adding AuraCore there with its pairing code. The bridge
// runs in a helper (matter/aura-bridge.mjs); AuraCore pushes the device list to it every few seconds and
// carries out what the Matter apps ask for.

import (
	"context"
	"crypto/rand"
	"encoding/binary"
	"fmt"
	"log"
	"net/http"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/matter"
)

// BridgeControl is the bridge helper (matter.NewBridge).
type BridgeControl interface {
	Start(appDataDir string) error
	Stop()
	SetEnv(env ...string)
	Status() (string, string)
	BridgeStatus(ctx context.Context) (matter.BridgeStatus, error)
	BridgeSync(ctx context.Context, devices []matter.BridgeDevice) ([]matter.BridgeCommand, error)
	BridgeReset(ctx context.Context) error
}

type bridgeState struct {
	mu      sync.Mutex
	devices []home.Device // last snapshot's devices
	at      time.Time
	dirty   bool
}

func (s *Server) registerBridgeRoutes(mux *http.ServeMux) {
	mux.Handle("GET /api/v1/home/bridge", s.requireAdmin(s.getBridge))
	mux.Handle("PUT /api/v1/home/bridge", s.requireAdmin(s.putBridge))
	mux.Handle("DELETE /api/v1/home/bridge/fabrics", s.requireAdmin(s.resetBridge))
}

// SetBridge connects the bridge helper and starts it if the bridge is turned on.
func (s *Server) SetBridge(b BridgeControl) {
	s.bridge = b
	if s.store.Get().SmartHome.Bridge.Enabled {
		_ = s.startBridge()
	}
	go s.runBridge(context.Background())
}

// validPasscode leaves out the codes the Matter specification forbids.
func validPasscode(p uint32) bool {
	if p < 1 || p > 99999998 || p == 12345678 || p == 87654321 {
		return false
	}
	for d := uint32(0); d <= 9; d++ {
		if p == d*11111111 {
			return false
		}
	}
	return true
}

// startBridge makes the pairing code the first time, then starts the helper.
func (s *Server) startBridge() error {
	c, err := s.store.Update(func(c *config.Config) error {
		b := &c.SmartHome.Bridge
		for !validPasscode(b.Passcode) {
			var r [6]byte
			_, _ = rand.Read(r[:])
			b.Passcode = binary.BigEndian.Uint32(r[:4]) % 99999998
			b.Discriminator = binary.BigEndian.Uint16(r[4:]) & 0x0fff
		}
		return nil
	})
	if err != nil {
		return err
	}
	b := c.SmartHome.Bridge
	name := strings.TrimSpace(c.ServerName)
	if name == "" {
		name = "AuraCore"
	}
	s.bridge.SetEnv(fmt.Sprintf("AURA_BRIDGE_PASSCODE=%d", b.Passcode), fmt.Sprintf("AURA_BRIDGE_DISCRIMINATOR=%d", b.Discriminator), "AURA_BRIDGE_NAME="+name)
	return s.bridge.Start(filepath.Dir(s.store.Path()))
}

// bridgeDevices is what AuraCore shares: lights, switches and temperature/humidity sensors, except
// devices that came from Matter (they are in the Matter apps already) and those the admin hid.
func bridgeDevices(list []home.Device, hidden []string) []matter.BridgeDevice {
	out := []matter.BridgeDevice{}
	for _, d := range list {
		if strings.HasPrefix(d.ID, "matter:") || slices.Contains(hidden, d.ID) {
			continue
		}
		bd := matter.BridgeDevice{ID: d.ID, Name: d.Name, Kind: d.Kind, On: d.On, Value: d.Value, DeviceClass: d.DeviceClass, Available: d.Available}
		switch {
		case d.Kind == "light" && d.Dimmable:
			lvl := 100
			if d.Brightness != nil && *d.Brightness > 0 {
				lvl = *d.Brightness
			}
			bd.Level = &lvl
		case d.Kind == "light", d.Kind == "switch":
		case d.Kind == "sensor" && (d.DeviceClass == "temperature" || d.DeviceClass == "humidity"):
		case d.Kind == "sensor" && d.Unit == "°C" && d.DeviceClass == "":
			bd.DeviceClass = "temperature"
		default:
			continue
		}
		out = append(out, bd)
	}
	return out
}

// runBridge keeps the bridge in step with AuraCore: a fresh snapshot every 15 seconds (sooner after a
// command), and Matter apps' commands every two seconds.
func (s *Server) runBridge(ctx context.Context) {
	tick := time.NewTicker(2 * time.Second)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
		}
		cfg := s.store.Get().SmartHome.Bridge
		if !cfg.Enabled || s.bridge == nil {
			continue
		}
		if st, _ := s.bridge.Status(); st != "running" {
			continue
		}
		bs := &s.bridgeState
		bs.mu.Lock()
		stale := bs.dirty || time.Since(bs.at) > 15*time.Second
		bs.mu.Unlock()
		if stale {
			sctx, cancel := context.WithTimeout(ctx, 20*time.Second)
			snap := s.home.Snapshot(sctx)
			cancel()
			bs.mu.Lock()
			bs.devices, bs.at, bs.dirty = snap.Devices, time.Now(), false
			bs.mu.Unlock()
		}
		bs.mu.Lock()
		list := bridgeDevices(bs.devices, cfg.Hidden)
		bs.mu.Unlock()
		cctx, cancel := context.WithTimeout(ctx, 10*time.Second)
		cmds, err := s.bridge.BridgeSync(cctx, list)
		cancel()
		if err != nil || len(cmds) == 0 {
			continue
		}
		for _, c := range cmds {
			if !slices.ContainsFunc(list, func(d matter.BridgeDevice) bool { return d.ID == c.ID }) {
				continue // only devices AuraCore shares
			}
			actx, cancel := context.WithTimeout(ctx, 15*time.Second)
			if err := s.home.Do(actx, home.Action{EntityID: c.ID, Action: c.Action, Value: c.Value}); err != nil {
				log.Printf("Matter bridge: %s %s: %v", c.ID, c.Action, err)
			}
			cancel()
		}
		bs.mu.Lock()
		bs.dirty = true
		bs.mu.Unlock()
	}
}

func (s *Server) bridgeOut(ctx context.Context) map[string]any {
	cfg := s.store.Get().SmartHome.Bridge
	out := map[string]any{"enabled": cfg.Enabled, "hidden": cfg.Hidden, "state": "off"}
	if s.bridge == nil {
		out["state"] = "not bundled"
		return out
	}
	state, lastErr := s.bridge.Status()
	out["state"], out["error"] = state, lastErr
	if state == "running" {
		if st, err := s.bridge.BridgeStatus(ctx); err == nil {
			out["status"] = st
		}
	}
	s.bridgeState.mu.Lock()
	out["devices"] = bridgeDevices(s.bridgeState.devices, nil)
	s.bridgeState.mu.Unlock()
	return out
}

func (s *Server) getBridge(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.bridgeOut(r.Context()))
}

func (s *Server) putBridge(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Enabled bool      `json:"enabled"`
		Hidden  *[]string `json:"hidden"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if s.bridge == nil {
		writeErr(w, http.StatusServiceUnavailable, "The Matter bridge is not bundled with this AuraCore.")
		return
	}
	if in.Hidden != nil && len(*in.Hidden) > 500 {
		writeErr(w, http.StatusBadRequest, "Too many devices.")
		return
	}
	if _, err := s.store.Update(func(c *config.Config) error {
		c.SmartHome.Bridge.Enabled = in.Enabled
		if in.Hidden != nil {
			c.SmartHome.Bridge.Hidden = *in.Hidden
		}
		return nil
	}); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	if in.Enabled {
		if err := s.startBridge(); err != nil {
			writeErr(w, http.StatusServiceUnavailable, err.Error())
			return
		}
	} else {
		s.bridge.Stop()
	}
	s.bridgeState.mu.Lock()
	s.bridgeState.dirty = true
	s.bridgeState.mu.Unlock()
	writeJSON(w, http.StatusOK, s.bridgeOut(r.Context()))
}

// resetBridge removes Google Home, Apple Home and every other app from the bridge.
func (s *Server) resetBridge(w http.ResponseWriter, r *http.Request) {
	if s.bridge == nil {
		writeErr(w, http.StatusServiceUnavailable, "The Matter bridge is not bundled with this AuraCore.")
		return
	}
	if err := s.bridge.BridgeReset(r.Context()); err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}
