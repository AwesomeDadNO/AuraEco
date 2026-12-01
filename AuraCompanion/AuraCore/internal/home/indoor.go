package home

// Indoor climate from Airthings (radon, CO₂, VOC, temperature, humidity, pressure) and Netatmo (weather
// station readings and Energy thermostat rooms). Readings become sensor devices; Netatmo rooms become
// climate devices whose set temperature can be changed.
//
// Airthings: an API client from dashboard.airthings.com (Integrations → API), client-credentials flow.
// Netatmo: an app from dev.netatmo.com; its token generator gives a refresh token (scopes read_station,
// read_thermostat, write_thermostat). Netatmo rotates refresh tokens, so AuraCore saves each new one.

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

const (
	airthingsPrefix = "airthings:"
	netatmoPrefix   = "netatmo:"
)

// API addresses; variables so tests can point them at fakes.
var (
	AirthingsAuth = "https://accounts-api.airthings.com/v1/token"
	AirthingsAPI  = "https://ext-api.airthings.com/v1"
	NetatmoAPI    = "https://api.netatmo.com"
	indoorID      = regexp.MustCompile(`^[A-Za-z0-9:_.-]{1,64}$`)
)

type indoorCache struct {
	airthings   []Device
	airthingsAt time.Time
	netatmo     []Device
	netatmoAt   time.Time
	netatmoHome map[string]string // room id -> home id
}

// airthingsSensors maps Airthings sample names to unit, device class and label.
var airthingsSensors = []struct{ key, unit, class, label string }{
	{"radonShortTermAvg", "Bq/m³", "radon", "Radon"}, {"co2", "ppm", "carbon_dioxide", "CO₂"},
	{"voc", "ppb", "volatile_organic_compounds", "VOC"}, {"temp", "°C", "temperature", ""},
	{"humidity", "%", "humidity", "humidity"}, {"pressure", "hPa", "pressure", "pressure"},
	{"pm25", "µg/m³", "pm25", "PM2.5"},
}

func (s *Service) airthingsToken(ctx context.Context, c config.AirthingsAccount) (string, error) {
	key := c.ClientID + "|" + c.Secret
	s.mu.Lock()
	t := s.airthingsTok
	s.mu.Unlock()
	if t.for_ == key && time.Until(t.until) > time.Minute {
		return t.token, nil
	}
	var out struct {
		AccessToken string `json:"access_token"`
		ExpiresIn   int    `json:"expires_in"`
	}
	body := map[string]any{"grant_type": "client_credentials", "client_id": c.ClientID, "client_secret": c.Secret, "scope": []string{"read:device:current_values"}}
	if err := s.heatJSON(ctx, http.MethodPost, AirthingsAuth, "", body, &out); err != nil || out.AccessToken == "" {
		return "", errors.New("Airthings did not accept the client ID or secret")
	}
	s.mu.Lock()
	s.airthingsTok = cloudToken{token: out.AccessToken, until: time.Now().Add(time.Duration(max(out.ExpiresIn, 300)) * time.Second), for_: key}
	s.mu.Unlock()
	return out.AccessToken, nil
}

// airthingsDevices reads every device's latest samples, at most every five minutes (the API allows 120 calls an hour).
func (s *Service) airthingsDevices(ctx context.Context, c config.AirthingsAccount, fresh bool) ([]Device, error) {
	s.mu.Lock()
	cached, at := s.indoor.airthings, s.indoor.airthingsAt
	s.mu.Unlock()
	if !fresh && cached != nil && time.Since(at) < 5*time.Minute {
		return cached, nil
	}
	token, err := s.airthingsToken(ctx, c)
	if err != nil {
		return nil, err
	}
	var list struct {
		Devices []struct {
			ID      string `json:"id"`
			Type    string `json:"deviceType"`
			Segment struct {
				Name string `json:"name"`
			} `json:"segment"`
			Location struct {
				Name string `json:"name"`
			} `json:"location"`
		} `json:"devices"`
	}
	if err := s.heatJSON(ctx, http.MethodGet, AirthingsAPI+"/devices", token, nil, &list); err != nil {
		return nil, fmt.Errorf("Airthings: %w", err)
	}
	out := []Device{}
	for _, d := range list.Devices {
		if !indoorID.MatchString(d.ID) || d.Type == "HUB" {
			continue
		}
		var samples struct {
			Data map[string]any `json:"data"`
		}
		if err := s.heatJSON(ctx, http.MethodGet, AirthingsAPI+"/devices/"+d.ID+"/latest-samples", token, nil, &samples); err != nil {
			continue
		}
		name := d.Segment.Name
		if name == "" {
			name = "Airthings " + d.ID
		}
		for _, sn := range airthingsSensors {
			v, ok := samples.Data[sn.key].(float64)
			if !ok {
				continue
			}
			v = math.Round(v*10) / 10
			label := name
			if sn.label != "" {
				label = name + " " + sn.label
			}
			out = append(out, Device{ID: airthingsPrefix + d.ID + ":" + sn.key, Name: label, Room: name, Kind: "sensor",
				Value: &v, Unit: sn.unit, DeviceClass: sn.class, Available: true, State: fmt.Sprint(v)})
		}
	}
	s.mu.Lock()
	s.indoor.airthings, s.indoor.airthingsAt = out, time.Now()
	s.mu.Unlock()
	return out, nil
}

// ---- Netatmo ----------------------------------------------------------------------------------------

func (s *Service) netatmoToken(ctx context.Context, c config.NetatmoAccount) (string, error) {
	s.mu.Lock()
	t := s.netatmoTok
	s.mu.Unlock()
	if t.for_ == c.Refresh && time.Until(t.until) > time.Minute {
		return t.token, nil
	}
	form := url.Values{"grant_type": {"refresh_token"}, "refresh_token": {c.Refresh}, "client_id": {c.ClientID}, "client_secret": {c.Secret}}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, NetatmoAPI+"/oauth2/token", strings.NewReader(form.Encode()))
	if err != nil {
		return "", err
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	res, err := s.client.Do(req)
	if err != nil {
		return "", fmt.Errorf("Netatmo: %w", err)
	}
	defer res.Body.Close()
	var out struct {
		AccessToken  string `json:"access_token"`
		RefreshToken string `json:"refresh_token"`
		ExpiresIn    int    `json:"expires_in"`
	}
	if res.StatusCode != http.StatusOK || json.NewDecoder(io.LimitReader(res.Body, 64<<10)).Decode(&out) != nil || out.AccessToken == "" {
		return "", errors.New("Netatmo did not accept the app keys or refresh token")
	}
	refresh := c.Refresh
	if out.RefreshToken != "" && out.RefreshToken != c.Refresh {
		refresh = out.RefreshToken
		_, _ = s.store.Update(func(cfg *config.Config) error {
			if cfg.SmartHome.Netatmo.Refresh == c.Refresh {
				cfg.SmartHome.Netatmo.Refresh = refresh
			}
			return nil
		})
	}
	s.mu.Lock()
	s.netatmoTok = cloudToken{token: out.AccessToken, until: time.Now().Add(time.Duration(max(out.ExpiresIn, 300)) * time.Second), for_: refresh}
	s.mu.Unlock()
	return out.AccessToken, nil
}

func (s *Service) netatmoGet(ctx context.Context, c config.NetatmoAccount, path string, out any) error {
	token, err := s.netatmoToken(ctx, c)
	if err != nil {
		return err
	}
	return s.heatJSON(ctx, http.MethodGet, NetatmoAPI+path, token, nil, out)
}

// netatmoDevices reads weather stations and thermostat rooms, at most every five minutes.
func (s *Service) netatmoDevices(ctx context.Context, c config.NetatmoAccount, fresh bool) ([]Device, error) {
	s.mu.Lock()
	cached, at := s.indoor.netatmo, s.indoor.netatmoAt
	s.mu.Unlock()
	if !fresh && cached != nil && time.Since(at) < 5*time.Minute {
		return cached, nil
	}
	out := []Device{}
	homeOf := map[string]string{}
	reading := func(id, name, room, key string, v float64, unit, class string) {
		v = math.Round(v*10) / 10
		out = append(out, Device{ID: netatmoPrefix + id + ":" + key, Name: name, Room: room, Kind: "sensor", Value: &v,
			Unit: unit, DeviceClass: class, Available: true, State: fmt.Sprint(v)})
	}
	addDash := func(id, name string, d map[string]any) {
		if v, ok := d["Temperature"].(float64); ok {
			reading(id, name, name, "temperature", v, "°C", "temperature")
		}
		if v, ok := d["Humidity"].(float64); ok {
			reading(id, name+" humidity", name, "humidity", v, "%", "humidity")
		}
		if v, ok := d["CO2"].(float64); ok {
			reading(id, name+" CO₂", name, "co2", v, "ppm", "carbon_dioxide")
		}
	}
	var stations struct {
		Body struct {
			Devices []struct {
				ID      string         `json:"_id"`
				Name    string         `json:"module_name"`
				Station string         `json:"station_name"`
				Dash    map[string]any `json:"dashboard_data"`
				Modules []struct {
					ID   string         `json:"_id"`
					Name string         `json:"module_name"`
					Dash map[string]any `json:"dashboard_data"`
				} `json:"modules"`
			} `json:"devices"`
		} `json:"body"`
	}
	stationErr := s.netatmoGet(ctx, c, "/api/getstationsdata", &stations)
	for _, d := range stations.Body.Devices {
		name := d.Name
		if name == "" {
			name = d.Station
		}
		if indoorID.MatchString(d.ID) {
			addDash(d.ID, name, d.Dash)
		}
		for _, m := range d.Modules {
			if indoorID.MatchString(m.ID) {
				addDash(m.ID, m.Name, m.Dash)
			}
		}
	}
	var homes struct {
		Body struct {
			Homes []struct {
				ID    string `json:"id"`
				Rooms []struct {
					ID   string `json:"id"`
					Name string `json:"name"`
				} `json:"rooms"`
			} `json:"homes"`
		} `json:"body"`
	}
	homesErr := s.netatmoGet(ctx, c, "/api/homesdata", &homes)
	for _, h := range homes.Body.Homes {
		if !indoorID.MatchString(h.ID) {
			continue
		}
		names := map[string]string{}
		for _, r := range h.Rooms {
			names[r.ID] = r.Name
		}
		var st struct {
			Body struct {
				Home struct {
					Rooms []struct {
						ID       string   `json:"id"`
						Measured *float64 `json:"therm_measured_temperature"`
						Setpoint *float64 `json:"therm_setpoint_temperature"`
						Reach    *bool    `json:"reachable"`
					} `json:"rooms"`
				} `json:"home"`
			} `json:"body"`
		}
		if s.netatmoGet(ctx, c, "/api/homestatus?home_id="+url.QueryEscape(h.ID), &st) != nil {
			continue
		}
		for _, r := range st.Body.Home.Rooms {
			if r.Setpoint == nil || !indoorID.MatchString(r.ID) {
				continue // rooms without a thermostat or valve
			}
			homeOf[r.ID] = h.ID
			out = append(out, Device{ID: netatmoPrefix + "room:" + r.ID, Name: names[r.ID], Room: names[r.ID], Kind: "climate", Unit: "°C",
				On: true, State: "heat", Value: r.Measured, Target: r.Setpoint, Available: r.Reach == nil || *r.Reach})
		}
	}
	if stationErr != nil && homesErr != nil {
		return nil, fmt.Errorf("Netatmo: %w", stationErr)
	}
	s.mu.Lock()
	s.indoor.netatmo, s.indoor.netatmoAt, s.indoor.netatmoHome = out, time.Now(), homeOf
	s.mu.Unlock()
	return out, nil
}

func (s *Service) indoorPart(ctx context.Context, sh config.SmartHome, snap *Snapshot) {
	snap.Airthings = CloudHeatStatus{Configured: sh.Airthings.ClientID != "" && sh.Airthings.Secret != "", Account: sh.Airthings.ClientID}
	if snap.Airthings.Configured {
		if list, err := s.airthingsDevices(ctx, sh.Airthings, false); err != nil {
			snap.Airthings.Error = err.Error()
		} else {
			snap.Airthings.Connected, snap.Airthings.Devices = true, len(list)
			snap.Devices = append(snap.Devices, list...)
		}
	}
	snap.Netatmo = CloudHeatStatus{Configured: sh.Netatmo.Refresh != "", Account: sh.Netatmo.ClientID}
	if snap.Netatmo.Configured {
		if list, err := s.netatmoDevices(ctx, sh.Netatmo, false); err != nil {
			snap.Netatmo.Error = err.Error()
		} else {
			snap.Netatmo.Connected, snap.Netatmo.Devices = true, len(list)
			snap.Devices = append(snap.Devices, list...)
		}
	}
}

// netatmoDo sets a thermostat room's temperature (manual mode, three hours, as the Netatmo app does).
func (s *Service) netatmoDo(ctx context.Context, a Action) error {
	room, ok := strings.CutPrefix(strings.TrimPrefix(a.EntityID, netatmoPrefix), "room:")
	if !ok || !indoorID.MatchString(room) || a.Action != "temperature" || a.Value == nil || *a.Value < 7 || *a.Value > 30 {
		return ErrBadArgs
	}
	c := s.settings().Netatmo
	s.mu.Lock()
	home := s.indoor.netatmoHome[room]
	s.mu.Unlock()
	if home == "" {
		if _, err := s.netatmoDevices(ctx, c, true); err != nil {
			return err
		}
		s.mu.Lock()
		home = s.indoor.netatmoHome[room]
		s.mu.Unlock()
		if home == "" {
			return ErrBadArgs
		}
	}
	token, err := s.netatmoToken(ctx, c)
	if err != nil {
		return err
	}
	q := url.Values{"home_id": {home}, "room_id": {room}, "mode": {"manual"}, "temp": {fmt.Sprint(*a.Value)},
		"endtime": {fmt.Sprint(time.Now().Add(3 * time.Hour).Unix())}}
	if err := s.heatJSON(ctx, http.MethodPost, NetatmoAPI+"/api/setroomthermpoint?"+q.Encode(), token, nil, nil); err != nil {
		return fmt.Errorf("Netatmo: %w", err)
	}
	s.mu.Lock()
	s.indoor.netatmoAt = time.Time{}
	s.mu.Unlock()
	return nil
}

// ConnectAirthings / ConnectNetatmo check the keys by reading the devices, then save them.
func (s *Service) ConnectAirthings(ctx context.Context, c config.AirthingsAccount) (int, error) {
	s.mu.Lock()
	s.airthingsTok = cloudToken{}
	s.mu.Unlock()
	list, err := s.airthingsDevices(ctx, c, true)
	if err != nil {
		return 0, err
	}
	_, err = s.store.Update(func(cfg *config.Config) error { cfg.SmartHome.Airthings = c; return nil })
	return len(list), err
}

func (s *Service) ConnectNetatmo(ctx context.Context, c config.NetatmoAccount) (int, error) {
	s.mu.Lock()
	s.netatmoTok = cloudToken{}
	s.mu.Unlock()
	// Save first: the token refresh may rotate the refresh token, and the new one must be kept.
	_, err := s.store.Update(func(cfg *config.Config) error { cfg.SmartHome.Netatmo = c; return nil })
	if err != nil {
		return 0, err
	}
	list, err := s.netatmoDevices(ctx, c, true)
	if err != nil {
		_, _ = s.store.Update(func(cfg *config.Config) error { cfg.SmartHome.Netatmo = config.NetatmoAccount{}; return nil })
		return 0, err
	}
	return len(list), nil
}

// ForgetIndoor disconnects "airthings" or "netatmo".
func (s *Service) ForgetIndoor(which string) error {
	_, err := s.store.Update(func(cfg *config.Config) error {
		switch which {
		case "airthings":
			cfg.SmartHome.Airthings = config.AirthingsAccount{}
		case "netatmo":
			cfg.SmartHome.Netatmo = config.NetatmoAccount{}
		default:
			return ErrBadArgs
		}
		return nil
	})
	s.mu.Lock()
	s.indoor = indoorCache{}
	s.mu.Unlock()
	return err
}
