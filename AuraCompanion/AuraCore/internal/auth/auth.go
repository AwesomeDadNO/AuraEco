// Package auth implements AuraCore's security master kernel, password hashing, and session management.
package auth

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"net/http"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/pbkdf2"
)

const (
	saltBytes      = 16
	keyBytes       = 32
	defaultIter    = 100_000
	sessionCookie  = "auracore_session"
	sessionTTL     = 7 * 24 * time.Hour
	tokenPrefix    = "ac_"
)

var (
	ErrUnauthorized = errors.New("auth: unauthorized access")
	ErrForbidden    = errors.New("auth: permission denied")
)

// Sessions manages admin session cookies.
type Sessions struct {
	mu     sync.Mutex
	valid  map[string]time.Time
	maxAge time.Duration
}

func NewSessions(maxAge time.Duration) *Sessions {
	if maxAge <= 0 {
		maxAge = sessionTTL
	}
	return &Sessions{valid: map[string]time.Time{}, maxAge: maxAge}
}

func (s *Sessions) Create() string {
	b := make([]byte, 32)
	rand.Read(b)
	id := hex.EncodeToString(b)

	s.mu.Lock()
	defer s.mu.Unlock()
	s.valid[id] = time.Now().Add(s.maxAge)
	return id
}

func (s *Sessions) Valid(id string) bool {
	if id == "" {
		return false
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	exp, ok := s.valid[id]
	if !ok {
		return false
	}
	if time.Now().After(exp) {
		delete(s.valid, id)
		return false
	}
	return true
}

func (s *Sessions) Delete(id string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	delete(s.valid, id)
}

// HashPassword hashes a password using PBKDF2-SHA256.
func HashPassword(password string) (hashBase64, saltBase64 string, iter int, err error) {
	salt := make([]byte, saltBytes)
	if _, err := rand.Read(salt); err != nil {
		return "", "", 0, err
	}
	dk := pbkdf2.Key([]byte(password), salt, defaultIter, keyBytes, sha256.New)
	return base64.StdEncoding.EncodeToString(dk), base64.StdEncoding.EncodeToString(salt), defaultIter, nil
}

// VerifyPassword verifies a password against PBKDF2-SHA256 parameters.
func VerifyPassword(password, hashBase64, saltBase64 string, iter int) bool {
	salt, err := base64.StdEncoding.DecodeString(saltBase64)
	if err != nil || len(salt) == 0 {
		return false
	}
	expectedHash, err := base64.StdEncoding.DecodeString(hashBase64)
	if err != nil {
		return false
	}
	if iter <= 0 {
		iter = defaultIter
	}
	dk := pbkdf2.Key([]byte(password), salt, iter, len(expectedHash), sha256.New)
	return hmac.Equal(dk, expectedHash)
}

// NewToken generates a crypto-random Bearer token for device pairing.
func NewToken() string {
	b := make([]byte, 32)
	rand.Read(b)
	return tokenPrefix + base64.RawURLEncoding.EncodeToString(b)
}

// HashToken hashes a Bearer token with SHA-256 for secure storage.
func HashToken(token string) string {
	h := sha256.Sum256([]byte(token))
	return hex.EncodeToString(h[:])
}

// BearerToken extracts the token from Authorization: Bearer <token> header.
func BearerToken(r *http.Request) string {
	auth := r.Header.Get("Authorization")
	if strings.HasPrefix(auth, "Bearer ") {
		return strings.TrimSpace(strings.TrimPrefix(auth, "Bearer "))
	}
	return ""
}
