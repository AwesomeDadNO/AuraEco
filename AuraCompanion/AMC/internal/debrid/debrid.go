// Package debrid links AMC to debrid services with their device/PIN login:
// AMC shows a short code, the user enters it on the service's website, and
// AMC receives a token without ever seeing the user's password or API key.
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

var (
	// ErrPending means the user has not entered the code yet.
	ErrPending = errors.New("debrid: waiting for the user to enter the code")
	// ErrExpired means the code timed out or was rejected; start again.
	ErrExpired = errors.New("debrid: code expired")
)

// Pin is a login in progress.
type Pin struct {
	UserCode  string        // what the user types on the website
	VerifyURL string        // where they type it
	DirectURL string        // optional: opens the page with the code filled in
	ExpiresAt time.Time     //
	Interval  time.Duration // how often to poll
	state     map[string]string
}

// Credentials are what a finished login yields.
type Credentials struct {
	Token        string
	RefreshToken string
	ClientID     string
	ClientSecret string
	ExpiresAt    time.Time // zero = does not expire
}

// Account is what the GUI shows for a linked service.
type Account struct {
	Name         string // username or e-mail
	Premium      bool
	PremiumUntil time.Time
}

// Provider is one debrid service.
type Provider interface {
	ID() string   // stable key used in config and URLs
	Name() string // shown to the user
	StartPin(ctx context.Context) (*Pin, error)
	// PollPin returns ErrPending until the user has entered the code.
	PollPin(ctx context.Context, p *Pin) (*Credentials, error)
	// Refresh renews c in place if it is about to expire. It reports whether c changed.
	Refresh(ctx context.Context, c *Credentials) (bool, error)
	Account(ctx context.Context, c *Credentials) (*Account, error)
}

// All returns the supported providers in display order.
func All(httpClient *http.Client) []Provider {
	if httpClient == nil {
		httpClient = &http.Client{Timeout: 20 * time.Second}
	}
	return []Provider{
		&Torbox{BaseURL: "https://api.torbox.app", HTTP: httpClient},
		&RealDebrid{BaseURL: "https://api.real-debrid.com", HTTP: httpClient},
		&AllDebrid{BaseURL: "https://api.alldebrid.com", HTTP: httpClient},
	}
}

// Error is a failure reported by a service.
type Error struct {
	Service string
	Status  int
	Code    string
	Message string
}

func (e *Error) Error() string {
	msg := e.Message
	if msg == "" {
		msg = http.StatusText(e.Status)
	}
	if e.Code != "" {
		return fmt.Sprintf("%s: %s (%s)", e.Service, msg, e.Code)
	}
	return fmt.Sprintf("%s: %s", e.Service, msg)
}

// doJSON sends req and returns status and body. Network errors are wrapped
// with the service name.
func doJSON(c *http.Client, service string, req *http.Request) (int, []byte, error) {
	req.Header.Set("Accept", "application/json")
	req.Header.Set("User-Agent", "AuraMusicCompanion/0.1")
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

func decode(service string, body []byte, out any) error {
	if err := json.Unmarshal(body, out); err != nil {
		s := string(body)
		if len(s) > 200 {
			s = s[:200]
		}
		return fmt.Errorf("%s: unexpected response: %s", service, s)
	}
	return nil
}

func seconds(n int) time.Duration { return time.Duration(n) * time.Second }
