package network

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
	"sync"
	"time"
)

// DeviceKeys mints Tailscale auth keys for paired Aura devices, so their built-in Tailscale can join the tailnet
// without the user handling keys. It uses a Tailscale OAuth client (scope "auth_keys", owning the device tag):
// every key is single-use, pre-approved, tagged and short-lived.
type DeviceKeys struct {
	ClientID     string
	ClientSecret string
	Tag          string // e.g. "tag:aurabox"
	API          string // https://api.tailscale.com, replaceable in tests
	HTTP         *http.Client

	mu      sync.Mutex
	token   string
	expires time.Time
}

var (
	validTag   = regexp.MustCompile(`^tag:[a-z0-9][a-z0-9-]{0,62}$`)
	ErrNoOAuth = errors.New("tailscale oauth client is not configured")
)

func (k *DeviceKeys) api() string {
	if k.API != "" {
		return strings.TrimRight(k.API, "/")
	}
	return "https://api.tailscale.com"
}

func (k *DeviceKeys) client() *http.Client {
	if k.HTTP != nil {
		return k.HTTP
	}
	return &http.Client{Timeout: 20 * time.Second}
}

// accessToken fetches (and caches) an OAuth access token with the client-credentials grant.
func (k *DeviceKeys) accessToken(ctx context.Context) (string, error) {
	if k.ClientID == "" || k.ClientSecret == "" {
		return "", ErrNoOAuth
	}
	k.mu.Lock()
	defer k.mu.Unlock()
	if k.token != "" && time.Until(k.expires) > time.Minute {
		return k.token, nil
	}
	form := url.Values{"client_id": {k.ClientID}, "client_secret": {k.ClientSecret}, "grant_type": {"client_credentials"}}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, k.api()+"/api/v2/oauth/token", strings.NewReader(form.Encode()))
	if err != nil {
		return "", err
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	res, err := k.client().Do(req)
	if err != nil {
		return "", fmt.Errorf("tailscale oauth: %w", err)
	}
	defer res.Body.Close()
	var out struct {
		AccessToken string `json:"access_token"`
		ExpiresIn   int    `json:"expires_in"`
	}
	if res.StatusCode != http.StatusOK || json.NewDecoder(io.LimitReader(res.Body, 64<<10)).Decode(&out) != nil || out.AccessToken == "" {
		return "", fmt.Errorf("tailscale oauth: the client ID or secret was not accepted (HTTP %d)", res.StatusCode)
	}
	if out.ExpiresIn <= 0 {
		out.ExpiresIn = 3600
	}
	k.token, k.expires = out.AccessToken, time.Now().Add(time.Duration(out.ExpiresIn)*time.Second)
	return k.token, nil
}

// Check verifies the OAuth client without creating anything.
func (k *DeviceKeys) Check(ctx context.Context) error {
	if !validTag.MatchString(k.Tag) {
		return fmt.Errorf("the device tag must look like tag:aurabox")
	}
	_, err := k.accessToken(ctx)
	return err
}

// Mint creates one single-use, pre-approved auth key for a device, valid for ten minutes.
func (k *DeviceKeys) Mint(ctx context.Context, description string) (string, error) {
	if !validTag.MatchString(k.Tag) {
		return "", fmt.Errorf("the device tag must look like tag:aurabox")
	}
	token, err := k.accessToken(ctx)
	if err != nil {
		return "", err
	}
	body, _ := json.Marshal(map[string]any{
		"capabilities": map[string]any{"devices": map[string]any{"create": map[string]any{
			"reusable": false, "ephemeral": false, "preauthorized": true, "tags": []string{k.Tag},
		}}},
		"expirySeconds": 600,
		"description":   cleanDescription(description),
	})
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, k.api()+"/api/v2/tailnet/-/keys", bytes.NewReader(body))
	if err != nil {
		return "", err
	}
	req.Header.Set("Authorization", "Bearer "+token)
	req.Header.Set("Content-Type", "application/json")
	res, err := k.client().Do(req)
	if err != nil {
		return "", fmt.Errorf("tailscale keys: %w", err)
	}
	defer res.Body.Close()
	var out struct {
		Key     string `json:"key"`
		Message string `json:"message"`
	}
	_ = json.NewDecoder(io.LimitReader(res.Body, 64<<10)).Decode(&out)
	if res.StatusCode != http.StatusOK || !strings.HasPrefix(out.Key, "tskey-auth-") {
		if res.StatusCode == http.StatusUnauthorized || res.StatusCode == http.StatusForbidden {
			k.mu.Lock()
			k.token = ""
			k.mu.Unlock()
		}
		msg := out.Message
		if msg == "" {
			msg = fmt.Sprintf("HTTP %d", res.StatusCode)
		}
		return "", fmt.Errorf("tailscale could not create a device key: %s", msg)
	}
	return out.Key, nil
}

// Tailscale key descriptions allow letters, digits, spaces and hyphens, up to 50 characters.
func cleanDescription(s string) string {
	var b strings.Builder
	for _, r := range s {
		if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9') || r == ' ' || r == '-' {
			b.WriteRune(r)
		}
	}
	out := strings.TrimSpace(b.String())
	if out == "" {
		out = "AuraBox"
	}
	if len(out) > 50 {
		out = out[:50]
	}
	return out
}
