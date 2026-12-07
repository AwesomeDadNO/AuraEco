// Package guard is AuraGuard: the part of AuraCore's core that keeps it safe. It is not a module and cannot be
// switched off. It holds:
//
//   - the vault: AuraCore's own key, and encryption of what it stores (secrets in the settings, the event log);
//   - lock-outs: wrong passwords and pairing codes are counted per address, and too many lock it out for a
//     while, growing each time; many wrong pairing codes in total cancel every open code;
//   - security events (refused logins, lock-outs, refused requests) for the security page and the event log.
//
// Logins and device tokens (internal/auth), the HTTPS certificate (internal/tlscert), signed links
// (internal/signurl) and encrypted backups (internal/backup) are AuraGuard's too; they keep their own packages
// and the web server reaches them through the same rules.
package guard

import (
	"log"
	"sync"
	"time"
)

// Event is one thing the security page lists.
type Event struct {
	At     time.Time `json:"at"`
	Kind   string    `json:"kind"` // login_failed, login_locked, pairing_failed, pairing_locked, codes_cancelled, cross_site
	From   string    `json:"from"`
	Detail string    `json:"detail,omitempty"`
}

type failures struct {
	count int
	locks int // how many times this address has been locked out (each lock-out is longer)
	until time.Time
	last  time.Time
}

// Guard is AuraGuard.
type Guard struct {
	vault *Vault

	mu        sync.Mutex
	fails     map[string]*failures
	events    []Event
	claimMiss []time.Time // wrong pairing codes from anywhere, for the total limit
	onEvent   func(kind, from, detail string)
}

// Open starts AuraGuard with the key in dataDir, made on first start.
func Open(dataDir string) (*Guard, error) {
	key, err := loadKey(dataDir)
	if err != nil {
		return nil, err
	}
	v, err := NewVault(key)
	if err != nil {
		return nil, err
	}
	g := New()
	g.vault = v
	return g, nil
}

// New is AuraGuard without a vault (nothing is encrypted): for tests and tools.
func New() *Guard { return &Guard{fails: map[string]*failures{}} }

// Vault encrypts what AuraCore stores. It is nil when AuraGuard was made with New.
func (g *Guard) Vault() *Vault { return g.vault }

// OnEvent also hands each security event to fn (the core writes them to its event log).
func (g *Guard) OnEvent(fn func(kind, from, detail string)) {
	g.mu.Lock()
	g.onEvent = fn
	g.mu.Unlock()
}

// LockedFor reports how long key is still locked out (0 when it may try).
func (g *Guard) LockedFor(key string) time.Duration {
	g.mu.Lock()
	defer g.mu.Unlock()
	if f := g.fails[key]; f != nil && time.Now().Before(f.until) {
		return time.Until(f.until).Round(time.Second)
	}
	return 0
}

// Fail counts a wrong attempt; after limit of them the key is locked out for base, doubled each time it
// happens again, up to an hour. It reports whether this attempt caused a lock-out.
func (g *Guard) Fail(key string, limit int, base time.Duration) bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	now := time.Now()
	f := g.fails[key]
	if f == nil || now.Sub(f.last) > 24*time.Hour {
		f = &failures{}
		g.fails[key] = f
		if len(g.fails) > 10000 { // never grow without end: forget the oldest quiet entries
			for k, v := range g.fails {
				if now.Sub(v.last) > time.Hour {
					delete(g.fails, k)
				}
			}
		}
	}
	f.last = now
	f.count++
	if f.count < limit {
		return false
	}
	d := base << min(f.locks, 6)
	if d > time.Hour {
		d = time.Hour
	}
	f.until, f.count = now.Add(d), 0
	f.locks++
	return true
}

// Succeed forgets the wrong attempts of key.
func (g *Guard) Succeed(key string) {
	g.mu.Lock()
	delete(g.fails, key)
	g.mu.Unlock()
}

// Record keeps a security event (the last 300) and logs it.
func (g *Guard) Record(kind, from, detail string) {
	g.mu.Lock()
	g.events = append(g.events, Event{At: time.Now().UTC(), Kind: kind, From: from, Detail: detail})
	if len(g.events) > 300 {
		g.events = g.events[len(g.events)-300:]
	}
	hook := g.onEvent
	g.mu.Unlock()
	log.Printf("Security: %s from %s %s", kind, from, detail)
	if hook != nil {
		hook(kind, from, detail)
	}
}

// Recent lists the kept security events, the newest first.
func (g *Guard) Recent() []Event {
	g.mu.Lock()
	defer g.mu.Unlock()
	out := make([]Event, 0, len(g.events))
	for i := len(g.events) - 1; i >= 0; i-- {
		out = append(out, g.events[i])
	}
	return out
}

// TooManyClaims counts a wrong pairing code from anywhere and reports when there have been so many in ten
// minutes that the open codes should be cancelled (someone is guessing from many addresses).
func (g *Guard) TooManyClaims() bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	now := time.Now()
	keep := g.claimMiss[:0]
	for _, t := range g.claimMiss {
		if now.Sub(t) < 10*time.Minute {
			keep = append(keep, t)
		}
	}
	g.claimMiss = append(keep, now)
	if len(g.claimMiss) >= 30 {
		g.claimMiss = nil
		return true
	}
	return false
}
