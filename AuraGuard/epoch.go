package auraguard

import (
	"crypto/tls"
	"encoding/binary"
	"errors"
	"sync"
	"time"
)

const (
	epochSize          = 8
	epochGrace         = 3 * time.Second
	rotateAfter        = 12 * time.Minute
	rotateAfterRecords = 80_000
)

var ErrEpoch = errors.New("auraguard: unavailable key epoch")

type keyEpoch struct {
	number uint64
	key    *session
}

// An epoch session belongs to one authenticated connection. The transport must
// coordinate prepare and activate through authenticated control messages.
type epochSession struct {
	mu        sync.Mutex
	master    []byte
	server    bool
	current   keyEpoch
	prepared  keyEpoch
	previous  keyEpoch
	graceEnds time.Time
}

// Call once on a connection configured by ClientTLS or ServerTLS. Creating
// multiple record sessions for the same TLS connection would reuse keys.
func epochSessionFromTLS(state tls.ConnectionState, server bool) (*epochSession, error) {
	if !state.HandshakeComplete || state.Version != tls.VersionTLS13 ||
		state.DidResume || len(state.VerifiedChains) == 0 {
		return nil, ErrTLSConfig
	}
	master, err := state.ExportKeyingMaterial("EXPORTER-AuraGuard-epochs-v2", nil, 32)
	if err != nil {
		return nil, err
	}
	defer clear(master)
	return newEpochSession(master, server), nil
}

func newEpochSession(master []byte, server bool) *epochSession {
	return &epochSession{master: append([]byte(nil), master...), server: server}
}

func (e *epochSession) prepare(number uint64, now time.Time) error {
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.master == nil {
		return ErrSessionExpired
	}
	if number == 0 || number != e.current.number+1 || e.prepared.key != nil {
		return ErrEpoch
	}
	// Fixed-size master followed by a big-endian epoch makes each HKDF input unique.
	input := binary.BigEndian.AppendUint64(append([]byte(nil), e.master...), number)
	defer clear(input)
	key, err := newSession(input, e.server, now)
	if err != nil {
		return err
	}
	e.prepared = keyEpoch{number: number, key: key}
	return nil
}

func (e *epochSession) activate(number uint64, now time.Time) error {
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.master == nil {
		return ErrSessionExpired
	}
	if e.prepared.key == nil || e.prepared.number != number {
		return ErrEpoch
	}
	if !now.Before(e.prepared.key.expires) {
		return ErrSessionExpired
	}
	e.previous = e.current
	if e.previous.key != nil {
		e.previous.key.send = nil
	}
	e.graceEnds = now.Add(epochGrace)
	e.current = e.prepared
	e.prepared = keyEpoch{}
	return nil
}

func (e *epochSession) rotationDue(now time.Time) bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	key := e.current.key
	return key != nil && (key.sent >= rotateAfterRecords || key.read >= rotateAfterRecords ||
		!now.Before(key.expires.Add(-recordLifetime+rotateAfter)))
}

func (e *epochSession) seal(payload, metadata []byte) ([]byte, error) {
	e.mu.Lock()
	defer e.mu.Unlock()
	e.discardPrevious(time.Now())
	if e.current.key == nil {
		return nil, ErrSessionExpired
	}
	if len(metadata) > maxAADSize-epochSize {
		return nil, ErrRecordFormat
	}
	epoch := binary.BigEndian.AppendUint64(nil, e.current.number)
	packet, err := e.current.key.Seal(payload, append(append([]byte(nil), epoch...), metadata...))
	if err != nil {
		return nil, err
	}
	return append(epoch, packet...), nil
}

func (e *epochSession) open(packet, metadata []byte, now time.Time) ([]byte, error) {
	e.mu.Lock()
	defer e.mu.Unlock()
	e.discardPrevious(now)
	if e.master == nil {
		return nil, ErrSessionExpired
	}
	if len(packet) < epochSize || len(metadata) > maxAADSize-epochSize {
		return nil, ErrRecordFormat
	}
	number := binary.BigEndian.Uint64(packet[:epochSize])
	for _, epoch := range [...]keyEpoch{e.current, e.prepared, e.previous} {
		if epoch.number == number && epoch.key != nil {
			return epoch.key.Open(packet[epochSize:], append(append([]byte(nil), packet[:epochSize]...), metadata...))
		}
	}
	return nil, ErrEpoch
}

func (e *epochSession) discardPrevious(now time.Time) {
	if !now.Before(e.graceEnds) {
		e.previous = keyEpoch{}
	}
}

// Close discards this session and clears its retained exporter material.
func (e *epochSession) Close() {
	e.mu.Lock()
	defer e.mu.Unlock()
	clear(e.master)
	e.master = nil
	e.current, e.prepared, e.previous = keyEpoch{}, keyEpoch{}, keyEpoch{}
}
