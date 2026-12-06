package auraguard

import (
	"crypto/sha256"
	"crypto/tls"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"sync"
	"time"
)

const (
	recordRequest byte = iota + 1
	recordResponse
	recordRotate
	recordConfirm

	recordTransportTimeout = 10 * time.Second
	recordTransportIdle    = 30 * time.Second
	minTransportFrame      = epochSize + headerSize + 16 + 1
	maxTransportFrame      = minTransportFrame + maxPayloadSize - 1
)

const recordTransportAAD = "AuraGuard ordered transport v1"

var ErrRecordTransport = errors.New("auraguard: invalid record transport message")

type recordTransport struct {
	conn  *tls.Conn
	epoch *epochSession
}

// RecordClient exchanges ordered requests over a dedicated authenticated TLS
// connection. Failure closes the connection so callers must reconnect.
type RecordClient struct {
	mu        sync.Mutex
	transport *recordTransport
}

// OpenRecordTransport takes ownership of raw. Use a ClientTLS configuration.
func OpenRecordTransport(raw net.Conn, config *tls.Config) (*RecordClient, error) {
	transport, err := startRecordTransport(raw, config, false)
	if err != nil {
		return nil, err
	}
	return &RecordClient{transport: transport}, nil
}

// Generation returns the client's current key generation.
func (c *RecordClient) Generation() uint64 {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.transport.epoch.current.number
}

func (c *RecordClient) Close() {
	_ = c.transport.conn.NetConn().Close()
	c.mu.Lock()
	defer c.mu.Unlock()
	c.transport.epoch.Close()
}

func (c *RecordClient) Exchange(payload []byte) ([]byte, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	t := c.transport
	out, err := t.exchange(payload)
	if err != nil {
		t.close()
	}
	return out, err
}

func (t *recordTransport) exchange(payload []byte) ([]byte, error) {
	if err := t.conn.SetDeadline(time.Now().Add(recordTransportTimeout)); err != nil {
		return nil, err
	}
	if err := t.write(recordRequest, payload); err != nil {
		return nil, err
	}
	generation := t.epoch.current.number
	kind, value, err := t.read(generation)
	if err != nil {
		return nil, err
	}
	if kind == recordRotate {
		next := generation + 1
		if len(value) != epochSize || binary.BigEndian.Uint64(value) != next {
			return nil, ErrRecordTransport
		}
		now := time.Now()
		if err := t.epoch.prepare(next, now); err != nil {
			return nil, err
		}
		if err := t.epoch.activate(next, now); err != nil {
			return nil, err
		}
		if err := t.write(recordConfirm, nil); err != nil {
			return nil, err
		}
		kind, value, err = t.read(next)
		if err != nil {
			return nil, err
		}
	}
	if kind != recordResponse {
		return nil, ErrRecordTransport
	}
	return value, nil
}

// ServeRecordTransport takes ownership of raw and serves one authenticated
// connection. rotateEvery optionally lowers the record threshold for testing.
// Configure config with ServerTLS, using the same registry.
func ServeRecordTransport(raw net.Conn, config *tls.Config, registry *DeviceRegistry, rotateEvery uint64, reply func([]byte) ([]byte, error)) error {
	if reply == nil {
		_ = raw.Close()
		return ErrTLSConfig
	}
	return ServeRecordTransportForDevice(raw, config, registry, rotateEvery, func(_ [sha256.Size]byte, payload []byte) ([]byte, error) {
		return reply(payload)
	})
}

// ServeRecordTransportForDevice supplies the verified device key fingerprint
// for each request so applications can apply device-specific authorization.
func ServeRecordTransportForDevice(raw net.Conn, config *tls.Config, registry *DeviceRegistry, rotateEvery uint64, reply func([sha256.Size]byte, []byte) ([]byte, error)) error {
	if registry == nil || reply == nil {
		_ = raw.Close()
		return ErrTLSConfig
	}
	t, err := startRecordTransport(raw, config, true)
	if err != nil {
		return err
	}
	defer t.close()
	untrack, err := registry.Track(t.conn)
	if err != nil {
		return err
	}
	defer func() {
		_ = t.conn.NetConn().Close()
		untrack()
	}()
	identity := PublicKeyPin(t.conn.ConnectionState().PeerCertificates[0])
	var requests uint64
	for {
		if err := t.conn.SetDeadline(time.Now().Add(recordTransportIdle)); err != nil {
			return err
		}
		kind, payload, err := t.read(t.epoch.current.number)
		if err != nil {
			return err
		}
		if kind != recordRequest {
			return ErrRecordTransport
		}
		now := time.Now()
		if err := t.conn.SetDeadline(now.Add(recordTransportTimeout)); err != nil {
			return err
		}
		requests++
		if t.epoch.rotationDue(now) || (rotateEvery > 0 && requests >= rotateEvery) {
			if err := t.rotate(now); err != nil {
				return err
			}
			requests = 0
		}
		output, err := reply(identity, payload)
		if err != nil {
			return err
		}
		if err := t.write(recordResponse, output); err != nil {
			return err
		}
	}
}

func (t *recordTransport) rotate(now time.Time) error {
	next := t.epoch.current.number + 1
	if err := t.epoch.prepare(next, now); err != nil {
		return err
	}
	if err := t.write(recordRotate, binary.BigEndian.AppendUint64(nil, next)); err != nil {
		return err
	}
	kind, value, err := t.read(next)
	if err != nil {
		return err
	}
	if kind != recordConfirm || len(value) != 0 {
		return ErrRecordTransport
	}
	return t.epoch.activate(next, time.Now())
}

func startRecordTransport(raw net.Conn, config *tls.Config, server bool) (*recordTransport, error) {
	if config == nil || config.MinVersion != tls.VersionTLS13 || config.MaxVersion != tls.VersionTLS13 ||
		len(config.CurvePreferences) != 1 || config.CurvePreferences[0] != tls.X25519MLKEM768 ||
		config.InsecureSkipVerify || config.VerifyConnection == nil || config.GetConfigForClient != nil ||
		(server && config.ClientAuth != tls.RequireAndVerifyClientCert) {
		_ = raw.Close()
		return nil, ErrTLSConfig
	}
	if err := raw.SetDeadline(time.Now().Add(recordTransportTimeout)); err != nil {
		_ = raw.Close()
		return nil, err
	}
	var conn *tls.Conn
	if server {
		conn = tls.Server(raw, config)
	} else {
		conn = tls.Client(raw, config)
	}
	if err := conn.Handshake(); err != nil {
		_ = raw.Close()
		return nil, err
	}
	epoch, err := epochSessionFromTLS(conn.ConnectionState(), server)
	if err != nil {
		_ = raw.Close()
		return nil, err
	}
	now := time.Now()
	if err := epoch.prepare(1, now); err != nil {
		epoch.Close()
		_ = raw.Close()
		return nil, err
	}
	if err := epoch.activate(1, now); err != nil {
		epoch.Close()
		_ = raw.Close()
		return nil, err
	}
	return &recordTransport{conn: conn, epoch: epoch}, nil
}

func (t *recordTransport) close() {
	_ = t.conn.NetConn().Close()
	t.epoch.Close()
}

func (t *recordTransport) write(kind byte, payload []byte) error {
	if len(payload) >= maxPayloadSize {
		return ErrRecordFormat
	}
	packet, err := t.epoch.seal(append([]byte{kind}, payload...), []byte(recordTransportAAD))
	if err != nil {
		return err
	}
	frame := append(binary.BigEndian.AppendUint32(nil, uint32(len(packet))), packet...)
	n, err := t.conn.Write(frame)
	if err == nil && n != len(frame) {
		return io.ErrShortWrite
	}
	return err
}

func (t *recordTransport) read(generation uint64) (byte, []byte, error) {
	var prefix [4]byte
	if _, err := io.ReadFull(t.conn, prefix[:]); err != nil {
		return 0, nil, err
	}
	size := binary.BigEndian.Uint32(prefix[:])
	if size < minTransportFrame || size > maxTransportFrame {
		return 0, nil, ErrRecordFormat
	}
	packet := make([]byte, size)
	if _, err := io.ReadFull(t.conn, packet); err != nil {
		return 0, nil, err
	}
	if binary.BigEndian.Uint64(packet) != generation {
		return 0, nil, ErrEpoch
	}
	message, err := t.epoch.open(packet, []byte(recordTransportAAD), time.Now())
	if err != nil {
		return 0, nil, err
	}
	if len(message) == 0 {
		return 0, nil, ErrRecordFormat
	}
	return message[0], message[1:], nil
}
