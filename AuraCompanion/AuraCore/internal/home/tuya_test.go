package home

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// fakeTuya is Tuya's cloud API in miniature. It checks every request's signature the way Tuya does.
type fakeTuya struct {
	mu       sync.Mutex
	tokens   int
	expire   bool // answer the next business call with "token expired"
	commands map[string][]tuyaDP
	calls    []string
}

const (
	tuyaTestID     = "accessid123"
	tuyaTestSecret = "secret456"
)

func (f *fakeTuya) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	f.mu.Lock()
	defer f.mu.Unlock()
	body, _ := io.ReadAll(r.Body)
	pathQuery := r.URL.RequestURI()
	f.calls = append(f.calls, r.Method+" "+r.URL.Path)
	answer := func(result any) { _ = json.NewEncoder(w).Encode(map[string]any{"success": true, "result": result}) }
	fail := func(code int, msg string) {
		_ = json.NewEncoder(w).Encode(map[string]any{"success": false, "code": code, "msg": msg})
	}
	token := r.Header.Get("access_token")
	want := tuyaSign(tuyaTestID, tuyaTestSecret, token, r.Header.Get("t"), r.Header.Get("nonce"), r.Method, pathQuery, body)
	if r.Header.Get("client_id") != tuyaTestID || r.Header.Get("sign") != want || r.Header.Get("sign_method") != "HMAC-SHA256" {
		fail(1004, "sign invalid")
		return
	}
	if r.URL.Path == "/v1.0/token" {
		f.tokens++
		answer(map[string]any{"access_token": "tok" + string(rune('0'+f.tokens)), "expire_time": 7200})
		return
	}
	if f.expire {
		f.expire = false
		fail(1010, "token invalid")
		return
	}
	switch {
	case r.URL.Path == "/v1.0/iot-01/associated-users/devices":
		answer(map[string]any{"has_more": false, "devices": []map[string]any{
			{"id": "lamp000001", "name": "Taklampe", "category": "dj", "online": true, "owner_id": "home01",
				"status": []map[string]any{{"code": "switch_led", "value": true}, {"code": "bright_value_v2", "value": 505}}},
			{"id": "plug000002", "name": "Stikk", "category": "pc", "online": true, "owner_id": "home01",
				"status": []map[string]any{{"code": "switch_1", "value": true}, {"code": "switch_2", "value": false}, {"code": "countdown_1", "value": 0}}},
			{"id": "sens000003", "name": "Bad", "category": "wsdcg", "online": true, "owner_id": "home01",
				"status": []map[string]any{{"code": "va_temperature", "value": 215}, {"code": "va_humidity", "value": 48}}},
			{"id": "curt000004", "name": "Gardin", "category": "cl", "online": false,
				"status": []map[string]any{{"code": "control", "value": "close"}, {"code": "percent_state", "value": 0}}},
			{"id": "ther000005", "name": "Gulvvarme", "category": "wk", "online": true,
				"status": []map[string]any{{"code": "switch", "value": true}, {"code": "temp_set", "value": 220}, {"code": "temp_current", "value": 205}}},
			{"id": "door000006", "name": "Ytterdør", "category": "mcs", "online": true,
				"status": []map[string]any{{"code": "doorcontact_state", "value": true}}},
			{"id": "gate000007", "name": "Gateway", "category": "wg2", "online": true, "status": []map[string]any{}},
		}})
	case strings.HasSuffix(r.URL.Path, "/specification"):
		id := strings.Split(r.URL.Path, "/")[4]
		specs := map[string][]map[string]any{
			"lamp000001": {{"code": "bright_value_v2", "values": `{"min":10,"max":1000,"scale":0,"step":1}`}},
			"ther000005": {{"code": "temp_set", "values": `{"min":50,"max":350,"scale":1,"step":5}`}, {"code": "temp_current", "values": `{"min":0,"max":500,"scale":1}`}},
		}
		answer(map[string]any{"functions": specs[id], "status": []any{}})
	case r.URL.Path == "/v1.0/homes/home01/rooms":
		answer(map[string]any{"rooms": []map[string]any{{"room_id": 11, "name": "Stue"}, {"room_id": 12, "name": "Bad"}}})
	case r.URL.Path == "/v1.0/homes/home01/rooms/11/devices":
		answer([]map[string]any{{"id": "lamp000001"}, {"id": "plug000002"}})
	case r.URL.Path == "/v1.0/homes/home01/rooms/12/devices":
		answer([]map[string]any{{"id": "sens000003"}})
	case strings.HasSuffix(r.URL.Path, "/commands") && r.Method == http.MethodPost:
		id := strings.Split(r.URL.Path, "/")[4]
		var in struct {
			Commands []tuyaDP `json:"commands"`
		}
		_ = json.Unmarshal(body, &in)
		f.commands[id] = append(f.commands[id], in.Commands...)
		answer(true)
	default:
		fail(1108, "uri path invalid")
	}
}

func TestTuyaCloud(t *testing.T) {
	fake := &fakeTuya{commands: map[string][]tuyaDP{}}
	api := httptest.NewServer(fake)
	defer api.Close()
	tuyaBaseForTest = api.URL
	defer func() { tuyaBaseForTest = "" }()

	store, err := config.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	s := New(store)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()

	// A wrong secret is caught before anything is saved.
	if _, err := s.ConnectTuya(ctx, config.TuyaConfig{Region: "eu", AccessID: tuyaTestID, AccessSecret: "wrong"}); err == nil || !strings.Contains(err.Error(), "signature") {
		t.Fatalf("wrong secret: %v", err)
	}
	if store.Get().SmartHome.Tuya.AccessID != "" {
		t.Fatal("bad keys were saved")
	}
	n, err := s.ConnectTuya(ctx, config.TuyaConfig{Region: "eu", AccessID: tuyaTestID, AccessSecret: tuyaTestSecret})
	if err != nil || n != 7 {
		t.Fatalf("connect: %d %v", n, err)
	}

	snap := s.Snapshot(ctx)
	if !snap.Tuya.Connected || snap.Tuya.Error != "" {
		t.Fatalf("status: %+v", snap.Tuya)
	}
	by := map[string]Device{}
	for _, d := range snap.Devices {
		by[d.ID] = d
	}
	lamp := by["tuya:lamp000001"]
	if lamp.Kind != "light" || !lamp.On || !lamp.Dimmable || *lamp.Brightness != 50 || lamp.Room != "Stue" {
		t.Fatalf("lamp: %+v", lamp)
	}
	if g1, g2 := by["tuya:plug000002:switch_1"], by["tuya:plug000002:switch_2"]; !g1.On || g2.On || g1.Name != "Stikk 1" || g2.Room != "Stue" {
		t.Fatalf("power strip gangs: %+v %+v", g1, g2)
	}
	if temp, hum := by["tuya:sens000003:va_temperature"], by["tuya:sens000003:va_humidity"]; *temp.Value != 21.5 || temp.Unit != "°C" || *hum.Value != 48 || hum.Room != "Bad" {
		t.Fatalf("sensor: %+v %+v", temp, hum)
	}
	if c := by["tuya:curt000004"]; c.Kind != "cover" || c.On || c.Available {
		t.Fatalf("curtain: %+v", c)
	}
	if th := by["tuya:ther000005"]; th.Kind != "climate" || *th.Target != 22 || *th.Value != 20.5 {
		t.Fatalf("thermostat: %+v", th)
	}
	if door := by["tuya:door000006"]; door.DeviceClass != "door" || !door.On {
		t.Fatalf("door: %+v", door)
	}
	if _, ok := by["tuya:gate000007"]; ok {
		t.Fatal("a gateway without controls should not be listed")
	}

	// Commands, with the device's own scales.
	do := func(a Action) {
		t.Helper()
		if err := s.Do(ctx, a); err != nil {
			t.Fatalf("%+v: %v", a, err)
		}
	}
	pct, deg := 100.0, 23.5
	do(Action{EntityID: "tuya:lamp000001", Action: "brightness", Value: &pct})
	do(Action{EntityID: "tuya:plug000002:switch_2", Action: "toggle"})
	do(Action{EntityID: "tuya:curt000004", Action: "on"})
	do(Action{EntityID: "tuya:ther000005", Action: "temperature", Value: &deg})
	cmd := func(id string) string { b, _ := json.Marshal(fake.commands[id]); return string(b) }
	if cmd("lamp000001") != `[{"code":"switch_led","value":true},{"code":"bright_value_v2","value":1000}]` ||
		cmd("plug000002") != `[{"code":"switch_2","value":true}]` ||
		cmd("curt000004") != `[{"code":"control","value":"open"}]` ||
		cmd("ther000005") != `[{"code":"temp_set","value":235}]` {
		t.Fatalf("commands: %v", fake.commands)
	}
	// The cached state follows the command at once.
	snap = s.Snapshot(ctx)
	for _, d := range snap.Devices {
		if d.ID == "tuya:plug000002:switch_2" && !d.On {
			t.Fatal("cached state not updated after the command")
		}
	}
	for _, bad := range []Action{
		{EntityID: "tuya:../x", Action: "on"},
		{EntityID: "tuya:unknown00", Action: "on"},
		{EntityID: "tuya:sens000003:va_temperature", Action: "on"},
	} {
		if err := s.Do(ctx, bad); err == nil {
			t.Fatalf("%+v should fail", bad)
		}
	}

	// An expired token is renewed once, without bothering the user.
	fake.mu.Lock()
	fake.expire = true
	before := fake.tokens
	fake.mu.Unlock()
	if _, err := s.tuyaDevices(ctx, store.Get().SmartHome.Tuya, true); err != nil {
		t.Fatalf("after expiry: %v", err)
	}
	if fake.tokens != before+1 {
		t.Fatalf("token not renewed: %d → %d", before, fake.tokens)
	}

	// The device list is cached: a second snapshot within the minute does not ask Tuya again.
	fake.mu.Lock()
	fake.calls = nil
	fake.mu.Unlock()
	s.Snapshot(ctx)
	for _, c := range fake.calls {
		if strings.Contains(c, "associated-users") {
			t.Fatalf("device list fetched again within the cache time: %v", fake.calls)
		}
	}

	if err := s.ForgetTuya(); err != nil || store.Get().SmartHome.Tuya.AccessSecret != "" {
		t.Fatal("forget failed")
	}
}

func TestTuyaSignatureFormat(t *testing.T) {
	// Same inputs give the same upper-case hex signature; the token and body change it.
	a := tuyaSign("id", "secret", "", "1700000000000", "n", "GET", "/v1.0/token?grant_type=1", nil)
	if a != tuyaSign("id", "secret", "", "1700000000000", "n", "GET", "/v1.0/token?grant_type=1", nil) || len(a) != 64 || strings.ToUpper(a) != a {
		t.Fatalf("signature: %s", a)
	}
	if a == tuyaSign("id", "secret", "tok", "1700000000000", "n", "GET", "/v1.0/token?grant_type=1", nil) {
		t.Fatal("token must be part of the signature")
	}
	if tuyaPath("/x", map[string]string{"size": "100", "last_row_key": "a"}) != "/x?last_row_key=a&size=100" {
		t.Fatal("query must be sorted by key")
	}
}
