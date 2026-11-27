package debrid

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"time"
)

type Premiumize struct {
	BaseURL string
	HTTP    *http.Client
}

func (p *Premiumize) ID() string   { return "premiumize" }
func (p *Premiumize) Name() string { return "Premiumize" }

func (p *Premiumize) StartPin(ctx context.Context) (*Pin, error) {
	return nil, errors.New("Premiumize bruker API-nøkkel fra brukerinnstillingene")
}

func (p *Premiumize) PollPin(ctx context.Context, pin *Pin) (*Credentials, error) {
	return nil, errors.New("Premiumize bruker API-nøkkel")
}

func (p *Premiumize) Refresh(ctx context.Context, c *Credentials) (bool, error) {
	return false, nil
}

func (p *Premiumize) Account(ctx context.Context, c *Credentials) (*Account, error) {
	if c == nil || c.Token == "" {
		return nil, errors.New("Premiumize API-nøkkel mangler")
	}
	u := fmt.Sprintf("%s/v1/account/info?apikey=%s", p.BaseURL, c.Token)
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return nil, err
	}
	status, body, err := doJSON(p.HTTP, p.Name(), req)
	if err != nil {
		return nil, err
	}
	if status != http.StatusOK {
		return nil, fmt.Errorf("Premiumize: HTTP %d", status)
	}
	var r struct {
		Status        string  `json:"status"`
		CustomerID    string  `json:"customer_id"`
		PremiumUntil  float64 `json:"premium_until"`
	}
	if err := json.Unmarshal(body, &r); err != nil {
		return nil, err
	}
	if r.Status != "success" {
		return nil, errors.New("Premiumize API-nøkkel ugyldig")
	}
	return &Account{
		Name:         r.CustomerID,
		Premium:      r.PremiumUntil > float64(time.Now().Unix()),
		PremiumUntil: time.Unix(int64(r.PremiumUntil), 0),
	}, nil
}
