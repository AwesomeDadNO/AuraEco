package energy

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

var (
	ErrBadArgs = errors.New("invalid request")
	chargerID  = regexp.MustCompile(`^[A-Za-z0-9-]{3,64}$`)
	// API addresses; variables so tests can point them at fakes.
	EaseeAPI  = "https://api.easee.com"
	ZaptecAPI = "https://api.zaptec.com"
)

func (s *Service) jsonCall(ctx context.Context, method, url, token string, body any, out any) error {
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
	req.Header.Set("Accept", "application/json")
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	res, err := s.client.Do(req)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode == http.StatusUnauthorized || res.StatusCode == http.StatusForbidden {
		return errUnauthorized
	}
	if res.StatusCode < 200 || res.StatusCode > 299 {
		return fmt.Errorf("HTTP %d", res.StatusCode)
	}
	if out != nil {
		return json.NewDecoder(io.LimitReader(res.Body, 4<<20)).Decode(out)
	}
	return nil
}

var errUnauthorized = errors.New("the account was not accepted")

// ---- Easee ------------------------------------------------------------------------------------------

type easeeTokens struct {
	AccessToken  string `json:"accessToken"`
	ExpiresIn    int    `json:"expiresIn"`
	RefreshToken string `json:"refreshToken"`
}

// ConnectEasee logs in once with the password and keeps only the refresh token.
func (s *Service) ConnectEasee(ctx context.Context, user, password string) error {
	var t easeeTokens
	if err := s.jsonCall(ctx, http.MethodPost, EaseeAPI+"/api/accounts/login", "", map[string]string{"userName": user, "password": password}, &t); err != nil {
		return fmt.Errorf("Easee: %w", err)
	}
	if t.RefreshToken == "" {
		return errors.New("Easee sent no refresh token")
	}
	s.setEaseeToken(t)
	_, err := s.store.Update(func(c *config.Config) error {
		c.Energy.EaseeUser, c.Energy.EaseeRefresh = user, t.RefreshToken
		return nil
	})
	return err
}

func (s *Service) setEaseeToken(t easeeTokens) {
	if t.ExpiresIn <= 0 {
		t.ExpiresIn = 3600
	}
	s.mu.Lock()
	s.easee = tokenCache{token: t.AccessToken, until: s.now().Add(time.Duration(t.ExpiresIn) * time.Second), for_: t.RefreshToken}
	s.mu.Unlock()
}

func (s *Service) easeeToken(ctx context.Context) (string, error) {
	c := s.store.Get().Energy
	if c.EaseeRefresh == "" {
		return "", errors.New("Easee is not connected")
	}
	s.mu.Lock()
	tc := s.easee
	s.mu.Unlock()
	if tc.token != "" && tc.until.Sub(s.now()) > time.Minute {
		return tc.token, nil
	}
	var t easeeTokens
	if err := s.jsonCall(ctx, http.MethodPost, EaseeAPI+"/api/accounts/refresh_token", "",
		map[string]string{"accessToken": tc.token, "refreshToken": c.EaseeRefresh}, &t); err != nil {
		return "", fmt.Errorf("Easee: log in again (%w)", err)
	}
	s.setEaseeToken(t)
	if t.RefreshToken != "" && t.RefreshToken != c.EaseeRefresh {
		_, _ = s.store.Update(func(cfg *config.Config) error {
			cfg.Energy.EaseeRefresh = t.RefreshToken
			return nil
		})
	}
	return t.AccessToken, nil
}

// Easee charger op modes: 1 disconnected, 2 awaiting start, 3 charging, 4 completed, 5 error, 6 ready, 7 awaiting authorization.
func easeeState(mode int) string {
	switch mode {
	case 1:
		return "disconnected"
	case 2, 6, 7:
		return "waiting"
	case 3:
		return "charging"
	case 4:
		return "completed"
	case 5:
		return "error"
	}
	return "unknown"
}

func (s *Service) easeeChargers(ctx context.Context) ([]Charger, error) {
	token, err := s.easeeToken(ctx)
	if err != nil {
		return nil, err
	}
	var list []struct {
		ID   string `json:"id"`
		Name string `json:"name"`
	}
	if err := s.jsonCall(ctx, http.MethodGet, EaseeAPI+"/api/chargers", token, nil, &list); err != nil {
		return nil, fmt.Errorf("Easee: %w", err)
	}
	var out []Charger
	for _, ch := range list {
		if !chargerID.MatchString(ch.ID) {
			continue
		}
		c := Charger{ID: "easee:" + ch.ID, Name: ch.Name, Provider: "Easee", State: "unknown"}
		var st struct {
			ChargerOpMode int     `json:"chargerOpMode"`
			TotalPower    float64 `json:"totalPower"` // kW
			IsOnline      bool    `json:"isOnline"`
		}
		if s.jsonCall(ctx, http.MethodGet, EaseeAPI+"/api/chargers/"+ch.ID+"/state", token, nil, &st) == nil {
			c.Online, c.State, c.PowerKW = st.IsOnline, easeeState(st.ChargerOpMode), st.TotalPower
		}
		out = append(out, c)
	}
	return out, nil
}

func (s *Service) easeeCommand(ctx context.Context, id string, start bool) error {
	if !chargerID.MatchString(id) {
		return ErrBadArgs
	}
	token, err := s.easeeToken(ctx)
	if err != nil {
		return err
	}
	cmd := "pause_charging"
	if start {
		cmd = "resume_charging"
	}
	if err := s.jsonCall(ctx, http.MethodPost, EaseeAPI+"/api/chargers/"+id+"/commands/"+cmd, token, nil, nil); err != nil {
		return fmt.Errorf("Easee: %w", err)
	}
	return nil
}

// ---- Zaptec -----------------------------------------------------------------------------------------

// ConnectZaptec checks the account by logging in, then saves it.
func (s *Service) ConnectZaptec(ctx context.Context, user, password string) error {
	if _, err := s.zaptecLogin(ctx, user, password); err != nil {
		return err
	}
	_, err := s.store.Update(func(c *config.Config) error {
		c.Energy.ZaptecUser, c.Energy.ZaptecPassword = user, password
		return nil
	})
	return err
}

func (s *Service) zaptecLogin(ctx context.Context, user, password string) (string, error) {
	form := url.Values{"grant_type": {"password"}, "username": {user}, "password": {password}}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, ZaptecAPI+"/oauth/token", strings.NewReader(form.Encode()))
	if err != nil {
		return "", err
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	res, err := s.client.Do(req)
	if err != nil {
		return "", fmt.Errorf("Zaptec: %w", err)
	}
	defer res.Body.Close()
	var out struct {
		AccessToken string `json:"access_token"`
		ExpiresIn   int    `json:"expires_in"`
	}
	if res.StatusCode != http.StatusOK || json.NewDecoder(io.LimitReader(res.Body, 64<<10)).Decode(&out) != nil || out.AccessToken == "" {
		return "", errors.New("Zaptec did not accept the user name or password")
	}
	if out.ExpiresIn <= 0 {
		out.ExpiresIn = 3600
	}
	s.mu.Lock()
	s.zaptec = tokenCache{token: out.AccessToken, until: s.now().Add(time.Duration(out.ExpiresIn) * time.Second), for_: user}
	s.mu.Unlock()
	return out.AccessToken, nil
}

func (s *Service) zaptecToken(ctx context.Context) (string, error) {
	c := s.store.Get().Energy
	if c.ZaptecUser == "" || c.ZaptecPassword == "" {
		return "", errors.New("Zaptec is not connected")
	}
	s.mu.Lock()
	tc := s.zaptec
	s.mu.Unlock()
	if tc.token != "" && tc.for_ == c.ZaptecUser && tc.until.Sub(s.now()) > time.Minute {
		return tc.token, nil
	}
	return s.zaptecLogin(ctx, c.ZaptecUser, c.ZaptecPassword)
}

// Zaptec state 710 (ChargerOperationMode): 1 disconnected, 2 connected requesting, 3 charging, 5 finished.
func zaptecState(mode string) string {
	switch mode {
	case "1":
		return "disconnected"
	case "2":
		return "waiting"
	case "3":
		return "charging"
	case "5":
		return "completed"
	}
	return "unknown"
}

func (s *Service) zaptecChargers(ctx context.Context) ([]Charger, error) {
	token, err := s.zaptecToken(ctx)
	if err != nil {
		return nil, err
	}
	var list struct {
		Data []struct {
			ID       string `json:"Id"`
			Name     string `json:"Name"`
			IsOnline bool   `json:"IsOnline"`
		} `json:"Data"`
	}
	if err := s.jsonCall(ctx, http.MethodGet, ZaptecAPI+"/api/chargers", token, nil, &list); err != nil {
		return nil, fmt.Errorf("Zaptec: %w", err)
	}
	var out []Charger
	for _, ch := range list.Data {
		if !chargerID.MatchString(ch.ID) {
			continue
		}
		c := Charger{ID: "zaptec:" + ch.ID, Name: ch.Name, Provider: "Zaptec", Online: ch.IsOnline, State: "unknown"}
		var states []struct {
			StateID int    `json:"StateId"`
			Value   string `json:"ValueAsString"`
		}
		if s.jsonCall(ctx, http.MethodGet, ZaptecAPI+"/api/chargers/"+ch.ID+"/state", token, nil, &states) == nil {
			for _, st := range states {
				switch st.StateID {
				case 710:
					c.State = zaptecState(st.Value)
				case 513: // total charge power, W
					var w float64
					fmt.Sscan(st.Value, &w)
					c.PowerKW = w / 1000
				}
			}
		}
		out = append(out, c)
	}
	return out, nil
}

func (s *Service) zaptecCommand(ctx context.Context, id string, start bool) error {
	if !chargerID.MatchString(id) {
		return ErrBadArgs
	}
	token, err := s.zaptecToken(ctx)
	if err != nil {
		return err
	}
	cmd := "506" // StopChargingFinal: pauses until resumed
	if start {
		cmd = "507" // ResumeCharging
	}
	if err := s.jsonCall(ctx, http.MethodPost, ZaptecAPI+"/api/chargers/"+id+"/sendCommand/"+cmd, token, nil, nil); err != nil {
		return fmt.Errorf("Zaptec: %w", err)
	}
	return nil
}

// Forget disconnects one account: "easee", "zaptec" or "tibber".
func (s *Service) Forget(which string) error {
	_, err := s.store.Update(func(c *config.Config) error {
		switch which {
		case "easee":
			c.Energy.EaseeUser, c.Energy.EaseeRefresh = "", ""
		case "zaptec":
			c.Energy.ZaptecUser, c.Energy.ZaptecPassword = "", ""
		case "tibber":
			c.Energy.TibberToken = ""
		default:
			return ErrBadArgs
		}
		return nil
	})
	s.mu.Lock()
	switch which {
	case "easee":
		s.easee = tokenCache{}
	case "zaptec":
		s.zaptec = tokenCache{}
	}
	s.mu.Unlock()
	if which == "tibber" {
		s.resetTibber()
	}
	return err
}
