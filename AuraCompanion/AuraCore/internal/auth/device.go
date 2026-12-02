package auth

import (
	"crypto/rand"
	"errors"
	"fmt"
	"math/big"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

const CodeLifetime = 5 * time.Minute

var (
	ErrBadCode   = errors.New("auth: invalid or expired pairing code")
	ErrBadDevice = errors.New("auth: invalid device parameters")
)

// Code represents a pending 6-digit pairing code.
type Code struct {
	Code      string    `json:"code"`
	ExpiresAt time.Time `json:"expires_at"`
	CreatedBy string    `json:"created_by"`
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
	m.mu.Lock()
	defer m.mu.Unlock()

	// Clear older codes from same creator
	for k, c := range m.codes {
		if c.CreatedBy == creator || time.Now().After(c.ExpiresAt) {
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
			Code:      s,
			ExpiresAt: time.Now().Add(CodeLifetime),
			CreatedBy: creator,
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
func (m *DeviceManager) ClaimCode(code, deviceID, name, deviceType string) (token string, dev config.Device, err error) {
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
		ID:          deviceID,
		Name:        name,
		Type:        deviceType,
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
		cfg.Devices[deviceID] = dev
		return nil
	})
	if err != nil {
		return "", config.Device{}, err
	}

	return token, dev, nil
}

// AuthenticateToken verifies a Bearer token against stored devices.
func (m *DeviceManager) AuthenticateToken(token string) (config.Device, bool) {
	if token == "" {
		return config.Device{}, false
	}
	hash := HashToken(token)
	cfg := m.store.Get()
	for _, dev := range cfg.Devices {
		if dev.TokenHash == hash {
			return dev, true
		}
	}
	return config.Device{}, false
}
