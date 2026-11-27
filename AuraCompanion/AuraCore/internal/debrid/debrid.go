// Package debrid manages Debrid service integrations (Torbox, Real-Debrid, AllDebrid) for AuraCore.
package debrid

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"time"
)

var (
	ErrPending = errors.New("debrid: waiting for pin code entry")
	ErrExpired = errors.New("debrid: pin code expired")
)

type Pin struct {
	UserCode  string            `json:"user_code"`
	VerifyURL string            `json:"verify_url"`
	DirectURL string            `json:"direct_url,omitempty"`
	ExpiresAt time.Time         `json:"expires_at"`
	Interval  time.Duration     `json:"interval"`
	State     map[string]string `json:"-"`
}

type Credentials struct {
	Token        string    `json:"token"`
	RefreshToken string    `json:"refresh_token,omitempty"`
	ClientID     string    `json:"client_id,omitempty"`
	ClientSecret string    `json:"client_secret,omitempty"`
	ExpiresAt    time.Time `json:"expires_at,omitzero"`
}

type Account struct {
	Name         string    `json:"name"`
	Premium      bool      `json:"premium"`
	PremiumUntil time.Time `json:"premium_until,omitzero"`
}

type Provider interface {
	ID() string
	Name() string
	StartPin(ctx context.Context) (*Pin, error)
	PollPin(ctx context.Context, p *Pin) (*Credentials, error)
	Refresh(ctx context.Context, c *Credentials) (bool, error)
	Account(ctx context.Context, c *Credentials) (*Account, error)
}

func All(httpClient *http.Client) []Provider {
	if httpClient == nil {
		httpClient = &http.Client{Timeout: 20 * time.Second}
	}
	return []Provider{
		&Torbox{BaseURL: "https://api.torbox.app", HTTP: httpClient},
		&RealDebrid{BaseURL: "https://api.real-debrid.com", HTTP: httpClient},
		&AllDebrid{BaseURL: "https://api.alldebrid.com", HTTP: httpClient},
		&Premiumize{BaseURL: "https://www.premiumize.me/api", HTTP: httpClient},
	}
}

func doJSON(c *http.Client, service string, req *http.Request) (int, []byte, error) {
	req.Header.Set("Accept", "application/json")
	req.Header.Set("User-Agent", "AuraCore/1.0")
	resp, err := c.Do(req)
	if err != nil {
		return 0, nil, fmt.Errorf("%s: %w", service, err)
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		return 0, nil, fmt.Errorf("%s: reading response: %w", service, err)
	}
	return resp.StatusCode, body, nil
}
