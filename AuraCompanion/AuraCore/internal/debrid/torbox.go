package debrid

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
)

type Torbox struct {
	BaseURL string
	HTTP    *http.Client
}

func (t *Torbox) ID() string   { return "torbox" }
func (t *Torbox) Name() string { return "Torbox" }

func (t *Torbox) StartPin(ctx context.Context) (*Pin, error) {
	return nil, errors.New("Torbox bruker API-nøkkel direkte fra brukerinnstillingene")
}

func (t *Torbox) PollPin(ctx context.Context, p *Pin) (*Credentials, error) {
	return nil, errors.New("Torbox bruker API-nøkkel")
}

func (t *Torbox) Refresh(ctx context.Context, c *Credentials) (bool, error) {
	return false, nil
}

func (t *Torbox) Account(ctx context.Context, c *Credentials) (*Account, error) {
	if c == nil || c.Token == "" {
		return nil, errors.New("Torbox API-nøkkel mangler")
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, t.BaseURL+"/v2/api/user/me", nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Authorization", "Bearer "+c.Token)
	status, body, err := doJSON(t.HTTP, t.Name(), req)
	if err != nil {
		return nil, err
	}
	if status != http.StatusOK {
		return nil, fmt.Errorf("Torbox: HTTP %d", status)
	}
	var r struct {
		Data struct {
			Email     string `json:"email"`
			Plan      int    `json:"plan"`
			IsPremium bool   `json:"is_premium"`
		} `json:"data"`
	}
	if err := json.Unmarshal(body, &r); err != nil {
		return nil, err
	}
	return &Account{
		Name:    r.Data.Email,
		Premium: r.Data.IsPremium || r.Data.Plan > 0,
	}, nil
}
