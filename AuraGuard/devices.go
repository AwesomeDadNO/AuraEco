package auraguard

import (
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"sync"
)

var (
	ErrUnpairedDevice = errors.New("auraguard: device key is not registered")
	ErrRevokedDevice  = errors.New("auraguard: device key was revoked")
)

type deviceState struct {
	revoked bool
	active  map[*tls.Conn]struct{}
}

// DeviceRegistry tracks admitted device keys and active TLS connections in
// memory. Use OpenDeviceRegistry to back it with a private directory.
type DeviceRegistry struct {
	mu      sync.Mutex
	devices map[[sha256.Size]byte]*deviceState
	store   string
}

// Register admits a fingerprint verified through authenticated pairing.
func (r *DeviceRegistry) Register(pin [sha256.Size]byte) error {
	if pin == ([sha256.Size]byte{}) {
		return ErrUnpairedDevice
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	if state := r.devices[pin]; state != nil {
		if state.revoked {
			return ErrRevokedDevice
		}
		return nil
	}
	if r.devices == nil {
		r.devices = make(map[[sha256.Size]byte]*deviceState)
	}
	if err := r.persist(pin, deviceApproved); err != nil {
		return err
	}
	r.devices[pin] = &deviceState{active: make(map[*tls.Conn]struct{})}
	return nil
}

func (r *DeviceRegistry) admitted(pin [sha256.Size]byte) (*deviceState, error) {
	state := r.devices[pin]
	if state == nil {
		return nil, ErrUnpairedDevice
	}
	if state.revoked {
		return nil, ErrRevokedDevice
	}
	return state, nil
}

// Active reports whether a verified fingerprint is still admitted.
func (r *DeviceRegistry) Active(pin [sha256.Size]byte) bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	_, err := r.admitted(pin)
	return err == nil
}

// Authorize implements the post-certificate verification check in ServerTLS.
func (r *DeviceRegistry) Authorize(cert *x509.Certificate) error {
	if cert == nil {
		return ErrUnpairedDevice
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	_, err := r.admitted(PublicKeyPin(cert))
	return err
}

// Track registers a verified connection before its first application request.
// Call the returned cleanup only after closing the connection.
func (r *DeviceRegistry) Track(conn *tls.Conn) (func(), error) {
	state := conn.ConnectionState()
	if !state.HandshakeComplete || state.Version != tls.VersionTLS13 ||
		state.DidResume || len(state.VerifiedChains) == 0 || len(state.PeerCertificates) == 0 {
		_ = conn.NetConn().Close()
		return nil, ErrTLSConfig
	}
	pin := PublicKeyPin(state.PeerCertificates[0])
	r.mu.Lock()
	device, err := r.admitted(pin)
	if err == nil {
		device.active[conn] = struct{}{}
	}
	r.mu.Unlock()
	if err != nil {
		_ = conn.NetConn().Close()
		return nil, err
	}
	return func() {
		r.mu.Lock()
		defer r.mu.Unlock()
		delete(device.active, conn)
	}, nil
}

// Revoke permanently rejects a key in this registry and closes its tracked
// connections. Establishing trust again requires a new device key. A storage
// error leaves the key blocked in memory. Retry before restarting the service.
func (r *DeviceRegistry) Revoke(pin [sha256.Size]byte) error {
	if pin == ([sha256.Size]byte{}) {
		return ErrUnpairedDevice
	}
	r.mu.Lock()
	if r.devices == nil {
		r.devices = make(map[[sha256.Size]byte]*deviceState)
	}
	device := r.devices[pin]
	if device == nil {
		device = new(deviceState)
		r.devices[pin] = device
	}
	device.revoked = true
	active := device.active
	device.active = nil
	r.mu.Unlock()

	// Close the underlying transport so a peer cannot hold up revocation by
	// refusing to read a TLS close notification.
	for conn := range active {
		_ = conn.NetConn().Close()
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.persist(pin, deviceRevoked)
}
