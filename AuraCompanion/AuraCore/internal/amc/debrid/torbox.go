package debrid

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/url"
	"time"
)

// Torbox uses TorBox's device-code login (/v1/api/user/auth/device/*).
type Torbox struct {
	BaseURL string
	HTTP    *http.Client
}

func (*Torbox) ID() string   { return "torbox" }
func (*Torbox) Name() string { return "Torbox" }

type torboxEnvelope struct {
	Success bool            `json:"success"`
	Error   string          `json:"error"`
	Detail  string          `json:"detail"`
	Data    json.RawMessage `json:"data"`
}

func (t *Torbox) call(req *http.Request, out any) error {
	status, body, err := doJSON(t.HTTP, "Torbox", req)
	if err != nil {
		return err
	}
	var env torboxEnvelope
	if err := decode("Torbox", body, &env); err != nil {
		return err
	}
	if !env.Success || status >= 300 {
		return &Error{Service: "Torbox", Status: status, Code: env.Error, Message: env.Detail}
	}
	if out != nil {
		return decode("Torbox", env.Data, out)
	}
	return nil
}

func (t *Torbox) StartPin(ctx context.Context) (*Pin, error) {
	u := t.BaseURL + "/v1/api/user/auth/device/start?" + url.Values{"app": {"AuraMusic Companion"}}.Encode()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return nil, err
	}
	var d struct {
		DeviceCode              string `json:"device_code"`
		Code                    string `json:"code"`
		Interval                int    `json:"interval"`
		ExpiresIn               int    `json:"expires_in"`
		VerificationURL         string `json:"verification_url"`
		VerificationURLComplete string `json:"verification_url_complete"`
	}
	if err := t.call(req, &d); err != nil {
		return nil, err
	}
	return &Pin{
		UserCode:  d.Code,
		VerifyURL: d.VerificationURL,
		DirectURL: d.VerificationURLComplete,
		ExpiresAt: time.Now().Add(seconds(d.ExpiresIn)),
		Interval:  seconds(max(d.Interval, 5)),
		state:     map[string]string{"device_code": d.DeviceCode},
	}, nil
}

func (t *Torbox) PollPin(ctx context.Context, p *Pin) (*Credentials, error) {
	body, _ := json.Marshal(map[string]string{"device_code": p.state["device_code"]})
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, t.BaseURL+"/v1/api/user/auth/device/token", bytes.NewReader(body))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	var d map[string]any
	if err := t.call(req, &d); err != nil {
		if e, ok := err.(*Error); ok {
			switch e.Code {
			case "DEVICE_CODE_NOT_USED":
				return nil, ErrPending
			case "ITEM_NOT_FOUND":
				return nil, ErrExpired
			}
		}
		return nil, err
	}
	// The docs do not name the field; accept the common spellings.
	for _, k := range []string{"access_token", "api_key", "apikey", "token"} {
		if s, ok := d[k].(string); ok && s != "" {
			return &Credentials{Token: s}, nil
		}
	}
	return nil, &Error{Service: "Torbox", Message: "login succeeded but no token was returned"}
}

func (*Torbox) Refresh(context.Context, *Credentials) (bool, error) { return false, nil }

func (t *Torbox) Account(ctx context.Context, c *Credentials) (*Account, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, t.BaseURL+"/v1/api/user/me", nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Authorization", "Bearer "+c.Token)
	var u struct {
		Email        string `json:"email"`
		Plan         int    `json:"plan"`
		PremiumUntil string `json:"premium_expires_at"`
	}
	if err := t.call(req, &u); err != nil {
		return nil, err
	}
	a := &Account{Name: u.Email, Premium: u.Plan > 0}
	if ts, err := time.Parse(time.RFC3339, u.PremiumUntil); err == nil {
		a.PremiumUntil = ts
	}
	return a, nil
}
