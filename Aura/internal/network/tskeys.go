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
	ManagedTags  []string // device-type tags visible to administration; excludes Core itself
	ClientID     string
	ClientSecret string
	Tag          string // e.g. "tag:desktop"
	API          string // https://api.tailscale.com, replaceable in tests
	HTTP         *http.Client

	mu      sync.Mutex
	token   string
	expires time.Time
}

var (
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
	if k.Tag != "tag:desktop" && k.Tag != "tag:mobile" && k.Tag != "tag:tablet" {
		return fmt.Errorf("the device tag must be desktop, mobile or tablet")
	}
	_, err := k.accessToken(ctx)
	return err
}

// Mint creates one single-use, pre-approved auth key for a device, valid for ten minutes.
func (k *DeviceKeys) Mint(ctx context.Context, description string) (string, error) {
	if k.Tag != "tag:desktop" && k.Tag != "tag:mobile" && k.Tag != "tag:tablet" {
		return "", fmt.Errorf("the device tag must be desktop, mobile or tablet")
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
		return "", fmt.Errorf("tailscale could not create a device key (HTTP %d): %s", res.StatusCode, msg)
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

// TailnetDevice is one machine on the tailnet carrying the device tag (an Aura device's built-in Tailscale).
type TailnetDevice struct {
	ID        string   `json:"id"`
	Name      string   `json:"name"`
	Hostname  string   `json:"hostname"`
	OS        string   `json:"os"`
	Addresses []string `json:"addresses"`
	LastSeen  string   `json:"last_seen"`
	Online    bool     `json:"online"`
	Tags      []string `json:"-"`
}

func (k *DeviceKeys) call(ctx context.Context, method, path string) (*http.Response, error) {
	token, err := k.accessToken(ctx)
	if err != nil {
		return nil, err
	}
	req, err := http.NewRequestWithContext(ctx, method, k.api()+path, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Authorization", "Bearer "+token)
	res, err := k.client().Do(req)
	if err != nil {
		return nil, fmt.Errorf("tailscale: %w", err)
	}
	if res.StatusCode == http.StatusUnauthorized {
		k.mu.Lock()
		k.token = ""
		k.mu.Unlock()
	}
	return res, nil
}

// Devices lists the tailnet's machines that carry the device tag. Needs the OAuth scope devices:core (read).
func (k *DeviceKeys) Devices(ctx context.Context) ([]TailnetDevice, error) {
	res, err := k.call(ctx, http.MethodGet, "/api/v2/tailnet/-/devices?fields=all")
	if err != nil {
		return nil, err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("tailscale could not list devices (HTTP %d); the OAuth client needs the Devices Core scope", res.StatusCode)
	}
	var out struct {
		Devices []struct {
			ID                 string   `json:"id"`
			NodeID             string   `json:"nodeId"`
			Name               string   `json:"name"`
			Hostname           string   `json:"hostname"`
			OS                 string   `json:"os"`
			Addresses          []string `json:"addresses"`
			LastSeen           string   `json:"lastSeen"`
			Tags               []string `json:"tags"`
			ConnectedToControl bool     `json:"connectedToControl"`
		} `json:"devices"`
	}
	if err := json.NewDecoder(io.LimitReader(res.Body, 8<<20)).Decode(&out); err != nil {
		return nil, fmt.Errorf("tailscale: unreadable device list")
	}
	list := []TailnetDevice{}
	for _, d := range out.Devices {
		tagged := false
		managedTags := k.ManagedTags
		if len(managedTags) == 0 {
			managedTags = []string{k.Tag}
		}
		for _, t := range d.Tags {
			for _, managed := range managedTags {
				tagged = tagged || t == managed
			}
		}
		if !tagged {
			continue
		}
		id := d.NodeID
		if id == "" {
			id = d.ID
		}
		list = append(list, TailnetDevice{ID: id, Name: strings.TrimSuffix(d.Name, "."), Hostname: d.Hostname, OS: d.OS,
			Addresses: d.Addresses, LastSeen: d.LastSeen, Online: d.ConnectedToControl, Tags: d.Tags})
	}
	return list, nil
}

var deviceIDPattern = regexp.MustCompile(`^[A-Za-z0-9]{1,64}$`)

// Delete removes a machine from the tailnet; it loses access at once. Needs devices:core (write).
// Only machines carrying the device tag can be removed this way.
func (k *DeviceKeys) Delete(ctx context.Context, id string) error {
	if !deviceIDPattern.MatchString(id) {
		return fmt.Errorf("invalid device id")
	}
	devices, err := k.Devices(ctx)
	if err != nil {
		return err
	}
	found := false
	for _, d := range devices {
		found = found || d.ID == id
	}
	if !found {
		return fmt.Errorf("not an Aura device on the tailnet")
	}
	res, err := k.call(ctx, http.MethodDelete, "/api/v2/device/"+url.PathEscape(id))
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK && res.StatusCode != http.StatusNoContent {
		return fmt.Errorf("tailscale could not remove the device (HTTP %d)", res.StatusCode)
	}
	return nil
}
