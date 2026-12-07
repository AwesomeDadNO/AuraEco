package liveguard

import (
	"context"
	"crypto"
	"crypto/tls"
	"encoding/hex"
	"encoding/json"
	"errors"
	"log"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"auraguard"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/tlscert"
)

type deviceOnlyKey struct{}
type connectionKey struct{}

// DeviceOnly tells AuraCore authentication to exclude all admin shortcuts.
func DeviceOnly(ctx context.Context) bool {
	isDevice, _ := ctx.Value(deviceOnlyKey{}).(bool)
	return isDevice
}

type linkAuthorizer func(deviceID, token string) bool

type trackedConnection struct {
	mu      sync.Mutex
	conn    *tls.Conn
	cancel  context.CancelFunc
	release func()
	closed  bool
	count   atomic.Uint64
}

func (c *trackedConnection) track(registry *auraguard.DeviceRegistry) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.closed || c.conn == nil {
		return false
	}
	if c.release == nil {
		cleanup, err := registry.Track(c.conn)
		if err != nil {
			return false
		}
		c.release = cleanup
	}
	return true
}

func (c *trackedConnection) close() {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.closed = true
	c.cancel()
	if c.release != nil {
		c.release()
		c.release = nil
	}
}

const connectionLifetime = 12 * time.Minute
const connectionRequestLimit = 80_000

// DeviceHTTPS is the listener and its paired-device revocation handle.
type DeviceHTTPS struct {
	observerMu       sync.RWMutex
	pairingObserver  func(string, string, []byte)
	securityObserver func(string, string, string)
	net.Addr
	registry *auraguard.DeviceRegistry
	links    map[string]string
	paused   map[string]string
	linkFile string
	linksMu  sync.RWMutex
	vault    tlscert.Sealer
	host     *http.Server
}

// RequiresGuard reports whether a device has an admitted AuraGuard identity.
func (s *DeviceHTTPS) RequiresGuard(id string) bool {
	return s.EnabledFor(id) && s.HasIdentity(id)
}

func (s *DeviceHTTPS) HasIdentity(id string) bool {
	if id == "" {
		return false
	}
	s.linksMu.RLock()
	defer s.linksMu.RUnlock()
	for encodedPin, device := range s.links {
		if device != id {
			continue
		}
		if pin, err := hex.DecodeString(encodedPin); err == nil && len(pin) == 32 && s.registry.Active([32]byte(pin)) {
			return true
		}
	}
	return false
}

// RevokeDevice invalidates every certificate linked to a removed AuraCore device.
func (s *DeviceHTTPS) RevokeDevice(id string) (result error) {
	s.linksMu.Lock()
	defer func() {
		s.linksMu.Unlock()
		if result == nil {
			s.observeSecurity("device_revoked", id, "AuraGuard identity revoked")
		}
	}()
	for encodedPin, deviceID := range s.links {
		if deviceID != id {
			continue
		}
		pin, err := hex.DecodeString(encodedPin)
		if err != nil {
			return err
		}
		result = errors.Join(result, s.registry.Revoke([32]byte(pin)))
	}
	return result
}

// StartDeviceHTTP hosts the device-only HTTPS pilot. The existing server
// handlers still enforce device and profile permissions after the TLS grant.
func StartDeviceHTTP(ctx context.Context, address, directory string, handler http.Handler, authorize linkAuthorizer, hello Hello, sealers ...tlscert.Sealer) (*DeviceHTTPS, error) {
	if handler == nil || authorize == nil || hello == nil {
		return nil, errors.New("AuraGuard HTTPS requires AuraCore device routes")
	}
	if err := requireLocalBind(address); err != nil {
		return nil, err
	}
	var vault tlscert.Sealer
	if len(sealers) > 0 {
		vault = sealers[0]
	}
	config, registry, err := loadTLS(directory, vault)
	if err != nil {
		return nil, err
	}
	links, err := loadLinks(filepath.Join(directory, "device-links.json"))
	if err != nil {
		return nil, err
	}
	paused, err := loadGuardPolicy(filepath.Join(directory, "device-policy.json"))
	if err != nil {
		return nil, err
	}
	renew, err := loadCertificateRenewal(directory, registry, vault)
	if err != nil {
		return nil, err
	}
	socket, err := net.Listen("tcp", address)
	if err != nil {
		return nil, err
	}
	endpoint := &DeviceHTTPS{vault: vault, Addr: socket.Addr(), registry: registry, links: links, paused: paused, linkFile: filepath.Join(directory, "device-links.json")}
	gate := deviceHTTPGate(endpoint.deviceID, authorize, hello, handler, renew)
	var connections sync.Map
	server := &http.Server{
		TLSConfig: config, ReadHeaderTimeout: 5 * time.Second, IdleTimeout: 60 * time.Second,
		MaxHeaderBytes: 32 << 10, Protocols: new(http.Protocols),
		BaseContext: func(net.Listener) context.Context { return ctx },
		ConnContext: func(parent context.Context, conn net.Conn) context.Context {
			lifetime, cancel := context.WithTimeout(parent, connectionLifetime)
			context.AfterFunc(lifetime, func() { _ = conn.Close() })
			tlsConn, _ := conn.(*tls.Conn)
			state := &trackedConnection{conn: tlsConn, cancel: cancel}
			connections.Store(conn, state)
			return context.WithValue(lifetime, connectionKey{}, state)
		},
		ConnState: func(conn net.Conn, state http.ConnState) {
			if state == http.StateClosed || state == http.StateHijacked {
				if value, ok := connections.LoadAndDelete(conn); ok {
					value.(*trackedConnection).close()
				}
			}
		},
		Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			connection, ok := r.Context().Value(connectionKey{}).(*trackedConnection)
			if !ok || !connection.track(registry) {
				http.Error(w, "AuraGuard connection denied", http.StatusForbidden)
				return
			}
			if connection.count.Add(1) >= connectionRequestLimit {
				w.Header().Set("Connection", "close")
				http.Error(w, "AuraGuard connection renewal required", http.StatusServiceUnavailable)
				return
			}
			gate.ServeHTTP(w, r)
		}),
	}
	server.Protocols.SetHTTP1(true)
	endpoint.host = server
	go func() {
		stop := context.AfterFunc(ctx, func() { _ = server.Close() })
		defer stop()
		if err := server.ServeTLS(socket, "", ""); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Printf("AuraGuard device HTTPS stopped: %v", err)
		}
	}()
	return endpoint, nil
}

func deviceReadRoute(path string) bool {
	switch path {
	case "/api/v1/link/auraguard":
		return true
	case "/api/v1/link/me", "/api/v1/profiles", "/api/v1/media", "/api/v1/media/movies",
		"/api/v1/media/shows", "/api/v1/media/home-videos", "/api/v1/media/music-videos", "/api/v1/media/search":
		return true
	}
	apiPath := strings.Replace(path, "/api/v1/", "/api/", 1)
	switch apiPath {
	case "/api/library", "/api/library/artists", "/api/library/albums", "/api/library/tracks", "/api/library/search",
		"/api/music/status", "/api/music/search", "/api/music/discover":
		return true
	}
	for _, prefix := range []string{"/api/library/artists/", "/api/library/albums/", "/api/library/tracks/", "/api/library/cover/", "/api/library/stream/"} {
		if id, ok := strings.CutPrefix(apiPath, prefix); ok {
			return devicePathID(id)
		}
	}

	for _, prefix := range []string{"/api/v1/media/movies/", "/api/v1/media/shows/", "/api/v1/media/files/", "/api/v1/media/stream/", "/api/v1/media/subtitles/",
		"/api/v1/media/image/poster/", "/api/v1/media/image/backdrop/", "/api/v1/media/image/still/"} {
		if id, ok := strings.CutPrefix(path, prefix); ok {
			return devicePathID(id)
		}
	}
	profilePath, ok := strings.CutPrefix(path, "/api/v1/profiles/")
	if !ok {
		return false
	}
	if id, ok := strings.CutSuffix(profilePath, "/state"); ok {
		return devicePathID(id)
	}
	id, ok := strings.CutSuffix(profilePath, "/tmdb_rules")
	return ok && devicePathID(id)
}

func devicePathID(id string) bool {
	return id != "" && len(id) <= 128 && strings.IndexFunc(id, func(c rune) bool {
		return !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '-' || c == '_')
	}) == -1
}

func loadCertificateRenewal(directory string, registry *auraguard.DeviceRegistry, vault tlscert.Sealer) (func(*tls.Conn) ([]byte, error), error) {
	authority, err := loadIdentity(directory, "device-ca", vault)
	if errors.Is(err, os.ErrNotExist) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}

	signer, ok := authority.PrivateKey.(crypto.Signer)
	if !ok || authority.Leaf == nil || !authority.Leaf.IsCA {
		return nil, auraguard.ErrDeviceIssuer
	}
	return func(conn *tls.Conn) ([]byte, error) {
		return registry.RenewCertificate(conn, authority.Leaf, signer)
	}, nil
}

func (s *DeviceHTTPS) deviceID(pin string) string {
	s.linksMu.RLock()
	defer s.linksMu.RUnlock()
	return s.links[pin]
}

func deviceHTTPGate(linkedDevice func(string) string, authorize linkAuthorizer, hello Hello, handler http.Handler, renew func(*tls.Conn) ([]byte, error)) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		if r.TLS == nil || len(r.TLS.VerifiedChains) == 0 || len(r.TLS.PeerCertificates) == 0 {
			http.Error(w, "AuraGuard connection denied", http.StatusForbidden)
			return
		}
		pin := auraguard.PublicKeyPin(r.TLS.PeerCertificates[0])
		deviceID := linkedDevice(hex.EncodeToString(pin[:]))
		token, found := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
		if deviceID == "" || !found || token == "" || len(token) > 512 || !authorize(deviceID, token) {
			http.Error(w, "AuraGuard device denied", http.StatusUnauthorized)
			return
		}
		// Only explicitly supported device routes pass this gate. The existing
		// handlers still enforce the current device and profile permissions.
		switch r.Method + " " + r.URL.EscapedPath() {
		case "POST /api/auraguard/certificate/renew":
			if renew == nil {
				http.Error(w, "AuraGuard certificate renewal unavailable", http.StatusNotFound)
				return
			}
			connection, ok := r.Context().Value(connectionKey{}).(*trackedConnection)
			if !ok {
				http.Error(w, "AuraGuard connection denied", http.StatusForbidden)
				return
			}
			der, err := renew(connection.conn)
			if err != nil {
				http.Error(w, "AuraGuard certificate renewal denied", http.StatusForbidden)
				return
			}
			w.Header().Set("Content-Type", "application/pkix-cert")
			_, _ = w.Write(der)
		case "GET /api/auraconnect/hello":
			value, err := hello(deviceID, token)
			if err != nil {
				http.Error(w, "AuraGuard profile denied", http.StatusForbidden)
				return
			}
			w.Header().Set("Content-Type", "application/json")
			_ = json.NewEncoder(w).Encode(value)
		default:
			if !deviceRouteAllowed(r.Method, r.URL.EscapedPath()) {
				http.Error(w, "AuraGuard route unavailable", http.StatusNotFound)
				return
			}
			safe := r.Clone(context.WithValue(r.Context(), deviceOnlyKey{}, true))
			safe.Header.Del("Cookie")
			handler.ServeHTTP(w, safe)
		}
	})
}

func (s *DeviceHTTPS) SetPairingObserver(observer func(string, string, []byte)) {
	s.observerMu.Lock()
	defer s.observerMu.Unlock()
	s.pairingObserver = observer
}
func (s *DeviceHTTPS) observePairing(id, remote string, publicKey []byte) {
	s.observerMu.RLock()
	observer := s.pairingObserver
	s.observerMu.RUnlock()
	if observer != nil {
		observer(id, remote, publicKey)
	}
}

func (s *DeviceHTTPS) SetSecurityObserver(observer func(string, string, string)) {
	s.observerMu.Lock()
	defer s.observerMu.Unlock()
	s.securityObserver = observer
}
func (s *DeviceHTTPS) observeSecurity(kind, from, detail string) {
	s.observerMu.RLock()
	observer := s.securityObserver
	s.observerMu.RUnlock()
	if observer != nil {
		observer(kind, from, detail)
	}
}

// Transport admission is explicit; per-route handlers still enforce live grants.
func deviceRouteAllowed(method, path string) bool {
	switch method + " " + path {
	case "GET /api/auraconnect/snapshot", "POST /api/auraconnect/snapshot", "GET /api/auraconnect/stream", "POST /api/auraconnect/dispatch",
		"GET /api/v1/remote/devices", "GET /api/v1/remote/stream", "POST /api/v1/remote/state", "POST /api/v1/remote/command",
		"GET /api/v1/home", "GET /api/v1/home/events", "POST /api/v1/home/action",
		"GET /api/v1/link/devices", "POST /api/v1/link/invite", "POST /api/v1/link/apps", "POST /api/v1/tailnet/join",
		"GET /api/v1/link/maintenance", "GET /api/v1/link/maintenance/errors", "POST /api/v1/link/maintenance/backup", "POST /api/v1/link/maintenance/restart",
		"POST /api/v1/profiles", "DELETE /api/v1/link/me", "DELETE /api/link/me":
		return true
	}
	if method == http.MethodPut && path == "/api/v1/link/auraguard" {
		return true
	}
	if method == http.MethodPut {
		if id, ok := strings.CutPrefix(path, "/api/v1/profiles/"); ok {
			id = strings.TrimSuffix(id, "/tmdb_rules")
			return devicePathID(id)
		}
	}
	if method == http.MethodGet {
		return deviceReadRoute(path)
	}
	if method == http.MethodHead {
		return (strings.HasPrefix(path, "/api/v1/media/") || strings.HasPrefix(strings.Replace(path, "/api/v1/library/", "/api/library/", 1), "/api/library/")) && deviceReadRoute(path)
	}
	return false
}

// ServeOn retains device authentication, revocation and connection limits on tailnet sockets.
func (s *DeviceHTTPS) ServeOn(listener net.Listener) {
	go func() { _ = s.host.ServeTLS(listener, "", "") }()
}
