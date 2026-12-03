package web

import (
	"bufio"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/aurasync"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/remote"
)

// connectServer is AuraCore with AuraSync and two paired devices: a TV and a phone allowed to control it.
func connectServer(t *testing.T) (s *Server, h http.Handler, tv, phone string) {
	t.Helper()
	s, _ = securityServer(t)
	s.remoteHub, s.home = remote.NewHub(), home.New(s.store)
	sync, err := aurasync.New(filepath.Join(t.TempDir(), "sync.db"), func() aurasync.Config { return aurasync.Config{Enabled: true} },
		func(token string) (aurasync.DeviceScope, bool) {
			dev, ok := s.devices.AuthenticateToken(token)
			return aurasync.DeviceScope{ID: dev.ID, Profiles: dev.GrantedSyncProfiles()}, ok
		})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { sync.Close() })
	s.AuraSync = sync
	pair := func(id, typ string) string {
		code, _ := s.devices.NewAdminCode()
		token, _, err := s.devices.ClaimCode(code.Code, id, id, typ)
		if err != nil {
			t.Fatal(err)
		}
		return token
	}
	tv, phone = pair("tv-1", "TV"), pair("phone-1", "PHONE")
	return s, s.Handler(), tv, phone
}

func connectCallT(t *testing.T, h http.Handler, token, op string, args map[string]any) connectResult {
	t.Helper()
	body, _ := json.Marshal(map[string]any{"op": op, "args": args})
	w := send(h, "POST", "/api/v1/connect/call", "192.168.1.20:5000", "192.168.1.2:8989", string(body), "Authorization", "Bearer "+token)
	if w.Code != http.StatusOK {
		t.Fatalf("%s: HTTP %d %s", op, w.Code, w.Body)
	}
	var r connectResult
	if err := json.Unmarshal(w.Body.Bytes(), &r); err != nil {
		t.Fatal(err)
	}
	return r
}

func TestConnectHelloAndCalls(t *testing.T) {
	s, h, tv, phone := connectServer(t)

	if w := send(h, "GET", "/api/v1/connect", "192.168.1.20:5000", "192.168.1.2:8989", ""); w.Code != http.StatusUnauthorized {
		t.Fatalf("hello without pairing: %d", w.Code)
	}
	w := send(h, "GET", "/api/v1/connect", "192.168.1.20:5000", "192.168.1.2:8989", "", "Authorization", "Bearer "+phone)
	var hello struct {
		Protocol    string         `json:"protocol"`
		Version     int            `json:"version"`
		Channels    map[string]int `json:"channels"`
		Permissions []string       `json:"permissions"`
		Ops         []string       `json:"ops"`
	}
	if err := json.Unmarshal(w.Body.Bytes(), &hello); err != nil || hello.Protocol != "auraconnect" || hello.Version != 1 {
		t.Fatalf("hello: %s", w.Body)
	}
	if hello.Channels["sync"] == 0 || !slices.Contains(hello.Ops, "sync.pull") || !slices.Contains(hello.Ops, "play.state") {
		t.Fatalf("hello lists: %+v", hello)
	}

	if r := connectCallT(t, h, phone, "nothing.here", nil); r.OK || r.Error != "UNKNOWN_OPERATION" {
		t.Fatalf("unknown op: %+v", r)
	}
	if r := connectCallT(t, h, phone, "backup.now", nil); r.OK || r.Error != "NOT_ALLOWED" {
		t.Fatalf("backup without maintenance rights: %+v", r)
	}
	if r := connectCallT(t, h, phone, "sync.progress.remove", nil); r.OK || r.Error != "BAD_REQUEST" {
		t.Fatalf("missing path argument: %+v", r)
	}

	// Sync through AuraConnect lands where the old sync routes read it, and back.
	push := connectCallT(t, h, phone, "sync.push", map[string]any{"events": []any{map[string]any{
		"eventId": "ev1", "deviceId": "phone-1", "entity": "watchlist", "entityId": "tmdb:movie:550", "action": "set",
		"updatedAt": time.Now().UnixMilli(), "payload": map[string]any{"value": true, "title": "Fight Club"}}}})
	if !push.OK {
		t.Fatalf("sync.push: %+v", push)
	}
	wl := connectCallT(t, h, tv, "sync.watchlist.get", nil)
	if !wl.OK || !strings.Contains(mustJSONString(wl.Data), "tmdb:movie:550") {
		t.Fatalf("watchlist on the other device: %+v", wl)
	}

	// Controlling the TV needs the right to.
	setRemote := func(on bool) {
		_, _ = s.store.Update(func(c *config.Config) error {
			for k, d := range c.Devices {
				if d.ID == "phone-1" {
					d.CanRemote = on
					c.Devices[k] = d
				}
			}
			return nil
		})
	}
	setRemote(false)
	if r := connectCallT(t, h, phone, "playback.pause", map[string]any{"device": "tv-1"}); r.OK || r.Error != "NOT_ALLOWED" {
		t.Fatalf("playback.pause without remote rights: %+v", r)
	}
	setRemote(true)
	if r := connectCallT(t, h, phone, "playback.pause", map[string]any{}); r.OK || r.Error != "BAD_REQUEST" {
		t.Fatalf("playback.pause without a device: %+v", r)
	}
	ch := s.remoteHub.Subscribe("tv-1") // the TV listening
	if r := connectCallT(t, h, phone, "playback.seek", map[string]any{"device": "tv-1", "position_ms": 5000}); !r.OK {
		t.Fatalf("playback.seek: %+v", r)
	}
	select {
	case msg := <-ch:
		p, ok := remotePush(msg)
		if !ok || p.Op != "playback.seek" || !strings.Contains(mustJSONString(p.Args), `"from":"phone-1"`) ||
			!strings.Contains(mustJSONString(p.Args), `"position_ms":5000`) {
			t.Fatalf("the TV got %+v", p)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("the TV got nothing")
	}
}

func mustJSONString(v any) string { b, _ := json.Marshal(v); return string(b) }

func TestConnectEventsCarryPlayState(t *testing.T) {
	_, h, tv, phone := connectServer(t)
	srv := httptest.NewServer(h)
	defer srv.Close()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	req, _ := http.NewRequestWithContext(ctx, "GET", srv.URL+"/api/v1/connect/events?channels=play", nil)
	req.Header.Set("Authorization", "Bearer "+phone)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	lines := bufio.NewScanner(resp.Body)
	next := func() string { // the next data line
		for lines.Scan() {
			if d, ok := strings.CutPrefix(lines.Text(), "data: "); ok {
				return d
			}
		}
		t.Fatalf("stream ended: %v", lines.Err())
		return ""
	}
	if hello := next(); !strings.Contains(hello, `"play"`) {
		t.Fatalf("stream hello: %s", hello)
	}
	// The TV reports what it plays, as an AuraConnect operation; the phone gets it as a push.
	body, _ := json.Marshal(map[string]any{"op": "play.state", "args": map[string]any{"title": "Dune", "is_playing": true, "position_ms": 1000}})
	r, _ := http.NewRequest("POST", srv.URL+"/api/v1/connect/call", strings.NewReader(string(body)))
	r.Header.Set("Authorization", "Bearer "+tv)
	if res, err := http.DefaultClient.Do(r); err != nil || res.StatusCode != 200 {
		t.Fatalf("play.state call: %v", err)
	}
	var push connectPush
	if err := json.Unmarshal([]byte(next()), &push); err != nil || push.Op != "play.state" ||
		!strings.Contains(mustJSONString(push.Args), `"Dune"`) || !strings.Contains(mustJSONString(push.Args), `"tv-1"`) {
		t.Fatalf("push: %+v %v", push, err)
	}
}
