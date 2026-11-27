package debrid

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"time"
)

type AllDebrid struct {
	BaseURL string
	HTTP    *http.Client
}

func (a *AllDebrid) ID() string   { return "alldebrid" }
func (a *AllDebrid) Name() string { return "AllDebrid" }

func (a *AllDebrid) StartPin(ctx context.Context) (*Pin, error) {
	return nil, errors.New("AllDebrid bruker API-nøkkel fra brukerinnstillingene")
}

func (a *AllDebrid) PollPin(ctx context.Context, p *Pin) (*Credentials, error) {
	return nil, errors.New("AllDebrid bruker API-nøkkel")
}

func (a *AllDebrid) Refresh(ctx context.Context, c *Credentials) (bool, error) {
	return false, nil
}

func (a *AllDebrid) Account(ctx context.Context, c *Credentials) (*Account, error) {
	if c == nil || c.Token == "" {
		return nil, errors.New("AllDebrid API-nøkkel mangler")
	}
	u := fmt.Sprintf("%s/v4/user?agent=AuraCore&apikey=%s", a.BaseURL, c.Token)
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return nil, err
	}
	status, body, err := doJSON(a.HTTP, a.Name(), req)
	if err != nil {
		return nil, err
	}
	if status != http.StatusOK {
		return nil, fmt.Errorf("AllDebrid: HTTP %d", status)
	}
	var r struct {
		Status string `json:"status"`
		Data   struct {
			User struct {
				Username  string `json:"username"`
				IsPremium bool   `json:"isPremium"`
				PremiumUntil int64 `json:"premiumUntil"`
			} `json:"user"`
		} `json:"data"`
	}
	if err := json.Unmarshal(body, &r); err != nil {
		return nil, err
	}
	if r.Status != "success" {
		return nil, errors.New("AllDebrid API-nøkkel ugyldig")
	}
	return &Account{
		Name:         r.Data.User.Username,
		Premium:      r.Data.User.IsPremium,
		PremiumUntil: time.Unix(r.Data.User.PremiumUntil, 0),
	}, nil
}
