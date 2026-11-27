// Package auth handles the single admin account: password hashing,
// login sessions and a brute-force limiter.
package auth

import (
	"crypto/pbkdf2"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"sync"
	"time"
)

// Iterations is the PBKDF2-SHA256 work factor (OWASP 2023 recommendation).
const Iterations = 600_000

// Hash derives a password hash with a fresh random salt.
func Hash(password string) (hash, salt string, iterations int, err error) {
	s := make([]byte, 16)
	if _, err := rand.Read(s); err != nil {
		return "", "", 0, err
	}
	h, err := pbkdf2.Key(sha256.New, password, s, Iterations, 32)
	if err != nil {
		return "", "", 0, err
	}
	return base64.StdEncoding.EncodeToString(h), base64.StdEncoding.EncodeToString(s), Iterations, nil
}

// Verify reports whether password matches the stored hash.
func Verify(password, hash, salt string, iterations int) bool {
	want, err1 := base64.StdEncoding.DecodeString(hash)
	s, err2 := base64.StdEncoding.DecodeString(salt)
	if err1 != nil || err2 != nil || iterations <= 0 || len(want) == 0 {
		return false
	}
	got, err := pbkdf2.Key(sha256.New, password, s, iterations, len(want))
	return err == nil && subtle.ConstantTimeCompare(got, want) == 1
}

// RandomToken returns n random bytes, URL-safe base64 encoded.
func RandomToken(n int) string {
	b := make([]byte, n)
	rand.Read(b)
	return base64.RawURLEncoding.EncodeToString(b)
}

// Sessions keeps logged-in sessions in memory; a restart logs everyone out.
type Sessions struct {
	TTL time.Duration
	mu  sync.Mutex
	m   map[string]time.Time // token -> expiry
	now func() time.Time
}

func NewSessions(ttl time.Duration) *Sessions {
	return &Sessions{TTL: ttl, m: map[string]time.Time{}, now: time.Now}
}

// Create starts a session and returns its token.
func (s *Sessions) Create() string {
	tok := RandomToken(32)
	s.mu.Lock()
	defer s.mu.Unlock()
	now := s.now()
	for k, exp := range s.m { // drop expired sessions
		if now.After(exp) {
			delete(s.m, k)
		}
	}
	s.m[tok] = now.Add(s.TTL)
	return tok
}

// Valid reports whether token is a live session, extending it if so.
func (s *Sessions) Valid(token string) bool {
	if token == "" {
		return false
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	exp, ok := s.m[token]
	now := s.now()
	if !ok || now.After(exp) {
		delete(s.m, token)
		return false
	}
	s.m[token] = now.Add(s.TTL)
	return true
}

func (s *Sessions) Delete(token string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	delete(s.m, token)
}

// DeleteAllExcept ends every session but keep (used after a password change).
func (s *Sessions) DeleteAllExcept(keep string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	for k := range s.m {
		if k != keep {
			delete(s.m, k)
		}
	}
}

// Limiter blocks a client after too many failed logins.
type Limiter struct {
	MaxFailures int
	Window      time.Duration
	mu          sync.Mutex
	m           map[string]*attempts
	now         func() time.Time
}

type attempts struct {
	count int
	first time.Time
}

func NewLimiter(maxFailures int, window time.Duration) *Limiter {
	return &Limiter{MaxFailures: maxFailures, Window: window, m: map[string]*attempts{}, now: time.Now}
}

// Blocked reports whether key has used up its attempts, and for how long.
func (l *Limiter) Blocked(key string) (bool, time.Duration) {
	l.mu.Lock()
	defer l.mu.Unlock()
	a, ok := l.m[key]
	if !ok {
		return false, 0
	}
	left := a.first.Add(l.Window).Sub(l.now())
	if left <= 0 {
		delete(l.m, key)
		return false, 0
	}
	return a.count >= l.MaxFailures, left
}

func (l *Limiter) Fail(key string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	a, ok := l.m[key]
	if !ok || now.Sub(a.first) > l.Window {
		l.m[key] = &attempts{count: 1, first: now}
		return
	}
	a.count++
}

func (l *Limiter) Reset(key string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	delete(l.m, key)
}
