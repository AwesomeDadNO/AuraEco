package debrid

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"time"
)

type RealDebrid struct {
	BaseURL string
	HTTP    *http.Client
}

func (r *RealDebrid) ID() string   { return "realdebrid" }
func (r *RealDebrid) Name() string { return "Real-Debrid" }

func (r *RealDebrid) StartPin(ctx context.Context) (*Pin, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, r.BaseURL+"/oauth/v2/device/code?client_id=X245A4XAIBGVM&new_credentials=yes", nil)
	if err != nil {
		return nil, err
	}
	status, body, err := doJSON(r.HTTP, r.Name(), req)
	if err != nil {
		return nil, err
	}
	if status != http.StatusOK {
		return nil, fmt.Errorf("Real-Debrid: HTTP %d", status)
	}
	var res struct {
		DeviceCode string `json:"device_code"`
		UserCode   string `json:"user_code"`
		Interval   int    `json:"interval"`
		ExpiresIn  int    `json:"expires_in"`
		VerifyURL  string `json:"verification_url"`
		DirectURL  string `json:"direct_verification_url"`
	}
	if err := json.Unmarshal(body, &res); err != nil {
		return nil, err
	}
	if res.UserCode == "" || res.DeviceCode == "" {
		return nil, errors.New("Real-Debrid: uventet svar")
	}
	return &Pin{
		UserCode:  res.UserCode,
		VerifyURL: res.VerifyURL,
		DirectURL: res.DirectURL,
		ExpiresAt: time.Now().Add(time.Duration(res.ExpiresIn) * time.Second),
		Interval:  time.Duration(res.Interval) * time.Second,
		State:     map[string]string{"device_code": res.DeviceCode},
	}, nil
}

func (r *RealDebrid) PollPin(ctx context.Context, p *Pin) (*Credentials, error) {
	devCode := p.State["device_code"]
	if devCode == "" {
		return nil, ErrExpired
	}
	u := fmt.Sprintf("%s/oauth/v2/device/credentials?client_id=X245A4XAIBGVM&code=%s", r.BaseURL, devCode)
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return nil, err
	}
	status, body, err := doJSON(r.HTTP, r.Name(), req)
	if err != nil {
		return nil, err
	}
	if status == http.StatusForbidden {
		return nil, ErrPending
	}
	if status != http.StatusOK {
		return nil, ErrExpired
	}
	var res struct {
		ClientID     string `json:"client_id"`
		ClientSecret string `json:"client_secret"`
	}
	if err := json.Unmarshal(body, &res); err != nil {
		return nil, err
	}

	tokenURL := fmt.Sprintf("%s/oauth/v2/token", r.BaseURL)
	form := fmt.Sprintf("client_id=%s&client_secret=%s&code=%s&grant_type=http://oauth.net/grant_type/device/1.0", res.ClientID, res.ClientSecret, devCode)
	tReq, err := http.NewRequestWithContext(ctx, http.MethodPost, tokenURL, nil)
	if err != nil {
		return nil, err
	}
	tReq.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	tReq.Body = ioNopCloser(form)

	tStatus, tBody, err := doJSON(r.HTTP, r.Name(), tReq)
	if err != nil || tStatus != http.StatusOK {
		return nil, ErrExpired
	}
	var tRes struct {
		AccessToken  string `json:"access_token"`
		RefreshToken string `json:"refresh_token"`
		ExpiresIn    int    `json:"expires_in"`
	}
	if err := json.Unmarshal(tBody, &tRes); err != nil {
		return nil, err
	}
	return &Credentials{
		Token:        tRes.AccessToken,
		RefreshToken: tRes.RefreshToken,
		ClientID:     res.ClientID,
		ClientSecret: res.ClientSecret,
		ExpiresAt:    time.Now().Add(time.Duration(tRes.ExpiresIn) * time.Second),
	}, nil
}

func (r *RealDebrid) Refresh(ctx context.Context, c *Credentials) (bool, error) {
	if c.ExpiresAt.IsZero() || time.Until(c.ExpiresAt) > 5*time.Minute {
		return false, nil
	}
	tokenURL := fmt.Sprintf("%s/oauth/v2/token", r.BaseURL)
	form := fmt.Sprintf("client_id=%s&client_secret=%s&code=%s&grant_type=refresh_token", c.ClientID, c.ClientSecret, c.RefreshToken)
	tReq, err := http.NewRequestWithContext(ctx, http.MethodPost, tokenURL, nil)
	if err != nil {
		return false, err
	}
	tReq.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	tReq.Body = ioNopCloser(form)

	tStatus, tBody, err := doJSON(r.HTTP, r.Name(), tReq)
	if err != nil || tStatus != http.StatusOK {
		return false, err
	}
	var tRes struct {
		AccessToken string `json:"access_token"`
		ExpiresIn   int    `json:"expires_in"`
	}
	if err := json.Unmarshal(tBody, &tRes); err != nil {
		return false, err
	}
	c.Token = tRes.AccessToken
	c.ExpiresAt = time.Now().Add(time.Duration(tRes.ExpiresIn) * time.Second)
	return true, nil
}

func (r *RealDebrid) Account(ctx context.Context, c *Credentials) (*Account, error) {
	if c == nil || c.Token == "" {
		return nil, errors.New("Real-Debrid token mangler")
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, r.BaseURL+"/rest/1.0/user", nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Authorization", "Bearer "+c.Token)
	status, body, err := doJSON(r.HTTP, r.Name(), req)
	if err != nil {
		return nil, err
	}
	if status != http.StatusOK {
		return nil, fmt.Errorf("Real-Debrid: HTTP %d", status)
	}
	var u struct {
		Username string    `json:"username"`
		Type     string    `json:"type"`
		Expiration time.Time `json:"expiration"`
	}
	if err := json.Unmarshal(body, &u); err != nil {
		return nil, err
	}
	return &Account{
		Name:         u.Username,
		Premium:      u.Type == "premium",
		PremiumUntil: u.Expiration,
	}, nil
}

func ioNopCloser(s string) interface{ io.ReadCloser } {
	return struct {
		io.Reader
		io.Closer
	}{
		Reader: fmtReader(s),
		Closer: nopCloser{},
	}
}

type nopCloser struct{}

func (nopCloser) Close() error { return nil }

type fmtReader string

func (f fmtReader) Read(p []byte) (n int, err error) {
	return copy(p, []byte(f)), io.EOF
}
