package auraguard

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/hkdf"
	"crypto/sha512"
	"encoding/binary"
	"errors"
	"sync"
	"time"
)

const (
	packetLimit    = 100_000
	recordLifetime = 15 * time.Minute
	headerSize     = 9
	maxPayloadSize = 1 << 20
	maxAADSize     = 4096
)

var (
	ErrSessionExpired = errors.New("auraguard: fresh authenticated session required")
	ErrRecordSequence = errors.New("auraguard: record is out of sequence")
	ErrRecordFormat   = errors.New("auraguard: invalid record format")
)

// session stays internal until the transport can assign a unique authenticated
// key context to each instance and replace both directions together on expiry.
type session struct {
	mu      sync.Mutex
	send    cipher.AEAD
	receive cipher.AEAD
	sent    uint64
	read    uint64
	expires time.Time
}

func newSession(secret []byte, server bool, established time.Time) (*session, error) {
	clientToServer, err := recordCipher(secret, "client to server")
	if err != nil {
		return nil, err
	}
	serverToClient, err := recordCipher(secret, "server to client")
	if err != nil {
		return nil, err
	}
	send, receive := clientToServer, serverToClient
	if server {
		send, receive = serverToClient, clientToServer
	}
	return &session{send: send, receive: receive, expires: established.Add(recordLifetime)}, nil
}

func recordCipher(secret []byte, direction string) (cipher.AEAD, error) {
	key, err := hkdf.Key(sha512.New384, secret, nil, "AuraGuard record v1: "+direction, 32)
	if err != nil {
		return nil, err
	}
	defer clear(key)
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	return cipher.NewGCM(block)
}

func recordNonce(sequence uint64) [12]byte {
	var nonce [12]byte
	binary.BigEndian.PutUint64(nonce[4:], sequence)
	return nonce
}

func (s *session) Seal(payload, metadata []byte) ([]byte, error) {
	if len(payload) > maxPayloadSize || len(metadata) > maxAADSize {
		return nil, ErrRecordFormat
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.sent >= packetLimit || !time.Now().Before(s.expires) {
		return nil, ErrSessionExpired
	}
	s.sent++
	var header [headerSize]byte
	header[0] = 1
	binary.BigEndian.PutUint64(header[1:], s.sent)
	nonce := recordNonce(s.sent)
	aad := append(header[:headerSize:headerSize], metadata...)
	packet := append([]byte(nil), header[:]...)
	return s.send.Seal(packet, nonce[:], payload, aad), nil
}

func (s *session) Open(packet, metadata []byte) ([]byte, error) {
	minSize := headerSize + s.receive.Overhead()
	if len(packet) < minSize || len(packet) > minSize+maxPayloadSize ||
		len(metadata) > maxAADSize || packet[0] != 1 {
		return nil, ErrRecordFormat
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.read >= packetLimit || !time.Now().Before(s.expires) {
		return nil, ErrSessionExpired
	}
	sequence := binary.BigEndian.Uint64(packet[1:headerSize])
	if sequence != s.read+1 {
		return nil, ErrRecordSequence
	}
	nonce := recordNonce(sequence)
	aad := append(packet[:headerSize:headerSize], metadata...)
	payload, err := s.receive.Open(nil, nonce[:], packet[headerSize:], aad)
	if err != nil {
		return nil, err
	}
	s.read = sequence
	return payload, nil
}
