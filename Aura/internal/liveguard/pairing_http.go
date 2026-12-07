package liveguard

import (
	"context"
	"crypto"
	"crypto/ed25519"
	"crypto/tls"
	"crypto/x509"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"sync"
	"time"

	"auraguard"
)

type pairingFailures struct {
	count   int
	expires time.Time
}

type PairingHTTPS struct {
	edgeMu   sync.Mutex
	failures map[string]pairingFailures
	net.Addr
	mu           sync.Mutex
	endpoint     *DeviceHTTPS
	server       *x509.Certificate
	issuer       *x509.Certificate
	signer       crypto.Signer
	deviceExists func(string) bool
	pending      *auraguard.QRPairing
	device       string
	pendingUntil time.Time
	bundle       PairingBundle
	host         *http.Server
}

type PairingBundle struct {
	Offer             auraguard.PairingOffer `json:"offer"`
	ServerCertificate []byte                 `json:"server_certificate"`
	DeviceCA          []byte                 `json:"device_ca"`
	DevicePort        string                 `json:"device_port"`
	Port              string                 `json:"port"`
}

func StartPairingHTTPS(ctx context.Context, address, directory string, endpoint *DeviceHTTPS, deviceExists func(string) bool) (*PairingHTTPS, error) {
	if endpoint == nil || deviceExists == nil {
		return nil, auraguard.ErrPairing
	}
	if err := requireLocalBind(address); err != nil {
		return nil, err
	}
	identity, err := loadIdentity(directory, "server", endpoint.vault)
	if err != nil {
		return nil, err
	}
	authority, err := loadIdentity(directory, "device-ca", endpoint.vault)
	if err != nil {
		return nil, err
	}
	signer, ok := authority.PrivateKey.(crypto.Signer)
	if !ok || authority.Leaf == nil || identity.Leaf == nil || !authority.Leaf.IsCA {
		return nil, auraguard.ErrDeviceIssuer
	}
	config, err := auraguard.PairingServerTLS(identity)
	if err != nil {
		return nil, err
	}
	socket, err := net.Listen("tcp", address)
	if err != nil {
		return nil, err
	}
	pair := &PairingHTTPS{Addr: socket.Addr(), endpoint: endpoint, server: identity.Leaf, issuer: authority.Leaf, signer: signer, deviceExists: deviceExists}
	mux := http.NewServeMux()
	mux.HandleFunc("POST /pair", pair.claim)
	host := &http.Server{Handler: mux, TLSConfig: config, ConnState: pair.observeConnection, ReadHeaderTimeout: 10 * time.Second, ReadTimeout: 10 * time.Second, WriteTimeout: 10 * time.Second, MaxHeaderBytes: 8 << 10}
	pair.host = host
	go func() {
		stop := context.AfterFunc(ctx, func() { _ = host.Close() })
		defer stop()
		_ = host.ServeTLS(socket, "", "")
	}()
	return pair, nil
}

// Offer authorizes one pending enrollment for a device selected by the administrator.
func (p *PairingHTTPS) Offer(device string) (PairingBundle, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if !p.deviceExists(device) {
		return PairingBundle{}, auraguard.ErrPairing
	}
	if p.pending != nil && time.Now().Before(p.pendingUntil) && p.deviceExists(p.device) {
		if p.device != device {
			return PairingBundle{}, auraguard.ErrPairing
		}
		return p.bundle, nil
	}
	pair, offer, err := auraguard.BeginQRPairing(auraguard.PublicKeyPin(p.server), p.endpoint.registry)
	if err != nil {
		return PairingBundle{}, err
	}
	p.pending, p.device = pair, device
	_, port, _ := net.SplitHostPort(p.Addr.String())
	_, devicePort, _ := net.SplitHostPort(p.endpoint.Addr.String())
	p.bundle = PairingBundle{Offer: offer, ServerCertificate: p.server.Raw, DeviceCA: p.issuer.Raw, Port: port, DevicePort: devicePort}
	p.pendingUntil = time.Now().Add(2 * time.Minute)
	return p.bundle, nil
}

func (p *PairingHTTPS) claim(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		http.Error(w, "Invalid peer", http.StatusBadRequest)
		return
	}
	if !p.allowPairingPeer(host) {
		w.Header().Set("Retry-After", "600")
		http.Error(w, "AuraGuard pairing temporarily blocked", http.StatusTooManyRequests)
		return
	}
	accepted := false
	defer func() { p.recordPairingResult(host, accepted) }()
	var proof auraguard.PairingProof
	decoder := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096))
	decoder.DisallowUnknownFields()
	if r.TLS == nil || decoder.Decode(&proof) != nil || decoder.Decode(new(any)) != io.EOF {
		http.Error(w, "Invalid AuraGuard proof", http.StatusBadRequest)
		return
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.pending == nil || !p.deviceExists(p.device) {
		http.Error(w, "AuraGuard pairing denied", http.StatusForbidden)
		return
	}
	err = p.endpoint.enroll(p.device, p.pending, *r.TLS, proof, p.issuer, p.signer, w, p.deviceExists)
	if err != nil {
		http.Error(w, "AuraGuard pairing denied", http.StatusForbidden)
		return
	}
	var publicKey []byte
	if proof.P256 != nil {
		publicKey = proof.P256.SPKI
	} else {
		publicKey, _ = x509.MarshalPKIXPublicKey(ed25519.PublicKey(proof.PublicKey[:]))
	}
	p.endpoint.observePairing(p.device, r.RemoteAddr, publicKey)
	p.pending, p.device = nil, ""
	accepted = true
}

func (s *DeviceHTTPS) enroll(id string, pending *auraguard.QRPairing, state tls.ConnectionState, proof auraguard.PairingProof, issuer *x509.Certificate, signer crypto.Signer, w http.ResponseWriter, exists func(string) bool) error {
	s.linksMu.Lock()
	defer s.linksMu.Unlock()
	if !exists(id) {
		return auraguard.ErrPairing
	}
	der, err := pending.ClaimCertificate(state, proof, issuer, signer)
	if err != nil {
		return err
	}
	leaf, err := x509.ParseCertificate(der)
	if err != nil {
		return err
	}
	pin := auraguard.PublicKeyPin(leaf)
	encoded := hex.EncodeToString(pin[:])
	if previous := s.links[encoded]; previous != "" && previous != id {
		return auraguard.ErrPairing
	}
	s.links[encoded] = id
	if err := saveDeviceLinks(s.linkFile, s.links); err != nil {
		delete(s.links, encoded)
		return errors.Join(err, s.registry.Revoke(pin))
	}
	w.Header().Set("Content-Type", "application/pkix-cert")
	_, _ = w.Write(der)
	return nil
}

func saveDeviceLinks(path string, links map[string]string) error {
	data, err := json.Marshal(links)
	if err != nil {
		return err
	}
	if len(data) > 128<<10 {
		return errors.New("AuraGuard device links limit exceeded")
	}
	file, err := os.CreateTemp(filepath.Dir(path), ".device-links-*")
	if err != nil {
		return err
	}
	defer os.Remove(file.Name())
	_, writeErr := file.Write(data)
	if err := errors.Join(writeErr, file.Sync(), file.Close()); err != nil {
		return err
	}
	return auraguard.ReplacePrivateFile(file.Name(), path)
}

// Only the socket peer is trusted; forwarded headers cannot evade quarantine.
func (p *PairingHTTPS) allowPairingPeer(host string) bool {
	p.edgeMu.Lock()
	defer p.edgeMu.Unlock()
	now := time.Now()
	for ip, failures := range p.failures {
		if !now.Before(failures.expires) {
			delete(p.failures, ip)
		}
	}
	failures, exists := p.failures[host]
	if exists {
		return failures.count < 3
	}
	// Bound unauthenticated state even if many distinct peers send invalid proofs.
	return len(p.failures) < 4096
}

func (p *PairingHTTPS) recordPairingResult(host string, accepted bool) {
	p.edgeMu.Lock()
	quarantined := false
	defer func() {
		p.edgeMu.Unlock()
		if quarantined && p.endpoint != nil {
			p.endpoint.observeSecurity("pairing_quarantined", host, "Three invalid AuraGuard pairing attempts")
		}
	}()
	if accepted {
		delete(p.failures, host)
		return
	}
	if p.failures == nil {
		p.failures = make(map[string]pairingFailures)
	}
	failures := p.failures[host]
	if failures.count == 0 {
		failures.expires = time.Now().Add(10 * time.Minute)
	}
	if failures.count < 3 {
		failures.count++
		if failures.count == 3 {
			failures.expires = time.Now().Add(10 * time.Minute)
			quarantined = true
		}
	}
	if len(p.failures) < 4096 || p.failures[host].count > 0 {
		p.failures[host] = failures
	}
}

// Count failures that occur before an HTTP proof can be submitted as well.
func (p *PairingHTTPS) observeConnection(conn net.Conn, state http.ConnState) {
	host, _, err := net.SplitHostPort(conn.RemoteAddr().String())
	if err != nil {
		_ = conn.Close()
		return
	}
	switch state {
	case http.StateNew:
		if !p.allowPairingPeer(host) {
			_ = conn.Close()
		}
	case http.StateClosed:
		if secure, ok := conn.(*tls.Conn); ok && !secure.ConnectionState().HandshakeComplete {
			p.recordPairingResult(host, false)
		}
	}
}

// ServeOn attaches the same authenticated pairing service to an embedded tailnet listener.
func (p *PairingHTTPS) ServeOn(listener net.Listener) {
	go func() { _ = p.host.ServeTLS(listener, "", "") }()
}
