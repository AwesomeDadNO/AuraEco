// Package link pairs Aura apps (AuraAmp on the phone, AuraOS on the TV, ...)
// with AMC, in the same spirit as AuraConnect: the app finds AMC on the home
// network, the person types a six-digit code once, and from then on the app
// reconnects by itself with its own device token.
//
// Codes come from the admin page, or from an already paired app that is
// allowed to invite (so the phone can let the TV in).
package link

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"math/big"
	"os"
	"regexp"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/config"
)

const (
	// CodeLifetime matches AuraConnect's pairing code lifetime.
	CodeLifetime = 5 * time.Minute
	// AdminCreator marks codes made on the admin page.
	AdminCreator = "admin"

	failureWindow = 5 * time.Minute
	maxFailures   = 20 // wrong codes from anyone within failureWindow before all codes are cancelled
)

var (
	ErrBadCode     = errors.New("link: wrong or expired code")
	ErrTooMany     = errors.New("link: too many wrong codes; all codes were cancelled")
	ErrBadDevice   = errors.New("link: invalid device id, name or type")
	ErrNotAllowed  = errors.New("link: this device may not invite others")
	ErrUnknownCode = errors.New("link: no such device")
)

// Same rule as AuraCortex's SAFE_ID, so ids round-trip through AuraConnect.
var safeID = regexp.MustCompile(`^[A-Za-z0-9._:\-]{1,128}$`)

// DeviceTypes are the AuraConnect device types AMC accepts.
var DeviceTypes = map[string]bool{"PHONE": true, "TABLET": true, "TV": true, "DESKTOP": true, "AMP": true}

// canInviteByDefault: handheld/desktop apps can let other devices in; a TV
// or a speaker cannot unless the admin allows it.
func canInviteByDefault(deviceType string) bool {
	return deviceType == "PHONE" || deviceType == "TABLET" || deviceType == "DESKTOP"
}

// Code is a pending pairing code.
type Code struct {
	Code      string    `json:"code"`
	ExpiresAt time.Time `json:"expires_at"`
	CreatedBy string    `json:"created_by"`           // AdminCreator or a device id
	ClaimedBy string    `json:"claimed_by,omitempty"` // device id once used
}

// Seen is the last contact from a device (kept in memory only).
type Seen struct {
	At time.Time `json:"at"`
	IP string    `json:"ip"`
}

// Manager owns pairing codes and device tokens.
type Manager struct {
	store *config.Store
	now   func() time.Time

	mu       sync.Mutex
	codes    map[string]*Code // code -> pending code
	failures []time.Time
	seen     map[string]Seen
}

func NewManager(store *config.Store) *Manager {
	return &Manager{store: store, now: time.Now, codes: map[string]*Code{}, seen: map[string]Seen{}}
}

// EnsureIdentity gives the server a stable id and a default name.
func (m *Manager) EnsureIdentity() (config.Config, error) {
	cfg := m.store.Get()
	if cfg.ServerID != "" && cfg.ServerName != "" && cfg.URLSecret != "" {
		return cfg, nil
	}
	return m.store.Update(func(c *config.Config) error {
		if c.URLSecret == "" {
			b := make([]byte, 32)
			if _, err := rand.Read(b); err != nil {
				return err
			}
			c.URLSecret = base64.RawURLEncoding.EncodeToString(b)
		}
		if c.ServerID == "" {
			b := make([]byte, 8)
			if _, err := rand.Read(b); err != nil {
				return err
			}
			c.ServerID = "amc-" + hex.EncodeToString(b)
		}
		if c.ServerName == "" {
			c.ServerName = DefaultServerName()
		}
		return nil
	})
}

// DefaultServerName is "AuraMusic Companion (<host>)".
func DefaultServerName() string {
	host, _ := os.Hostname()
	host, _, _ = strings.Cut(host, ".") // "Mac.home" -> "Mac"
	if host == "" {
		return "AuraMusic Companion"
	}
	return CleanName("AuraMusic Companion (" + host + ")")
}

// CleanName strips control characters and limits the length to what
// AuraConnect shows (48 characters).
func CleanName(s string) string {
	s = strings.Map(func(r rune) rune {
		if r < 0x20 || r == 0x7f {
			return -1
		}
		return r
	}, strings.TrimSpace(s))
	if r := []rune(s); len(r) > 48 {
		s = string(r[:48])
	}
	return s
}

// NewCode creates a six-digit code for creator, replacing any earlier code
// from the same creator.
func (m *Manager) NewCode(creator string) (Code, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.expireLocked()
	if creator != AdminCreator {
		d, ok := m.store.Get().Devices[creator]
		if !ok {
			return Code{}, ErrUnknownCode
		}
		if !d.CanInvite {
			return Code{}, ErrNotAllowed
		}
	}
	for k, c := range m.codes {
		if c.CreatedBy == creator {
			delete(m.codes, k)
		}
	}
	for {
		n, err := rand.Int(rand.Reader, big.NewInt(1_000_000))
		if err != nil {
			return Code{}, err
		}
		s := fmt.Sprintf("%06d", n.Int64())
		if _, taken := m.codes[s]; taken {
			continue
		}
		c := &Code{Code: s, ExpiresAt: m.now().Add(CodeLifetime), CreatedBy: creator}
		m.codes[s] = c
		return *c, nil
	}
}

// CurrentCode returns creator's code, including one that was just claimed,
// so the admin page can show "paired with X".
func (m *Manager) CurrentCode(creator string) *Code {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.expireLocked()
	for _, c := range m.codes {
		if c.CreatedBy == creator {
			cp := *c
			return &cp
		}
	}
	return nil
}

// CancelCode removes creator's code.
func (m *Manager) CancelCode(creator string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	for k, c := range m.codes {
		if c.CreatedBy == creator {
			delete(m.codes, k)
		}
	}
}

// expireLocked drops expired codes.
func (m *Manager) expireLocked() {
	now := m.now()
	for k, c := range m.codes {
		if now.After(c.ExpiresAt) {
			delete(m.codes, k)
		}
	}
}

// ClaimRequest is what an app sends to pair.
type ClaimRequest struct {
	Code     string `json:"code"`
	DeviceID string `json:"device_id"`
	Name     string `json:"name"`
	Type     string `json:"type"`
}

// Claim pairs a device with a code and returns its new token. Pairing the
// same device id again replaces its old token.
func (m *Manager) Claim(req ClaimRequest, ip string) (string, config.Device, error) {
	req.Name = CleanName(req.Name)
	req.Type = strings.ToUpper(strings.TrimSpace(req.Type))
	if !safeID.MatchString(req.DeviceID) || req.Name == "" || !DeviceTypes[req.Type] {
		return "", config.Device{}, ErrBadDevice
	}
	code := strings.Map(func(r rune) rune {
		if r >= '0' && r <= '9' {
			return r
		}
		return -1
	}, req.Code)

	m.mu.Lock()
	m.expireLocked()
	c, ok := m.codes[code]
	if !ok || c.ClaimedBy != "" {
		err := m.failLocked()
		m.mu.Unlock()
		return "", config.Device{}, err
	}
	c.ClaimedBy = req.DeviceID // single use, even if saving fails below
	// Keep the used code for one more minute so the admin page can show
	// "paired with X"; it can never be claimed again.
	if until := m.now().Add(time.Minute); until.Before(c.ExpiresAt) {
		c.ExpiresAt = until
	}
	creator := c.CreatedBy
	m.mu.Unlock()

	token, hash, err := newToken()
	if err != nil {
		return "", config.Device{}, err
	}
	dev := config.Device{
		ID: req.DeviceID, Name: req.Name, Type: req.Type, TokenHash: hash,
		CanInvite: canInviteByDefault(req.Type), PairedAt: m.now().UTC(), PairedVia: creator,
	}
	if _, err := m.store.Update(func(cfg *config.Config) error {
		if cfg.Devices == nil {
			cfg.Devices = map[string]config.Device{}
		}
		cfg.Devices[dev.ID] = dev
		return nil
	}); err != nil {
		return "", config.Device{}, err
	}
	m.touch(dev.ID, ip)
	return token, dev, nil
}

// failLocked records a wrong code. Too many from anyone cancels every code,
// so guessing a six-digit code is hopeless.
func (m *Manager) failLocked() error {
	now := m.now()
	keep := m.failures[:0]
	for _, t := range m.failures {
		if now.Sub(t) < failureWindow {
			keep = append(keep, t)
		}
	}
	m.failures = append(keep, now)
	if len(m.failures) >= maxFailures {
		m.codes = map[string]*Code{}
		m.failures = nil
		return ErrTooMany
	}
	return ErrBadCode
}

// Authenticate returns the device a token belongs to.
func (m *Manager) Authenticate(token, ip string) (config.Device, bool) {
	if !strings.HasPrefix(token, tokenPrefix) {
		return config.Device{}, false
	}
	h := hashToken(token)
	for _, d := range m.store.Get().Devices {
		if d.TokenHash == h {
			m.touch(d.ID, ip)
			return d, true
		}
	}
	return config.Device{}, false
}

func (m *Manager) touch(id, ip string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.seen[id] = Seen{At: m.now().UTC(), IP: ip}
}

// LastSeen reports when each device last talked to AMC since start.
func (m *Manager) LastSeen() map[string]Seen {
	m.mu.Lock()
	defer m.mu.Unlock()
	out := make(map[string]Seen, len(m.seen))
	for k, v := range m.seen {
		out[k] = v
	}
	return out
}

// Remove unpairs a device; its token stops working at once.
func (m *Manager) Remove(id string) error {
	_, err := m.store.Update(func(c *config.Config) error {
		if _, ok := c.Devices[id]; !ok {
			return ErrUnknownCode
		}
		delete(c.Devices, id)
		return nil
	})
	if err == nil {
		m.CancelCode(id)
		m.mu.Lock()
		delete(m.seen, id)
		m.mu.Unlock()
	}
	return err
}

// SetCanInvite changes whether a device may create codes for others.
func (m *Manager) SetCanInvite(id string, allow bool) error {
	_, err := m.store.Update(func(c *config.Config) error {
		d, ok := c.Devices[id]
		if !ok {
			return ErrUnknownCode
		}
		d.CanInvite = allow
		c.Devices[id] = d
		return nil
	})
	if err == nil && !allow {
		m.CancelCode(id)
	}
	return err
}

const tokenPrefix = "amc_"

func newToken() (token, hash string, err error) {
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		return "", "", err
	}
	token = tokenPrefix + base64.RawURLEncoding.EncodeToString(b)
	return token, hashToken(token), nil
}

func hashToken(t string) string {
	h := sha256.Sum256([]byte(t))
	return hex.EncodeToString(h[:])
}
