package home

import (
	"context"
	"crypto/tls"
	"encoding/binary"
	"encoding/json"
	"html"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

func mediaService(t *testing.T) (*Service, *config.Store) {
	t.Helper()
	store, err := config.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	return New(store), store
}

func TestSonos(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	var mu sync.Mutex
	var calls []string
	groups := `<ZoneGroupState><ZoneGroups>` +
		`<ZoneGroup Coordinator="RINCON_000E58A0B1C201400"><ZoneGroupMember UUID="RINCON_000E58A0B1C201400" Location="http://127.0.0.1:1400/xml/device_description.xml" ZoneName="Stue"/>` +
		`<ZoneGroupMember UUID="RINCON_000E58A0B1C301400" Location="http://127.0.0.1:1400/x" ZoneName="Kjøkken"/>` +
		`<ZoneGroupMember UUID="RINCON_000E58A0B1C401400" Location="http://127.0.0.1:1400/x" ZoneName="Stue" Invisible="1"/></ZoneGroup>` +
		`</ZoneGroups></ZoneGroupState>`
	meta := `<DIDL-Lite><item><dc:title>Take On Me</dc:title><dc:creator>a-ha</dc:creator></item></DIDL-Lite>`
	srv := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		action := r.Header.Get("SOAPACTION")
		action = strings.Trim(action[strings.Index(action, "#")+1:], `"`)
		body, _ := io.ReadAll(r.Body)
		var out string
		switch action {
		case "GetZoneGroupState":
			out = "<ZoneGroupState>" + html.EscapeString(groups) + "</ZoneGroupState>"
		case "GetTransportInfo":
			out = "<CurrentTransportState>PLAYING</CurrentTransportState>"
		case "GetPositionInfo":
			out = "<TrackMetaData>" + html.EscapeString(meta) + "</TrackMetaData>"
		case "GetVolume":
			out = "<CurrentVolume>23</CurrentVolume>"
		default:
			mu.Lock()
			calls = append(calls, action+" "+string(body))
			mu.Unlock()
		}
		_, _ = w.Write([]byte("<s:Envelope><s:Body>" + out + "</s:Body></s:Envelope>"))
	}))
	srv.Listener = ln
	srv.Start()
	defer srv.Close()
	sonosPortForTest = ln.Addr().(*net.TCPAddr).Port
	defer func() { sonosPortForTest = 1400 }()

	s, store := mediaService(t)
	ctx := context.Background()
	if n, err := s.AddSonos(ctx, "127.0.0.1"); err != nil || n != 1 {
		t.Fatalf("add: %d %v", n, err)
	}
	if _, err := s.AddSonos(ctx, "not-an-ip"); err == nil {
		t.Fatal("bad ip accepted")
	}
	var snap Snapshot
	s.sonosPart(ctx, store.Get().SmartHome.Sonos, &snap)
	if !snap.Sonos.Connected || len(snap.Devices) != 1 {
		t.Fatalf("snapshot: %+v", snap)
	}
	d := snap.Devices[0]
	if d.Name != "Stue + 1" || !d.On || d.Media.Title != "Take On Me" || d.Media.Artist != "a-ha" || *d.Media.Volume != 23 {
		t.Fatalf("device: %+v media %+v", d, d.Media)
	}
	v := 140.0
	for _, a := range []Action{{EntityID: d.ID, Action: "toggle"}, {EntityID: d.ID, Action: "next"}, {EntityID: d.ID, Action: "volume", Value: &v}} {
		if err := s.Do(ctx, a); err != nil {
			t.Fatalf("%s: %v", a.Action, err)
		}
	}
	if err := s.Do(ctx, Action{EntityID: "sonos:RINCON_FFFFFFFFFFFF01400", Action: "on"}); err == nil {
		t.Fatal("unknown group accepted")
	}
	mu.Lock()
	got := strings.Join(calls, "|")
	mu.Unlock()
	if !strings.Contains(got, "Pause ") || !strings.Contains(got, "Next ") || !strings.Contains(got, "<DesiredVolume>100</DesiredVolume>") {
		t.Fatalf("calls: %s", got)
	}
	if err := s.ForgetSonos(); err != nil || len(store.Get().SmartHome.Sonos) != 0 {
		t.Fatal("forget")
	}
}

// fakeCast answers the receiver and media namespaces like a Chromecast playing a video.
func fakeCast(t *testing.T) func() string {
	t.Helper()
	pre := httptest.NewUnstartedServer(http.NotFoundHandler())
	pre.StartTLS()
	cfg := pre.TLS.Clone()
	pre.Close()
	cfg.NextProtos = nil
	ln, err := tls.Listen("tcp", "127.0.0.1:0", cfg)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { ln.Close() })
	castPortForTest = ln.Addr().(*net.TCPAddr).Port
	t.Cleanup(func() { castPortForTest = 8009 })
	var mu sync.Mutex
	var got []string
	go func() {
		for {
			conn, err := ln.Accept()
			if err != nil {
				return
			}
			go func(conn net.Conn) {
				defer conn.Close()
				for {
					var size [4]byte
					if _, err := io.ReadFull(conn, size[:]); err != nil {
						return
					}
					buf := make([]byte, binary.BigEndian.Uint32(size[:]))
					if _, err := io.ReadFull(conn, buf); err != nil {
						return
					}
					ns, payload, err := castDecode(buf)
					if err != nil {
						return
					}
					var m map[string]any
					_ = json.Unmarshal([]byte(payload), &m)
					reply := func(v map[string]any) {
						v["requestId"] = m["requestId"]
						b, _ := json.Marshal(v)
						_, _ = conn.Write(castEncode("receiver-0", "sender-0", ns, string(b)))
					}
					switch {
					case ns == nsReceiver && m["type"] == "GET_STATUS":
						reply(map[string]any{"type": "RECEIVER_STATUS", "status": map[string]any{
							"volume":       map[string]any{"level": 0.4},
							"applications": []any{map[string]any{"displayName": "YouTube", "transportId": "web-5", "sessionId": "abc", "statusText": "YouTube"}}}})
					case ns == nsMedia && m["type"] == "GET_STATUS":
						reply(map[string]any{"type": "MEDIA_STATUS", "status": []any{map[string]any{"mediaSessionId": 7, "playerState": "PAUSED",
							"media": map[string]any{"metadata": map[string]any{"title": "Nordlys"}}}}})
					case m["type"] != "CONNECT":
						mu.Lock()
						got = append(got, ns[strings.LastIndex(ns, ".")+1:]+" "+payload)
						mu.Unlock()
					}
				}
			}(conn)
		}
	}()
	return func() string {
		mu.Lock()
		defer mu.Unlock()
		return strings.Join(got, "|")
	}
}

func TestCast(t *testing.T) {
	calls := fakeCast(t)
	s, store := mediaService(t)
	id := "0123456789abcdef0123456789abcdef"
	if _, err := store.Update(func(c *config.Config) error {
		c.SmartHome.Cast = []config.CastDevice{{ID: id, Name: "Stue-TV", IP: "127.0.0.1"}}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	ctx := context.Background()
	var snap Snapshot
	s.castPart(ctx, store.Get().SmartHome.Cast, &snap)
	if len(snap.Devices) != 1 {
		t.Fatalf("snapshot: %+v", snap)
	}
	d := snap.Devices[0]
	if !d.Available || d.State != "paused" || d.Media.Title != "Nordlys" || d.Media.Artist != "YouTube" || *d.Media.Volume != 40 {
		t.Fatalf("device: %+v media %+v", d, d.Media)
	}
	v := 55.0
	for _, a := range []Action{{EntityID: d.ID, Action: "toggle"}, {EntityID: d.ID, Action: "volume", Value: &v}, {EntityID: d.ID, Action: "stop"}} {
		if err := s.Do(ctx, a); err != nil {
			t.Fatalf("%s: %v", a.Action, err)
		}
	}
	if err := s.Do(ctx, Action{EntityID: "cast:../x", Action: "on"}); err == nil {
		t.Fatal("bad id accepted")
	}
	// The commands are sent without waiting for an answer; give the fake a moment to read them.
	for i := 0; i < 100 && strings.Count(calls(), "|") < 2; i++ {
		time.Sleep(20 * time.Millisecond)
	}
	got := calls()
	if !strings.Contains(got, `"type":"PLAY"`) || !strings.Contains(got, `"level":0.55`) || !strings.Contains(got, `"type":"STOP"`) {
		t.Fatalf("calls: %s", got)
	}
}
