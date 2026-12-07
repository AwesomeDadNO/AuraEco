package home

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// fakeGoogle stands in for Google's token endpoint, the SDM API and Pub/Sub.
type fakeGoogle struct {
	mu       sync.Mutex
	commands []string
	pulled   bool
	acked    []string
}

func (f *fakeGoogle) handler(t *testing.T) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		f.mu.Lock()
		defer f.mu.Unlock()
		body, _ := io.ReadAll(r.Body)
		if r.URL.Path == "/token" {
			form, _ := url.ParseQuery(string(body))
			switch {
			case form.Get("grant_type") == "authorization_code" && form.Get("code") == "good-code":
				w.Write([]byte(`{"access_token":"at1","refresh_token":"rt1","expires_in":3600}`))
			case form.Get("grant_type") == "refresh_token" && form.Get("refresh_token") == "rt1":
				w.Write([]byte(`{"access_token":"at2","expires_in":3600}`))
			default:
				w.WriteHeader(http.StatusBadRequest)
				w.Write([]byte(`{"error":"invalid_grant","error_description":"Bad code"}`))
			}
			return
		}
		if a := r.Header.Get("Authorization"); a != "Bearer at1" && a != "Bearer at2" {
			w.WriteHeader(http.StatusUnauthorized)
			w.Write([]byte(`{"error":{"message":"unauthenticated"}}`))
			return
		}
		switch {
		case r.URL.Path == "/sdm/enterprises/proj1/devices":
			w.Write([]byte(`{"devices":[
				{"name":"enterprises/proj1/devices/DOOR1","type":"sdm.devices.types.DOORBELL",
				 "traits":{"sdm.devices.traits.Info":{"customName":"Front door"},"sdm.devices.traits.CameraLiveStream":{"supportedProtocols":["WEB_RTC"]}},
				 "parentRelations":[{"displayName":"Hall"}]},
				{"name":"enterprises/proj1/devices/THERM1","type":"sdm.devices.types.THERMOSTAT",
				 "traits":{"sdm.devices.traits.Temperature":{"ambientTemperatureCelsius":20.5},"sdm.devices.traits.ThermostatMode":{"mode":"HEAT"},
				 "sdm.devices.traits.ThermostatTemperatureSetpoint":{"heatCelsius":21}},"parentRelations":[{"displayName":"Living room"}]}]}`))
		case r.URL.Path == "/sdm/enterprises/proj1/devices/THERM1":
			w.Write([]byte(`{"name":"enterprises/proj1/devices/THERM1","type":"sdm.devices.types.THERMOSTAT","traits":{"sdm.devices.traits.ThermostatMode":{"mode":"HEAT"}}}`))
		case strings.HasSuffix(r.URL.Path, ":executeCommand"):
			f.commands = append(f.commands, r.URL.Path+" "+string(body))
			if strings.Contains(string(body), "GenerateWebRtcStream") {
				w.Write([]byte(`{"results":{"answerSdp":"v=0 answer","mediaSessionId":"sess1","expiresAt":"2026-11-29T12:05:00Z"}}`))
				return
			}
			if strings.Contains(string(body), "GenerateRtspStream") {
				w.Write([]byte(`{"results":{"streamUrls":{"rtspUrl":"rtsps://some.nest.url/live"},"streamExtensionToken":"rtsp-sess1","expiresAt":"2026-11-29T12:05:00Z"}}`))
				return
			}
			w.Write([]byte(`{}`))
		case r.URL.Path == "/pubsub/projects/gcp-home/subscriptions/nest-events:pull":
			if !strings.Contains(string(body), `"returnImmediately":true`) {
				t.Errorf("pull body missing returnImmediately: %s", string(body))
			}
			if f.pulled {
				w.Write([]byte(`{}`))
				return
			}
			f.pulled = true
			ev := `{"eventId":"e1","timestamp":"2026-11-29T12:00:00Z","resourceUpdate":{"name":"enterprises/proj1/devices/DOOR1",` +
				`"events":{"sdm.devices.events.DoorbellChime.Chime":{"eventSessionId":"s1","eventId":"EVT1"}}}}`
			out, _ := json.Marshal(map[string]any{"receivedMessages": []any{map[string]any{"ackId": "ack1",
				"message": map[string]any{"data": base64.StdEncoding.EncodeToString([]byte(ev))}}}})
			w.Write(out)
		case r.URL.Path == "/pubsub/projects/gcp-home/subscriptions/nest-events:acknowledge":
			f.acked = append(f.acked, string(body))
			w.Write([]byte(`{}`))
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	})
}

func newNestService(t *testing.T) (*Service, *fakeGoogle) {
	t.Helper()
	fake := &fakeGoogle{}
	srv := httptest.NewServer(fake.handler(t))
	t.Cleanup(srv.Close)
	old := []string{NestTokenURL, NestAPIURL, PubSubAPIURL}
	NestTokenURL, NestAPIURL, PubSubAPIURL = srv.URL+"/token", srv.URL+"/sdm", srv.URL+"/pubsub"
	t.Cleanup(func() { NestTokenURL, NestAPIURL, PubSubAPIURL = old[0], old[1], old[2] })
	store, err := config.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	store.Update(func(c *config.Config) error {
		c.SmartHome.Nest = config.NestConfig{ProjectID: "proj1", ClientID: "cid", ClientSecret: "secret",
			Subscription: "projects/gcp-home/subscriptions/nest-events"}
		return nil
	})
	return New(store), fake
}

func TestNestLinkAndDevices(t *testing.T) {
	s, _ := newNestService(t)
	ctx := context.Background()
	link, err := NestAuthLink(s.settings().Nest, "http://localhost:8989/api/v1/home/nest/callback", "st1")
	if err != nil || !strings.Contains(link, "/proj1/auth?") || !strings.Contains(link, "sdm.service") || !strings.Contains(link, "state=st1") {
		t.Fatalf("link %s %v", link, err)
	}
	if _, err := s.NestExchange(ctx, s.settings().Nest, "bad", "x"); err == nil {
		t.Fatal("bad code accepted")
	}
	refresh, err := s.NestExchange(ctx, s.settings().Nest, "good-code", "x")
	if err != nil || refresh != "rt1" {
		t.Fatalf("exchange %s %v", refresh, err)
	}
	s.store.Update(func(c *config.Config) error { c.SmartHome.Nest.RefreshToken = refresh; return nil })

	snap := s.Snapshot(ctx)
	if !snap.Nest.Connected || snap.Nest.Error != "" || len(snap.Devices) != 2 {
		t.Fatalf("nest %+v devices %d", snap.Nest, len(snap.Devices))
	}
	for _, d := range snap.Devices {
		switch d.ID {
		case "nest:DOOR1":
			if d.Kind != "doorbell" || d.Name != "Front door" || !d.Live || d.Room != "Hall" {
				t.Fatalf("doorbell %+v", d)
			}
		case "nest:THERM1":
			if d.Kind != "climate" || d.Value == nil || *d.Value != 20.5 || d.Target == nil || *d.Target != 21 {
				t.Fatalf("thermostat %+v", d)
			}
		}
	}
}

func TestNestCommandsAndEvents(t *testing.T) {
	s, fake := newNestService(t)
	s.store.Update(func(c *config.Config) error { c.SmartHome.Nest.RefreshToken = "rt1"; return nil })
	ctx := context.Background()
	s.Snapshot(ctx) // learns device names for events

	t21 := 21.5
	if err := s.Do(ctx, Action{EntityID: "nest:THERM1", Action: "temperature", Value: &t21}); err != nil {
		t.Fatal(err)
	}
	if err := s.Do(ctx, Action{EntityID: "nest:DOOR1", Action: "toggle"}); err == nil {
		t.Fatal("doorbell toggle accepted")
	}
	st, err := s.NestStartStream(ctx, "nest:DOOR1", "v=0 offer")
	if err != nil || st.Answer != "v=0 answer" || st.SessionID != "sess1" {
		t.Fatalf("stream %+v %v", st, err)
	}
	rtspStream, err := s.NestStartStream(ctx, "nest:DOOR1", "")
	if err != nil || rtspStream.RTSPURL != "rtsps://some.nest.url/live" || rtspStream.SessionID != "rtsp-sess1" {
		t.Fatalf("rtsp stream %+v %v", rtspStream, err)
	}

	got := make(chan HomeEvent, 1)
	runCtx, cancel := context.WithCancel(ctx)
	defer cancel()
	go s.RunNestEvents(runCtx, func(e HomeEvent) { got <- e })
	select {
	case e := <-got:
		if e.Device != "nest:DOOR1" || e.Kind != "chime" || e.DeviceName != "Front door" || e.EventID != "EVT1" {
			t.Fatalf("event %+v", e)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("no doorbell event")
	}
	time.Sleep(100 * time.Millisecond)
	fake.mu.Lock()
	defer fake.mu.Unlock()
	if len(fake.acked) != 1 || !strings.Contains(fake.acked[0], "ack1") {
		t.Fatalf("acks %v", fake.acked)
	}
	if len(fake.commands) != 3 || !strings.Contains(fake.commands[0], "SetHeat") || !strings.Contains(fake.commands[0], "21.5") {
		t.Fatalf("commands %v", fake.commands)
	}
	snap := s.Snapshot(ctx)
	if len(snap.Events) != 1 || !snap.Nest.Events {
		t.Fatalf("events %+v nest %+v", snap.Events, snap.Nest)
	}
	for _, d := range snap.Devices {
		if d.ID == "nest:DOOR1" && (d.LastEvent == nil || d.LastEvent.Kind != "chime") {
			t.Fatalf("doorbell last event %+v", d.LastEvent)
		}
	}
}

func TestValidNestSettings(t *testing.T) {
	if ValidNestSettings("abc-123", "projects/my-home-1/subscriptions/nest-events") != nil {
		t.Fatal("valid settings refused")
	}
	for _, bad := range [][2]string{{"a/b", ""}, {"", "projects/x/subscriptions/y"}, {"", "https://evil/x"}} {
		if ValidNestSettings(bad[0], bad[1]) == nil {
			t.Fatalf("accepted %v", bad)
		}
	}
}
