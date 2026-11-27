package debrid

import (
	"context"
	"net/http"
	"net/url"
	"strings"
	"time"
)

// RealDebridOpenSourceClientID is the client id Real-Debrid publishes for
// open-source apps (scopes: unrestrict, torrents, downloads, user).
const RealDebridOpenSourceClientID = "X245A4XAIBGVM"

const rdDeviceGrant = "http://oauth.net/grant_type/device/1.0"

// RealDebrid uses Real-Debrid's OAuth2 device flow for open-source apps.
type RealDebrid struct {
	BaseURL string
	HTTP    *http.Client
}

func (*RealDebrid) ID() string   { return "realdebrid" }
func (*RealDebrid) Name() string { return "Real-Debrid" }

type rdError struct {
	Error     string `json:"error"`
	ErrorCode int    `json:"error_code"`
}

func (r *RealDebrid) call(req *http.Request, out any) (int, error) {
	status, body, err := doJSON(r.HTTP, "Real-Debrid", req)
	if err != nil {
		return 0, err
	}
	if status >= 300 {
		var e rdError
		_ = decode("Real-Debrid", body, &e)
		return status, &Error{Service: "Real-Debrid", Status: status, Message: e.Error}
	}
	if out != nil {
		return status, decode("Real-Debrid", body, out)
	}
	return status, nil
}

func (r *RealDebrid) StartPin(ctx context.Context) (*Pin, error) {
	q := url.Values{"client_id": {RealDebridOpenSourceClientID}, "new_credentials": {"yes"}}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, r.BaseURL+"/oauth/v2/device/code?"+q.Encode(), nil)
	if err != nil {
		return nil, err
	}
	var d struct {
		DeviceCode      string `json:"device_code"`
		UserCode        string `json:"user_code"`
		Interval        int    `json:"interval"`
		ExpiresIn       int    `json:"expires_in"`
		VerificationURL string `json:"verification_url"`
		DirectURL       string `json:"direct_verification_url"`
	}
	if _, err := r.call(req, &d); err != nil {
		return nil, err
	}
	return &Pin{
		UserCode:  d.UserCode,
		VerifyURL: d.VerificationURL,
		DirectURL: d.DirectURL,
		ExpiresAt: time.Now().Add(seconds(d.ExpiresIn)),
		Interval:  seconds(max(d.Interval, 5)),
		state:     map[string]string{"device_code": d.DeviceCode},
	}, nil
}

// PollPin first waits for per-user client credentials, then trades them and
// the device code for tokens.
func (r *RealDebrid) PollPin(ctx context.Context, p *Pin) (*Credentials, error) {
	if time.Now().After(p.ExpiresAt) {
		return nil, ErrExpired
	}
	if p.state["client_secret"] == "" {
		q := url.Values{"client_id": {RealDebridOpenSourceClientID}, "code": {p.state["device_code"]}}
		req, err := http.NewRequestWithContext(ctx, http.MethodGet, r.BaseURL+"/oauth/v2/device/credentials?"+q.Encode(), nil)
		if err != nil {
			return nil, err
		}
		var c struct {
			ClientID     string `json:"client_id"`
			ClientSecret string `json:"client_secret"`
		}
		status, err := r.call(req, &c)
		if status == http.StatusForbidden { // not approved yet
			return nil, ErrPending
		}
		if err != nil {
			return nil, err
		}
		if c.ClientSecret == "" {
			return nil, ErrPending
		}
		p.state["client_id"], p.state["client_secret"] = c.ClientID, c.ClientSecret
	}
	creds := &Credentials{ClientID: p.state["client_id"], ClientSecret: p.state["client_secret"]}
	if err := r.token(ctx, creds, p.state["device_code"]); err != nil {
		return nil, err
	}
	return creds, nil
}

// token exchanges code (a device code or a refresh token) for a new access token.
func (r *RealDebrid) token(ctx context.Context, c *Credentials, code string) error {
	form := url.Values{
		"client_id":     {c.ClientID},
		"client_secret": {c.ClientSecret},
		"code":          {code},
		"grant_type":    {rdDeviceGrant},
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, r.BaseURL+"/oauth/v2/token", strings.NewReader(form.Encode()))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	var t struct {
		AccessToken  string `json:"access_token"`
		ExpiresIn    int    `json:"expires_in"`
		RefreshToken string `json:"refresh_token"`
	}
	if _, err := r.call(req, &t); err != nil {
		return err
	}
	if t.AccessToken == "" {
		return &Error{Service: "Real-Debrid", Message: "no access token returned"}
	}
	c.Token, c.RefreshToken = t.AccessToken, t.RefreshToken
	c.ExpiresAt = time.Now().Add(seconds(t.ExpiresIn))
	return nil
}

func (r *RealDebrid) Refresh(ctx context.Context, c *Credentials) (bool, error) {
	if c.ExpiresAt.IsZero() || time.Until(c.ExpiresAt) > 10*time.Minute {
		return false, nil
	}
	if c.RefreshToken == "" || c.ClientSecret == "" {
		return false, &Error{Service: "Real-Debrid", Message: "token expired; connect again"}
	}
	if err := r.token(ctx, c, c.RefreshToken); err != nil {
		return false, err
	}
	return true, nil
}

func (r *RealDebrid) Account(ctx context.Context, c *Credentials) (*Account, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, r.BaseURL+"/rest/1.0/user", nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Authorization", "Bearer "+c.Token)
	var u struct {
		Username   string `json:"username"`
		Type       string `json:"type"`
		Expiration string `json:"expiration"`
	}
	if _, err := r.call(req, &u); err != nil {
		return nil, err
	}
	a := &Account{Name: u.Username, Premium: u.Type == "premium"}
	if ts, err := time.Parse(time.RFC3339, u.Expiration); err == nil {
		a.PremiumUntil = ts
	}
	return a, nil
}
