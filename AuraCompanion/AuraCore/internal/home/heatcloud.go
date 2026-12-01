package home

// Adax and Mill panel heaters through their cloud APIs. Both become climate devices with the room
// temperature, the set temperature and on/off.
//
// Adax: the account ID and an API credential from the Adax app (Account → Remote API); rooms are controlled.
// Mill: the Mill app's e-mail and password are used once to sign in; only the refresh token is kept.

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

const (
	adaxPrefix = "adax:"
	millPrefix = "mill:"
)

// API addresses; variables so tests can point them at fakes.
var (
	AdaxAPI = "https://api-1.adax.no/client-api"
	MillAPI = "https://api.millnorwaycloud.com"
	millID  = regexp.MustCompile(`^[A-Za-z0-9-]{1,64}$`)
)

// CloudHeatStatus is one heater account in the snapshot, for the dashboard.
type CloudHeatStatus struct {
	Configured bool   `json:"configured"`
	Connected  bool   `json:"connected"`
	Account    string `json:"account,omitempty"`
	Devices    int    `json:"devices"`
	Error      string `json:"error,omitempty"`
}

type cloudToken struct {
	token string
	until time.Time
	for_  string
}

func (s *Service) heatJSON(ctx context.Context, method, url, token string, body any, out any) error {
	var r io.Reader
	if body != nil {
		b, _ := json.Marshal(body)
		r = bytes.NewReader(b)
	}
	req, err := http.NewRequestWithContext(ctx, method, url, r)
	if err != nil {
		return err
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	res, err := s.client.Do(req)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode == http.StatusUnauthorized || res.StatusCode == http.StatusForbidden {
		return errors.New("the account was not accepted")
	}
	if res.StatusCode < 200 || res.StatusCode > 299 {
		return fmt.Errorf("HTTP %d", res.StatusCode)
	}
	if out != nil {
		return json.NewDecoder(io.LimitReader(res.Body, 4<<20)).Decode(out)
	}
	return nil
}

// ---- Adax -------------------------------------------------------------------------------------------

func (s *Service) adaxToken(ctx context.Context, c config.AdaxAccount) (string, error) {
	key := c.AccountID + "|" + c.Secret
	s.mu.Lock()
	t := s.adaxTok
	s.mu.Unlock()
	if t.for_ == key && time.Until(t.until) > time.Minute {
		return t.token, nil
	}
	form := url.Values{"grant_type": {"password"}, "username": {c.AccountID}, "password": {c.Secret}}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, AdaxAPI+"/auth/token", strings.NewReader(form.Encode()))
	if err != nil {
		return "", err
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	res, err := s.client.Do(req)
	if err != nil {
		return "", fmt.Errorf("Adax: %w", err)
	}
	defer res.Body.Close()
	var out struct {
		AccessToken string `json:"access_token"`
		ExpiresIn   int    `json:"expires_in"`
	}
	if res.StatusCode != http.StatusOK || json.NewDecoder(io.LimitReader(res.Body, 64<<10)).Decode(&out) != nil || out.AccessToken == "" {
		return "", errors.New("Adax did not accept the account ID or credential")
	}
	if out.ExpiresIn <= 0 {
		out.ExpiresIn = 3600
	}
	s.mu.Lock()
	s.adaxTok = cloudToken{token: out.AccessToken, until: time.Now().Add(time.Duration(out.ExpiresIn) * time.Second), for_: key}
	s.mu.Unlock()
	return out.AccessToken, nil
}

type adaxRoom struct {
	ID             int64    `json:"id"`
	Name           string   `json:"name"`
	Target         *float64 `json:"targetTemperature"` // hundredths of a degree
	Temperature    *float64 `json:"temperature"`
	HeatingEnabled *bool    `json:"heatingEnabled"`
}

func (s *Service) adaxRooms(ctx context.Context, c config.AdaxAccount) ([]adaxRoom, error) {
	token, err := s.adaxToken(ctx, c)
	if err != nil {
		return nil, err
	}
	var out struct {
		Rooms []adaxRoom `json:"rooms"`
	}
	if err := s.heatJSON(ctx, http.MethodGet, AdaxAPI+"/rest/v1/content/", token, nil, &out); err != nil {
		return nil, fmt.Errorf("Adax: %w", err)
	}
	return out.Rooms, nil
}

func (s *Service) adaxPart(ctx context.Context, c config.AdaxAccount, snap *Snapshot) {
	snap.Adax = CloudHeatStatus{Configured: c.AccountID != "" && c.Secret != "", Account: c.AccountID}
	if !snap.Adax.Configured {
		return
	}
	rooms, err := s.adaxRooms(ctx, c)
	if err != nil {
		snap.Adax.Error = err.Error()
		return
	}
	snap.Adax.Connected = true
	for _, r := range rooms {
		on := r.HeatingEnabled == nil || *r.HeatingEnabled
		dev := Device{ID: fmt.Sprintf("%s%d", adaxPrefix, r.ID), Name: r.Name, Room: r.Name, Kind: "climate", Unit: "°C",
			Available: true, On: on, State: map[bool]string{true: "heat", false: "off"}[on]}
		if r.Temperature != nil {
			v := math.Round(*r.Temperature) / 100
			dev.Value = &v
		}
		if r.Target != nil {
			v := math.Round(*r.Target) / 100
			dev.Target = &v
		}
		snap.Devices = append(snap.Devices, dev)
		snap.Adax.Devices++
	}
}

func (s *Service) adaxDo(ctx context.Context, a Action) error {
	id, err := strconv.ParseInt(strings.TrimPrefix(a.EntityID, adaxPrefix), 10, 64)
	if err != nil {
		return ErrBadArgs
	}
	c := s.settings().Adax
	room := map[string]any{"id": id}
	switch a.Action {
	case "temperature":
		if a.Value == nil || *a.Value < 5 || *a.Value > 35 {
			return ErrBadArgs
		}
		room["targetTemperature"] = strconv.Itoa(int(math.Round(*a.Value * 100)))
	case "on", "off", "toggle":
		want := a.Action == "on"
		if a.Action == "toggle" {
			rooms, err := s.adaxRooms(ctx, c)
			if err != nil {
				return err
			}
			want = true
			for _, r := range rooms {
				if r.ID == id && (r.HeatingEnabled == nil || *r.HeatingEnabled) {
					want = false
				}
			}
		}
		room["heatingEnabled"] = want
	default:
		return ErrBadArgs
	}
	token, err := s.adaxToken(ctx, c)
	if err != nil {
		return err
	}
	if err := s.heatJSON(ctx, http.MethodPost, AdaxAPI+"/rest/v1/control/", token, map[string]any{"rooms": []any{room}}, nil); err != nil {
		return fmt.Errorf("Adax: %w", err)
	}
	return nil
}

// ConnectAdax checks the account by reading its rooms, then saves it.
func (s *Service) ConnectAdax(ctx context.Context, c config.AdaxAccount) (int, error) {
	if c.AccountID == "" || c.Secret == "" {
		return 0, errors.New("enter the Adax account ID and credential")
	}
	rooms, err := s.adaxRooms(ctx, c)
	if err != nil {
		return 0, err
	}
	_, err = s.store.Update(func(cfg *config.Config) error {
		cfg.SmartHome.Adax = c
		return nil
	})
	return len(rooms), err
}

// ---- Mill -------------------------------------------------------------------------------------------

type millTokens struct {
	IDToken      string `json:"idToken"`
	RefreshToken string `json:"refreshToken"`
}

// ConnectMill signs in once and keeps only the refresh token.
func (s *Service) ConnectMill(ctx context.Context, user, password string) (int, error) {
	var t millTokens
	if err := s.heatJSON(ctx, http.MethodPost, MillAPI+"/customer/auth/sign-in", "", map[string]string{"login": user, "password": password}, &t); err != nil || t.RefreshToken == "" {
		return 0, errors.New("Mill did not accept the e-mail or password")
	}
	s.mu.Lock()
	s.millTok = cloudToken{token: t.IDToken, until: time.Now().Add(9 * time.Minute), for_: t.RefreshToken}
	s.mu.Unlock()
	c := config.MillAccount{User: user, Refresh: t.RefreshToken}
	devices, err := s.millDevices(ctx, c)
	if err != nil {
		return 0, err
	}
	_, err = s.store.Update(func(cfg *config.Config) error {
		cfg.SmartHome.Mill = c
		return nil
	})
	return len(devices), err
}

// millToken renews the short-lived ID token with the refresh token (and saves a new refresh token if Mill sends one).
func (s *Service) millToken(ctx context.Context, c config.MillAccount) (string, error) {
	s.mu.Lock()
	t := s.millTok
	s.mu.Unlock()
	if t.token != "" && t.for_ == c.Refresh && time.Until(t.until) > 30*time.Second {
		return t.token, nil
	}
	var out millTokens
	if err := s.heatJSON(ctx, http.MethodPost, MillAPI+"/customer/auth/refresh", c.Refresh, nil, &out); err != nil || out.IDToken == "" {
		return "", errors.New("Mill: sign in again")
	}
	refresh := c.Refresh
	if out.RefreshToken != "" && out.RefreshToken != c.Refresh {
		refresh = out.RefreshToken
		_, _ = s.store.Update(func(cfg *config.Config) error {
			if cfg.SmartHome.Mill.Refresh == c.Refresh {
				cfg.SmartHome.Mill.Refresh = refresh
			}
			return nil
		})
	}
	s.mu.Lock()
	s.millTok = cloudToken{token: out.IDToken, until: time.Now().Add(9 * time.Minute), for_: refresh}
	s.mu.Unlock()
	return out.IDToken, nil
}

type millDevice struct {
	ID          string `json:"deviceId"`
	Name        string `json:"customName"`
	IsEnabled   bool   `json:"isEnabled"`
	IsConnected *bool  `json:"isConnected"`
	Type        struct {
		Parent struct {
			Name string `json:"name"`
		} `json:"parentType"`
	} `json:"deviceType"`
	Metrics struct {
		Ambient *float64 `json:"temperatureAmbient"`
		Temp    *float64 `json:"temperature"`
	} `json:"lastMetrics"`
	Settings struct {
		Reported struct {
			Normal *float64 `json:"temperature_normal"`
		} `json:"reported"`
	} `json:"deviceSettings"`
	room string
}

func (s *Service) millDevices(ctx context.Context, c config.MillAccount) ([]millDevice, error) {
	token, err := s.millToken(ctx, c)
	if err != nil {
		return nil, err
	}
	var houses struct {
		Own []struct {
			ID string `json:"id"`
		} `json:"ownHouses"`
		Shared []struct {
			ID string `json:"id"`
		} `json:"sharedHouses"`
	}
	if err := s.heatJSON(ctx, http.MethodGet, MillAPI+"/houses", token, nil, &houses); err != nil {
		return nil, fmt.Errorf("Mill: %w", err)
	}
	var out []millDevice
	for _, h := range append(houses.Own, houses.Shared...) {
		if !millID.MatchString(h.ID) {
			continue
		}
		var rooms []struct {
			RoomName string       `json:"roomName"`
			Devices  []millDevice `json:"devices"`
		}
		if err := s.heatJSON(ctx, http.MethodGet, MillAPI+"/houses/"+h.ID+"/devices", token, nil, &rooms); err != nil {
			return nil, fmt.Errorf("Mill: %w", err)
		}
		for _, r := range rooms {
			for _, d := range r.Devices {
				d.room = r.RoomName
				out = append(out, d)
			}
		}
	}
	return out, nil
}

func (s *Service) millPart(ctx context.Context, c config.MillAccount, snap *Snapshot) {
	snap.Mill = CloudHeatStatus{Configured: c.Refresh != "", Account: c.User}
	if !snap.Mill.Configured {
		return
	}
	list, err := s.millDevices(ctx, c)
	if err != nil {
		snap.Mill.Error = err.Error()
		return
	}
	snap.Mill.Connected = true
	for _, d := range list {
		if !millID.MatchString(d.ID) || d.Type.Parent.Name != "Heaters" {
			continue
		}
		dev := Device{ID: millPrefix + d.ID, Name: d.Name, Room: d.room, Kind: "climate", Unit: "°C",
			Available: d.IsConnected == nil || *d.IsConnected, On: d.IsEnabled, State: map[bool]string{true: "heat", false: "off"}[d.IsEnabled]}
		if v := d.Metrics.Ambient; v != nil {
			dev.Value = v
		} else if v := d.Metrics.Temp; v != nil {
			dev.Value = v
		}
		dev.Target = d.Settings.Reported.Normal
		snap.Devices = append(snap.Devices, dev)
		snap.Mill.Devices++
	}
}

func (s *Service) millDo(ctx context.Context, a Action) error {
	id := strings.TrimPrefix(a.EntityID, millPrefix)
	if !millID.MatchString(id) {
		return ErrBadArgs
	}
	c := s.settings().Mill
	body := map[string]any{"deviceType": "Heaters"}
	switch a.Action {
	case "temperature":
		if a.Value == nil || *a.Value < 5 || *a.Value > 35 {
			return ErrBadArgs
		}
		body["enabled"] = true
		body["settings"] = map[string]any{"operation_mode": "control_individually", "temperature_normal": *a.Value}
	case "on", "off", "toggle":
		want := a.Action == "on"
		if a.Action == "toggle" {
			list, err := s.millDevices(ctx, c)
			if err != nil {
				return err
			}
			want = true
			for _, d := range list {
				if d.ID == id && d.IsEnabled {
					want = false
				}
			}
		}
		body["enabled"] = want
	default:
		return ErrBadArgs
	}
	token, err := s.millToken(ctx, c)
	if err != nil {
		return err
	}
	if err := s.heatJSON(ctx, http.MethodPatch, MillAPI+"/devices/"+id+"/settings", token, body, nil); err != nil {
		return fmt.Errorf("Mill: %w", err)
	}
	return nil
}

// ForgetHeat disconnects "adax" or "mill" (the heaters keep working in their apps).
func (s *Service) ForgetHeat(which string) error {
	_, err := s.store.Update(func(cfg *config.Config) error {
		switch which {
		case "adax":
			cfg.SmartHome.Adax = config.AdaxAccount{}
		case "mill":
			cfg.SmartHome.Mill = config.MillAccount{}
		default:
			return ErrBadArgs
		}
		return nil
	})
	s.mu.Lock()
	s.adaxTok, s.millTok = cloudToken{}, cloudToken{}
	s.mu.Unlock()
	return err
}
