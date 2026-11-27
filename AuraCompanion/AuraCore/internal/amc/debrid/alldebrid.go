package debrid

import (
	"context"
	"encoding/json"
	"net/http"
	"net/url"
	"strings"
	"time"
)

// AllDebrid uses AllDebrid's PIN flow (/v4.1/pin/get + /v4/pin/check).
type AllDebrid struct {
	BaseURL string
	HTTP    *http.Client
}

func (*AllDebrid) ID() string   { return "alldebrid" }
func (*AllDebrid) Name() string { return "AllDebrid" }

type adEnvelope struct {
	Status string          `json:"status"`
	Data   json.RawMessage `json:"data"`
	Error  *struct {
		Code    string `json:"code"`
		Message string `json:"message"`
	} `json:"error"`
}

// AllDebrid reports errors with HTTP 200 and status "error".
func (a *AllDebrid) call(req *http.Request, out any) error {
	status, body, err := doJSON(a.HTTP, "AllDebrid", req)
	if err != nil {
		return err
	}
	var env adEnvelope
	if err := decode("AllDebrid", body, &env); err != nil {
		return err
	}
	if env.Status != "success" || status >= 300 {
		e := &Error{Service: "AllDebrid", Status: status}
		if env.Error != nil {
			e.Code, e.Message = env.Error.Code, env.Error.Message
		}
		return e
	}
	if out != nil {
		return decode("AllDebrid", env.Data, out)
	}
	return nil
}

func (a *AllDebrid) StartPin(ctx context.Context) (*Pin, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, a.BaseURL+"/v4.1/pin/get", nil)
	if err != nil {
		return nil, err
	}
	var d struct {
		Pin       string `json:"pin"`
		Check     string `json:"check"`
		ExpiresIn int    `json:"expires_in"`
		UserURL   string `json:"user_url"`
		BaseURL   string `json:"base_url"`
	}
	if err := a.call(req, &d); err != nil {
		return nil, err
	}
	return &Pin{
		UserCode:  d.Pin,
		VerifyURL: d.BaseURL,
		DirectURL: d.UserURL,
		ExpiresAt: time.Now().Add(seconds(d.ExpiresIn)),
		Interval:  5 * time.Second,
		state:     map[string]string{"pin": d.Pin, "check": d.Check},
	}, nil
}

func (a *AllDebrid) PollPin(ctx context.Context, p *Pin) (*Credentials, error) {
	form := url.Values{"pin": {p.state["pin"]}, "check": {p.state["check"]}}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, a.BaseURL+"/v4/pin/check", strings.NewReader(form.Encode()))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	var d struct {
		Activated bool   `json:"activated"`
		APIKey    string `json:"apikey"`
	}
	if err := a.call(req, &d); err != nil {
		if e, ok := err.(*Error); ok && (e.Code == "PIN_EXPIRED" || e.Code == "PIN_INVALID") {
			return nil, ErrExpired
		}
		return nil, err
	}
	if !d.Activated || d.APIKey == "" {
		return nil, ErrPending
	}
	return &Credentials{Token: d.APIKey}, nil
}

func (*AllDebrid) Refresh(context.Context, *Credentials) (bool, error) { return false, nil }

func (a *AllDebrid) Account(ctx context.Context, c *Credentials) (*Account, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, a.BaseURL+"/v4/user", nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Authorization", "Bearer "+c.Token)
	var d struct {
		User struct {
			Username     string `json:"username"`
			IsPremium    bool   `json:"isPremium"`
			PremiumUntil int64  `json:"premiumUntil"`
		} `json:"user"`
	}
	if err := a.call(req, &d); err != nil {
		return nil, err
	}
	acc := &Account{Name: d.User.Username, Premium: d.User.IsPremium}
	if d.User.PremiumUntil > 0 {
		acc.PremiumUntil = time.Unix(d.User.PremiumUntil, 0)
	}
	return acc, nil
}
