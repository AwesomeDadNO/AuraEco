package home

// Chromecast and Google TV devices through the Cast protocol on the home network (no cloud). AuraCore finds
// them with mDNS (_googlecast._tcp) and talks Cast v2 to port 8009: length-prefixed protobuf CastMessages
// with JSON payloads. It shows the running app and what plays, the volume, and pauses, plays or stops.

import (
	"context"
	"crypto/tls"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"net"
	"regexp"
	"strconv"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"golang.org/x/net/dns/dnsmessage"
)

const castPrefix = "cast:"

var (
	castID = regexp.MustCompile(`^[0-9a-f]{32}$`)
	// castPortForTest lets tests use a local TLS server.
	castPortForTest = 8009
)

const (
	nsConnection = "urn:x-cast:com.google.cast.tp.connection"
	nsReceiver   = "urn:x-cast:com.google.cast.receiver"
	nsMedia      = "urn:x-cast:com.google.cast.media"
)

// CastStatus is the Chromecast part of the snapshot, for the dashboard.
type CastStatus struct {
	Devices int `json:"devices"`
}

// ---- protobuf CastMessage (fields 1–6) -----------------------------------------------------------------

func pbVarint(b []byte, v uint64) []byte { return binary.AppendUvarint(b, v) }
func pbString(b []byte, field int, s string) []byte {
	b = pbVarint(b, uint64(field<<3|2))
	b = pbVarint(b, uint64(len(s)))
	return append(b, s...)
}

func castEncode(src, dst, ns, payload string) []byte {
	m := pbVarint(nil, 1<<3) // protocol_version = CASTV2_1_0
	m = pbVarint(m, 0)
	m = pbString(m, 2, src)
	m = pbString(m, 3, dst)
	m = pbString(m, 4, ns)
	m = pbVarint(m, 5<<3) // payload_type = STRING
	m = pbVarint(m, 0)
	m = pbString(m, 6, payload)
	frame := binary.BigEndian.AppendUint32(nil, uint32(len(m)))
	return append(frame, m...)
}

// castDecode returns namespace and payload of a CastMessage.
func castDecode(m []byte) (ns, payload string, err error) {
	for len(m) > 0 {
		key, n := binary.Uvarint(m)
		if n <= 0 {
			return "", "", errors.New("bad cast message")
		}
		m = m[n:]
		field, wire := key>>3, key&7
		switch wire {
		case 0:
			_, n = binary.Uvarint(m)
			if n <= 0 {
				return "", "", errors.New("bad cast message")
			}
			m = m[n:]
		case 2:
			l, n := binary.Uvarint(m)
			if n <= 0 || int(l) > len(m)-n {
				return "", "", errors.New("bad cast message")
			}
			v := string(m[n : n+int(l)])
			m = m[n+int(l):]
			switch field {
			case 4:
				ns = v
			case 6:
				payload = v
			}
		default:
			return "", "", errors.New("bad cast message")
		}
	}
	return ns, payload, nil
}

type castConn struct {
	conn  net.Conn
	reqID int
}

func castDial(ctx context.Context, ip string) (*castConn, error) {
	d := tls.Dialer{NetDialer: &net.Dialer{Timeout: 4 * time.Second},
		// Cast devices use certificates from Google's device CA, which is not in the system store; the
		// connection stays on the home network.
		Config: &tls.Config{InsecureSkipVerify: true}}
	conn, err := d.DialContext(ctx, "tcp", net.JoinHostPort(ip, strconv.Itoa(castPortForTest)))
	if err != nil {
		return nil, fmt.Errorf("the Cast device at %s does not answer", ip)
	}
	_ = conn.SetDeadline(time.Now().Add(8 * time.Second))
	c := &castConn{conn: conn}
	if err := c.send("receiver-0", nsConnection, map[string]any{"type": "CONNECT"}); err != nil {
		conn.Close()
		return nil, err
	}
	return c, nil
}

func (c *castConn) send(dst, ns string, msg map[string]any) error {
	if _, ok := msg["requestId"]; !ok && ns != nsConnection {
		c.reqID++
		msg["requestId"] = c.reqID
	}
	b, _ := json.Marshal(msg)
	_, err := c.conn.Write(castEncode("sender-0", dst, ns, string(b)))
	return err
}

// await reads until a message of the wanted type arrives on ns.
func (c *castConn) await(ns, want string) (map[string]any, error) {
	for {
		var size [4]byte
		if _, err := io.ReadFull(c.conn, size[:]); err != nil {
			return nil, err
		}
		n := binary.BigEndian.Uint32(size[:])
		if n > 1<<20 {
			return nil, errors.New("cast message too large")
		}
		buf := make([]byte, n)
		if _, err := io.ReadFull(c.conn, buf); err != nil {
			return nil, err
		}
		gotNS, payload, err := castDecode(buf)
		if err != nil || gotNS != ns {
			continue
		}
		var m map[string]any
		if json.Unmarshal([]byte(payload), &m) == nil && m["type"] == want {
			return m, nil
		}
	}
}

func (c *castConn) close() { c.conn.Close() }

type castState struct {
	app, transport, session, title, artist, player string
	mediaSession                                   float64
	volume                                         *float64
}

func castStatus(ctx context.Context, ip string) (*castConn, castState, error) {
	var st castState
	c, err := castDial(ctx, ip)
	if err != nil {
		return nil, st, err
	}
	if err := c.send("receiver-0", nsReceiver, map[string]any{"type": "GET_STATUS"}); err != nil {
		c.close()
		return nil, st, err
	}
	m, err := c.await(nsReceiver, "RECEIVER_STATUS")
	if err != nil {
		c.close()
		return nil, st, errors.New("the Cast device did not answer")
	}
	status, _ := m["status"].(map[string]any)
	if vol, ok := status["volume"].(map[string]any); ok {
		if l, ok := vol["level"].(float64); ok {
			st.volume = &l
		}
	}
	if apps, ok := status["applications"].([]any); ok && len(apps) > 0 {
		app, _ := apps[0].(map[string]any)
		if idle, _ := app["isIdleScreen"].(bool); !idle {
			st.app, _ = app["displayName"].(string)
			st.transport, _ = app["transportId"].(string)
			st.session, _ = app["sessionId"].(string)
			st.title, _ = app["statusText"].(string)
		}
	}
	if st.transport != "" {
		_ = c.send(st.transport, nsConnection, map[string]any{"type": "CONNECT"})
		_ = c.send(st.transport, nsMedia, map[string]any{"type": "GET_STATUS"})
		if mm, err := c.await(nsMedia, "MEDIA_STATUS"); err == nil {
			if list, ok := mm["status"].([]any); ok && len(list) > 0 {
				ms, _ := list[0].(map[string]any)
				st.mediaSession, _ = ms["mediaSessionId"].(float64)
				st.player, _ = ms["playerState"].(string)
				if media, ok := ms["media"].(map[string]any); ok {
					if meta, ok := media["metadata"].(map[string]any); ok {
						if t, ok := meta["title"].(string); ok && t != "" {
							st.title = t
						}
						st.artist, _ = meta["artist"].(string)
						if st.artist == "" {
							st.artist, _ = meta["seriesTitle"].(string)
						}
					}
				}
			}
		}
	}
	return c, st, nil
}

// DiscoverCast asks for _googlecast._tcp on mDNS and saves what answers (name and address per device).
func (s *Service) DiscoverCast(ctx context.Context) (int, error) {
	conn, err := net.ListenPacket("udp4", ":0")
	if err != nil {
		return 0, err
	}
	defer conn.Close()
	name := dnsmessage.MustNewName("_googlecast._tcp.local.")
	msg := dnsmessage.Message{Questions: []dnsmessage.Question{{Name: name, Type: dnsmessage.TypePTR, Class: dnsmessage.ClassINET}}}
	q, err := msg.Pack()
	if err != nil {
		return 0, err
	}
	to := &net.UDPAddr{IP: net.IPv4(224, 0, 0, 251), Port: 5353}
	for i := 0; i < 2; i++ {
		_, _ = conn.WriteTo(q, to)
	}
	_ = conn.SetDeadline(time.Now().Add(3 * time.Second))
	found := map[string]config.CastDevice{}
	buf := make([]byte, 9000)
	for {
		n, from, err := conn.ReadFrom(buf)
		if err != nil {
			break
		}
		var m dnsmessage.Message
		if m.Unpack(buf[:n]) != nil {
			continue
		}
		dev := config.CastDevice{}
		if ua, ok := from.(*net.UDPAddr); ok {
			dev.IP = ua.IP.String()
		}
		for _, rr := range append(m.Answers, m.Additionals...) {
			switch body := rr.Body.(type) {
			case *dnsmessage.TXTResource:
				for _, kv := range body.TXT {
					k, v, _ := strings.Cut(kv, "=")
					switch k {
					case "id":
						dev.ID = strings.ToLower(v)
					case "fn":
						dev.Name = v
					case "md":
						dev.Model = v
					}
				}
			case *dnsmessage.AResource:
				dev.IP = net.IP(body.A[:]).String()
			}
		}
		if castID.MatchString(dev.ID) && dev.IP != "" {
			found[dev.ID] = dev
		}
	}
	if len(found) == 0 {
		return 0, errors.New("no Chromecast or Google TV answered on this network")
	}
	_, err = s.store.Update(func(c *config.Config) error {
		list := []config.CastDevice{}
		for _, d := range found {
			list = append(list, d)
		}
		c.SmartHome.Cast = list
		return nil
	})
	return len(found), err
}

func (s *Service) castPart(ctx context.Context, list []config.CastDevice, snap *Snapshot) {
	snap.Cast.Devices = len(list)
	type result struct {
		st  castState
		err error
	}
	results := make([]result, len(list))
	done := make(chan int, len(list))
	for i, d := range list {
		go func(i int, d config.CastDevice) {
			c, st, err := castStatus(ctx, d.IP)
			if c != nil {
				c.close()
			}
			results[i] = result{st, err}
			done <- i
		}(i, d)
	}
	for range list {
		<-done
	}
	for i, d := range list {
		r := results[i]
		dev := Device{ID: castPrefix + d.ID, Name: d.Name, Kind: "media", Available: r.err == nil, State: "idle", Media: &MediaInfo{}}
		if r.err == nil {
			dev.Media.Title, dev.Media.Artist = r.st.title, r.st.artist
			if r.st.app != "" && dev.Media.Artist == "" {
				dev.Media.Artist = r.st.app
			}
			if r.st.volume != nil {
				v := int(math.Round(*r.st.volume * 100))
				dev.Media.Volume = &v
			}
			switch r.st.player {
			case "PLAYING", "BUFFERING":
				dev.On, dev.State = true, "playing"
			case "PAUSED":
				dev.State = "paused"
			}
		}
		snap.Devices = append(snap.Devices, dev)
	}
}

func (s *Service) castDo(ctx context.Context, a Action) error {
	id := strings.TrimPrefix(a.EntityID, castPrefix)
	if !castID.MatchString(id) {
		return ErrBadArgs
	}
	var dev *config.CastDevice
	for _, d := range s.settings().Cast {
		if d.ID == id {
			d := d
			dev = &d
		}
	}
	if dev == nil {
		return ErrBadArgs
	}
	c, st, err := castStatus(ctx, dev.IP)
	if err != nil {
		return err
	}
	defer c.close()
	media := func(t string) error {
		if st.transport == "" || st.mediaSession == 0 {
			return errors.New("nothing is playing")
		}
		return c.send(st.transport, nsMedia, map[string]any{"type": t, "mediaSessionId": st.mediaSession})
	}
	switch a.Action {
	case "on":
		return media("PLAY")
	case "off":
		return media("PAUSE")
	case "toggle":
		if st.player == "PLAYING" || st.player == "BUFFERING" {
			return media("PAUSE")
		}
		return media("PLAY")
	case "stop":
		if st.session == "" {
			return nil
		}
		return c.send("receiver-0", nsReceiver, map[string]any{"type": "STOP", "sessionId": st.session})
	case "volume":
		if a.Value == nil {
			return ErrBadArgs
		}
		level := math.Max(0, math.Min(100, *a.Value)) / 100
		return c.send("receiver-0", nsReceiver, map[string]any{"type": "SET_VOLUME", "volume": map[string]any{"level": level}})
	}
	return ErrBadArgs
}

// ForgetCast removes the Cast devices from AuraCore.
func (s *Service) ForgetCast() error {
	_, err := s.store.Update(func(c *config.Config) error {
		c.SmartHome.Cast = nil
		return nil
	})
	return err
}
