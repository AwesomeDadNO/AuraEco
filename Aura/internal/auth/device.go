package auth

import (
	"crypto/rand"
	"errors"
	"fmt"
	"math/big"
	"slices"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

const CodeLifetime = 5 * time.Minute

var (
	ErrBadCode      = errors.New("auth: invalid or expired pairing code")
	ErrBadDevice    = errors.New("auth: invalid device parameters")
	ErrInviteDenied = errors.New("Only an administrator can replace an existing pairing.")
)

// Code represents a pending 6-digit pairing code.
type Code struct {
	Code        string    `json:"code"`
	ExpiresAt   time.Time `json:"expires_at"`
	CreatedBy   string    `json:"created_by"`
	adminIssued bool
}

// DeviceManager owns pairing codes and device authorization.
type DeviceManager struct {
	store *config.Store
	mu    sync.Mutex
	codes map[string]*Code
}

func NewDeviceManager(store *config.Store) *DeviceManager {
	return &DeviceManager{
		store: store,
		codes: map[string]*Code{},
	}
}

// NewCode generates a 6-digit single-use pairing code.
func (m *DeviceManager) NewCode(creator string) (Code, error) {
	return m.newCode(creator, false)
}

func (m *DeviceManager) NewAdminCode() (Code, error) {
	return m.newCode("admin", true)
}

func (m *DeviceManager) newCode(creator string, adminIssued bool) (Code, error) {
	m.mu.Lock()
	defer m.mu.Unlock()

	// Clear older codes from same creator
	for k, c := range m.codes {
		if (c.CreatedBy == creator && c.adminIssued == adminIssued) || time.Now().After(c.ExpiresAt) {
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
		c := &Code{
			Code:        s,
			ExpiresAt:   time.Now().Add(CodeLifetime),
			CreatedBy:   creator,
			adminIssued: adminIssued,
		}
		m.codes[s] = c
		return *c, nil
	}
}

// CancelCodes drops every open pairing code (after many wrong guesses).
func (m *DeviceManager) CancelCodes() {
	m.mu.Lock()
	clear(m.codes)
	m.mu.Unlock()
}

// ClaimCode verifies a 6-digit code and issues a permanent device Bearer token.
func (m *DeviceManager) ClaimCode(code, deviceID, name, deviceType string, applications ...string) (token string, dev config.Device, err error) {
	if deviceID == "" || len(deviceID) > 128 || strings.TrimSpace(deviceID) != deviceID ||
		strings.EqualFold(deviceID, "admin") || strings.EqualFold(deviceID, "connect-admin") {
		return "", config.Device{}, ErrBadDevice
	}
	if len(applications) > 2 {
		return "", config.Device{}, ErrBadDevice
	}
	requested := ""
	platform := ""
	if len(applications) >= 1 {
		requested = applications[0]
	}
	if len(applications) == 2 {
		platform = applications[1]
	}
	application, valid := config.DeviceApplication(config.Device{ID: deviceID, Type: deviceType, Application: requested})
	if !valid {
		return "", config.Device{}, ErrBadDevice
	}
	m.mu.Lock()
	defer m.mu.Unlock()

	c, ok := m.codes[code]
	if !ok || time.Now().After(c.ExpiresAt) {
		return "", config.Device{}, ErrBadCode
	}

	delete(m.codes, code)

	token = NewToken()
	tokenHash := HashToken(token)

	dev = config.Device{
		Application: application,
		ID:          deviceID,
		Name:        name,
		Type:        deviceType,
		Platform:    platform,
		TokenHash:   tokenHash,
		CanInvite:   deviceType == "PHONE" || deviceType == "DESKTOP" || deviceType == "TABLET",
		CanStream:   true,
		CanRemote:   true,
		CanDownload: true,
		PairedAt:    time.Now().UTC(),
		PairedVia:   c.CreatedBy,
	}

	_, err = m.store.Update(func(cfg *config.Config) error {
		if cfg.Devices == nil {
			cfg.Devices = map[string]config.Device{}
		}
		if !c.adminIssued {
			inviter, ok := cfg.Devices[c.CreatedBy]
			if !ok || !inviter.CanInvite {
				return ErrBadCode
			}
			if _, paired := cfg.Devices[deviceID]; paired {
				return ErrInviteDenied
			}
			dev.SyncProfiles = slices.Clone(inviter.GrantedSyncProfiles())
		} else if previous, paired := cfg.Devices[deviceID]; paired {
			dev.SyncProfiles = slices.Clone(previous.SyncProfiles)
			// Re-pairing by an admin rotates the credential; existing explicit profile permissions remain.
			dev.CanManageProfiles = previous.CanManageProfiles
		}
		cfg.Devices[deviceID] = dev
		return nil
	})
	if err != nil {
		return "", config.Device{}, err
	}

	return token, dev, nil
}

// RegisterSibling issues independent credentials without granting more authority than its authenticated sponsor.
func (m *DeviceManager) RegisterSibling(sponsor config.Device, id, application, name string) (string, config.Device, error) {
	app, valid := config.DeviceApplication(config.Device{Application: application})
	if !valid || application != app || id == "" || len(id) > 128 || strings.TrimSpace(id) != id ||
		strings.EqualFold(id, "admin") || strings.EqualFold(id, "connect-admin") || strings.TrimSpace(name) == "" || len(name) > 128 {
		return "", config.Device{}, ErrBadDevice
	}
	token := NewToken()
	var device config.Device
	_, err := m.store.Update(func(cfg *config.Config) error {
		current, ok := cfg.Devices[sponsor.ID]
		if !ok || !current.CanInvite || current.TokenHash != sponsor.TokenHash {
			return ErrInviteDenied
		}
		sourceApp, ok := config.DeviceApplication(current)
		if !ok || sourceApp == app {
			return ErrBadDevice
		}
		if _, paired := cfg.Devices[id]; paired {
			return ErrInviteDenied
		}
		owner := current.ID
		if current.TailnetOwner != "" {
			owner = current.TailnetOwner
		}
		device = config.Device{
			ID: id, Name: name, Type: current.Type, Platform: current.Platform, Application: app,
			TailnetOwner: owner,
			TokenHash:    HashToken(token), PairedAt: time.Now().UTC(), PairedVia: current.ID,
			CanInvite: current.CanInvite, CanDownload: current.CanDownload, CanStream: current.CanStream,
			CanRemote: current.CanRemote, TailnetBlocked: current.TailnetBlocked,
			SyncProfiles: slices.Clone(current.GrantedSyncProfiles()),
		}
		cfg.Devices[id] = device
		return nil
	})
	if err != nil {
		return "", config.Device{}, err
	}
	return token, device, nil
}

// AuthenticateToken verifies a Bearer token against stored devices.
func (m *DeviceManager) AuthenticateToken(token string) (config.Device, bool) {
	if token == "" {
		return config.Device{}, false
	}
	hash := HashToken(token)
	cfg := m.store.Get()
	for _, dev := range cfg.Devices {
		if dev.ID != "" && dev.TokenHash == hash {
			return dev, true
		}
	}
	return config.Device{}, false
}

func (m *DeviceManager) PairingCodeActive(code string) bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	c := m.codes[code]
	return c != nil && time.Now().Before(c.ExpiresAt)
}

// PairingCodesForBootstrap copies live codes without exposing them through an API.
func (m *DeviceManager) PairingCodesForBootstrap() []Code {
	m.mu.Lock()
	defer m.mu.Unlock()
	out := []Code{}
	for key, c := range m.codes {
		if time.Now().After(c.ExpiresAt) {
			delete(m.codes, key)
		} else {
			out = append(out, *c)
		}
	}
	slices.SortFunc(out, func(a, b Code) int { return b.ExpiresAt.Compare(a.ExpiresAt) })
	return out
}
