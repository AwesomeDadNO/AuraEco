package home

// A small MQTT 3.1.1 client: connect (with user name and password, plain or TLS), subscribe and publish at
// QoS 0, keep-alive pings. Enough for zigbee2mqtt and Z-Wave JS UI, without an extra dependency.

import (
	"bufio"
	"context"
	"crypto/rand"
	"crypto/tls"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net"
	"net/url"
	"sync"
	"time"
)

type mqttMessage struct {
	Topic   string
	Payload []byte
}

type mqttClient struct {
	conn   net.Conn
	r      *bufio.Reader
	wmu    sync.Mutex
	nextID uint16
}

func mqttString(s string) []byte { return append([]byte{byte(len(s) >> 8), byte(len(s))}, s...) }

func mqttPacket(kind byte, body []byte) []byte {
	out := []byte{kind}
	n := len(body)
	for {
		b := byte(n % 128)
		n /= 128
		if n > 0 {
			b |= 0x80
		}
		out = append(out, b)
		if n == 0 {
			break
		}
	}
	return append(out, body...)
}

func (c *mqttClient) write(p []byte) error {
	c.wmu.Lock()
	defer c.wmu.Unlock()
	_ = c.conn.SetWriteDeadline(time.Now().Add(10 * time.Second))
	_, err := c.conn.Write(p)
	return err
}

// readPacket returns one packet's first byte and body.
func (c *mqttClient) readPacket() (byte, []byte, error) {
	kind, err := c.r.ReadByte()
	if err != nil {
		return 0, nil, err
	}
	n, mult := 0, 1
	for i := 0; i < 4; i++ {
		b, err := c.r.ReadByte()
		if err != nil {
			return 0, nil, err
		}
		n += int(b&0x7f) * mult
		if b&0x80 == 0 {
			break
		}
		mult *= 128
	}
	if n > 4<<20 {
		return 0, nil, errors.New("MQTT message too large")
	}
	body := make([]byte, n)
	if _, err := io.ReadFull(c.r, body); err != nil {
		return 0, nil, err
	}
	return kind, body, nil
}

// mqttDial connects to broker ("mqtt://host:1883" or "mqtts://host:8883"; a bare host means mqtt://host:1883).
func mqttDial(ctx context.Context, broker, user, password string) (*mqttClient, error) {
	if broker == "" {
		return nil, errors.New("no MQTT broker set")
	}
	u, err := url.Parse(broker)
	if err != nil || u.Host == "" {
		u, err = url.Parse("mqtt://" + broker)
		if err != nil {
			return nil, errors.New("enter the broker as mqtt://host:1883")
		}
	}
	host := u.Host
	if u.Port() == "" {
		host = net.JoinHostPort(u.Hostname(), map[bool]string{true: "8883", false: "1883"}[u.Scheme == "mqtts"])
	}
	var d net.Dialer
	var conn net.Conn
	if u.Scheme == "mqtts" {
		conn, err = (&tls.Dialer{NetDialer: &d, Config: &tls.Config{ServerName: u.Hostname(), MinVersion: tls.VersionTLS12}}).DialContext(ctx, "tcp", host)
	} else {
		conn, err = d.DialContext(ctx, "tcp", host)
	}
	if err != nil {
		return nil, fmt.Errorf("the MQTT broker at %s does not answer", host)
	}
	c := &mqttClient{conn: conn, r: bufio.NewReader(conn), nextID: 1}
	idb := make([]byte, 4)
	_, _ = rand.Read(idb)
	flags := byte(0x02) // clean session
	payload := mqttString("auracore-" + hex.EncodeToString(idb))
	if user != "" {
		flags |= 0x80
		payload = append(payload, mqttString(user)...)
		if password != "" {
			flags |= 0x40
			payload = append(payload, mqttString(password)...)
		}
	}
	body := append(append(mqttString("MQTT"), 4, flags, 0, 60), payload...)
	if err := c.write(mqttPacket(0x10, body)); err != nil {
		conn.Close()
		return nil, err
	}
	_ = conn.SetReadDeadline(time.Now().Add(10 * time.Second))
	kind, ack, err := c.readPacket()
	if err != nil || kind != 0x20 || len(ack) < 2 {
		conn.Close()
		return nil, errors.New("the MQTT broker did not accept the connection")
	}
	switch ack[1] {
	case 0:
	case 4, 5:
		conn.Close()
		return nil, errors.New("the MQTT broker did not accept the user name or password")
	default:
		conn.Close()
		return nil, fmt.Errorf("the MQTT broker refused the connection (code %d)", ack[1])
	}
	_ = conn.SetReadDeadline(time.Time{})
	return c, nil
}

func (c *mqttClient) subscribe(topics ...string) error {
	c.wmu.Lock()
	id := c.nextID
	c.nextID++
	c.wmu.Unlock()
	body := []byte{byte(id >> 8), byte(id)}
	for _, t := range topics {
		body = append(append(body, mqttString(t)...), 0)
	}
	return c.write(mqttPacket(0x82, body))
}

func (c *mqttClient) publish(topic string, payload []byte) error {
	return c.write(mqttPacket(0x30, append(mqttString(topic), payload...)))
}

// run reads messages until the connection ends, and pings so the broker keeps it open.
func (c *mqttClient) run(ctx context.Context, onMessage func(mqttMessage)) error {
	done := make(chan struct{})
	defer close(done)
	go func() {
		t := time.NewTicker(30 * time.Second)
		defer t.Stop()
		for {
			select {
			case <-done:
				return
			case <-ctx.Done():
				c.conn.Close()
				return
			case <-t.C:
				if c.write([]byte{0xC0, 0}) != nil {
					return
				}
			}
		}
	}()
	for {
		_ = c.conn.SetReadDeadline(time.Now().Add(90 * time.Second))
		kind, body, err := c.readPacket()
		if err != nil {
			return err
		}
		if kind&0xF0 != 0x30 || len(body) < 2 {
			continue // SUBACK, PINGRESP …
		}
		n := int(body[0])<<8 | int(body[1])
		if len(body) < 2+n {
			continue
		}
		rest := body[2+n:]
		if qos := (kind >> 1) & 3; qos > 0 && len(rest) >= 2 {
			id := rest[:2]
			rest = rest[2:]
			if qos == 1 {
				_ = c.write(mqttPacket(0x40, id)) // PUBACK
			}
		}
		onMessage(mqttMessage{Topic: string(body[2 : 2+n]), Payload: rest})
	}
}

func (c *mqttClient) close() { c.conn.Close() }
