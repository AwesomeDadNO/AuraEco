package web

import (
	"context"
	"errors"
	"net/http"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/core"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/energy"
)

// energyModule is power price, Tibber and EV chargers: a module, because the prices are for Norway only so far.
// It is off on a new install and on where it was set up before it became a module; the owner switches it either
// way under System → Modules. Reading is open to the admin page and paired devices with remote-control rights
// (AuraBox, AuraAmp); changing setup and controlling chargers is admin only.
type energyModule struct{ s *Server }

func (energyModule) ID() string   { return "energy" }
func (energyModule) Name() string { return "Energy" }

func (m energyModule) Register(h *core.Host) error {
	s := m.s
	h.Handle("GET", "", core.AdminOrRemote, s.getEnergy)
	h.Handle("PUT", "/price", core.Admin, s.putEnergyPrice)
	h.Handle("PUT", "/tibber", core.Admin, s.connectEnergyAccount("tibber"))
	h.Handle("PUT", "/easee", core.Admin, s.connectEnergyAccount("easee"))
	h.Handle("PUT", "/zaptec", core.Admin, s.connectEnergyAccount("zaptec"))
	h.Handle("DELETE", "/{account}", core.Admin, s.forgetEnergyAccount)
	h.Handle("POST", "/chargers/{id}/action", core.Admin, s.chargerAction)
	h.Handle("PUT", "/chargers/{id}/smart", core.Admin, s.chargerSmart)
	return nil
}

// EnabledByDefault keeps energy on for a home that had it set up before it became a module.
func (m energyModule) EnabledByDefault() bool {
	e := m.s.store.Get().Energy
	return e.Zone != "" || e.TibberToken != "" || e.EaseeRefresh != "" || e.ZaptecUser != ""
}

// Run is smart charging and the Tibber live stream, while the module is on.
func (m energyModule) Run(ctx context.Context) {
	go m.s.energy.RunSmartCharging(ctx)
	m.s.energy.RunTibberLive(ctx)
}

func (s *Server) getEnergy(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	writeJSON(w, http.StatusOK, s.energy.Snapshot(ctx))
}

func (s *Server) putEnergyPrice(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Zone       string `json:"zone"`
		IncludeVAT bool   `json:"include_vat"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if in.Zone != "" && !energy.Zones[in.Zone] {
		writeErr(w, http.StatusBadRequest, "Pick a price zone NO1–NO5.")
		return
	}
	if _, err := s.store.Update(func(c *config.Config) error {
		c.Energy.Zone, c.Energy.IncludeVAT = in.Zone, in.IncludeVAT
		return nil
	}); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	s.getEnergy(w, r)
}

func (s *Server) connectEnergyAccount(which string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		var in struct {
			Token    string `json:"token"`
			User     string `json:"user"`
			Password string `json:"password"`
		}
		if !readJSON(w, r, &in) {
			return
		}
		in.Token, in.User = strings.TrimSpace(in.Token), strings.TrimSpace(in.User)
		if len(in.Token) > 200 || len(in.User) > 200 || len(in.Password) > 200 {
			writeErr(w, http.StatusBadRequest, "Too long.")
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 30*time.Second)
		defer cancel()
		var err error
		switch which {
		case "tibber":
			if in.Token == "" {
				writeErr(w, http.StatusBadRequest, "Enter the Tibber access token.")
				return
			}
			err = s.energy.ConnectTibber(ctx, in.Token)
		case "easee":
			if in.User == "" || in.Password == "" {
				writeErr(w, http.StatusBadRequest, "Enter the Easee user name and password.")
				return
			}
			err = s.energy.ConnectEasee(ctx, in.User, in.Password)
		case "zaptec":
			if in.User == "" || in.Password == "" {
				writeErr(w, http.StatusBadRequest, "Enter the Zaptec user name and password.")
				return
			}
			err = s.energy.ConnectZaptec(ctx, in.User, in.Password)
		}
		if err != nil {
			writeErr(w, http.StatusBadGateway, err.Error())
			return
		}
		s.getEnergy(w, r)
	}
}

func (s *Server) forgetEnergyAccount(w http.ResponseWriter, r *http.Request) {
	if err := s.energy.Forget(r.PathValue("account")); err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) chargerAction(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Action string `json:"action"` // start or stop
	}
	if !readJSON(w, r, &in) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	if err := s.energy.ChargerAction(ctx, r.PathValue("id"), in.Action); err != nil {
		status := http.StatusBadGateway
		if errors.Is(err, energy.ErrBadArgs) {
			status = http.StatusBadRequest
		}
		writeErr(w, status, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) chargerSmart(w http.ResponseWriter, r *http.Request) {
	var in config.SmartCharge
	if !readJSON(w, r, &in) {
		return
	}
	if err := s.energy.SetSmart(r.PathValue("id"), in); err != nil {
		writeErr(w, http.StatusBadRequest, "Pick 1–12 hours and a time between 0 and 23.")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}
