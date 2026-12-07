package energy

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/coder/websocket"
	"github.com/coder/websocket/wsjson"
)

func newTestService(t *testing.T, now time.Time) *Service {
	t.Helper()
	store, err := config.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	s := New(store)
	s.now = func() time.Time { return now }
	s.logf = func(string, ...any) {}
	return s
}

// day of hourly prices: hour h costs prices[h] NOK/kWh (excl. VAT).
func priceDay(day time.Time, prices []float64) []map[string]any {
	var out []map[string]any
	for h, p := range prices {
		start := day.Add(time.Duration(h) * time.Hour)
		out = append(out, map[string]any{"NOK_per_kWh": p, "time_start": start.Format(time.RFC3339), "time_end": start.Add(time.Hour).Format(time.RFC3339)})
	}
	return out
}

func TestPricesVATAndCurrent(t *testing.T) {
	day := time.Date(2026, 11, 30, 0, 0, 0, 0, Oslo)
	prices := make([]float64, 24)
	for i := range prices {
		prices[i] = 1 + float64(i)/10
	}
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/2026/11-30_NO1.json" || r.URL.Path == "/2026/11-30_NO4.json" {
			_ = json.NewEncoder(w).Encode(priceDay(day, prices))
			return
		}
		http.NotFound(w, r) // tomorrow not published yet
	}))
	defer srv.Close()
	PriceURL = srv.URL
	defer func() { PriceURL = "https://www.hvakosterstrommen.no/api/v1/prices" }()

	s := newTestService(t, day.Add(10*time.Hour+30*time.Minute))
	_, _ = s.store.Update(func(c *config.Config) error { c.Energy.Zone, c.Energy.IncludeVAT = "NO1", true; return nil })
	snap := s.Snapshot(context.Background())
	if len(snap.Today) != 24 || len(snap.Tomorrow) != 0 || snap.PriceError != "" {
		t.Fatalf("today %d tomorrow %d err %q", len(snap.Today), len(snap.Tomorrow), snap.PriceError)
	}
	if snap.Now == nil || snap.Now.NOK != 2.5 { // (1 + 10/10) * 1.25
		t.Fatalf("now: %+v", snap.Now)
	}
	// NO4 (Northern Norway) has no VAT on power.
	_, _ = s.store.Update(func(c *config.Config) error { c.Energy.Zone = "NO4"; return nil })
	if snap := s.Snapshot(context.Background()); snap.Now == nil || snap.Now.NOK != 2 {
		t.Fatalf("NO4 now: %+v", snap.Now)
	}
}

func TestCheapestHours(t *testing.T) {
	day := time.Date(2026, 11, 30, 0, 0, 0, 0, Oslo)
	var points []PricePoint
	// Today 20:00–23:00 expensive, tomorrow 01:00–04:00 cheapest; quarter-hour points as on the 15-minute market.
	for h := 18; h < 24+8; h++ {
		price := 3.0
		if h >= 24+1 && h < 24+4 {
			price = 0.5 + float64(h-25)/10
		}
		for q := 0; q < 4; q++ {
			start := day.Add(time.Duration(h)*time.Hour + time.Duration(q*15)*time.Minute)
			points = append(points, PricePoint{Start: start, End: start.Add(15 * time.Minute), NOK: price})
		}
	}
	now := day.Add(19*time.Hour + 10*time.Minute)
	got := cheapestHours(points, now, config.SmartCharge{Enabled: true, Hours: 2, ReadyBy: 7})
	if len(got) != 2 || got[0].Hour() != 1 || got[1].Hour() != 2 {
		t.Fatalf("cheapest: %v", got)
	}
	if inHours(got, now) {
		t.Fatal("should not charge at 19:10")
	}
	// Not enough known hours before ready-by: charge at once.
	got = cheapestHours(points[:8], now, config.SmartCharge{Enabled: true, Hours: 3, ReadyBy: 7})
	if !inHours(got, now) || len(got) != 3 {
		t.Fatalf("fallback should charge now: %v", got)
	}
}

// fakeChargers is Easee's and Zaptec's APIs in miniature.
type fakeChargers struct {
	mu       sync.Mutex
	easeeOp  int
	zapState string
	commands []string
	logins   int
}

func (f *fakeChargers) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	f.mu.Lock()
	defer f.mu.Unlock()
	auth := r.Header.Get("Authorization")
	switch {
	case r.URL.Path == "/api/accounts/login":
		var in map[string]string
		_ = json.NewDecoder(r.Body).Decode(&in)
		if in["password"] != "right" {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		f.logins++
		_ = json.NewEncoder(w).Encode(map[string]any{"accessToken": "ea", "expiresIn": 3600, "refreshToken": "er"})
	case r.URL.Path == "/api/accounts/refresh_token":
		_ = json.NewEncoder(w).Encode(map[string]any{"accessToken": "ea2", "expiresIn": 3600, "refreshToken": "er2"})
	case r.URL.Path == "/oauth/token":
		_ = r.ParseForm()
		if r.Form.Get("password") != "right" {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		_ = json.NewEncoder(w).Encode(map[string]any{"access_token": "za", "expires_in": 86400})
	case !strings.HasPrefix(auth, "Bearer "):
		w.WriteHeader(http.StatusUnauthorized)
	case r.URL.Path == "/api/chargers" && auth == "Bearer za":
		_ = json.NewEncoder(w).Encode(map[string]any{"Data": []map[string]any{{"Id": "zap-1", "Name": "Garasje", "IsOnline": true}}})
	case r.URL.Path == "/api/chargers":
		_ = json.NewEncoder(w).Encode([]map[string]any{{"id": "EH123456", "name": "Carport"}})
	case r.URL.Path == "/api/chargers/EH123456/state":
		_ = json.NewEncoder(w).Encode(map[string]any{"chargerOpMode": f.easeeOp, "totalPower": 7.2, "isOnline": true})
	case r.URL.Path == "/api/chargers/zap-1/state":
		_ = json.NewEncoder(w).Encode([]map[string]any{{"StateId": 710, "ValueAsString": f.zapState}, {"StateId": 513, "ValueAsString": "11000"}})
	case r.Method == http.MethodPost && strings.Contains(r.URL.Path, "/commands/"):
		f.commands = append(f.commands, "easee "+r.URL.Path[strings.LastIndex(r.URL.Path, "/")+1:])
		if strings.HasSuffix(r.URL.Path, "resume_charging") {
			f.easeeOp = 3
		} else {
			f.easeeOp = 2
		}
	case r.Method == http.MethodPost && strings.Contains(r.URL.Path, "/sendCommand/"):
		f.commands = append(f.commands, "zaptec "+r.URL.Path[strings.LastIndex(r.URL.Path, "/")+1:])
	default:
		http.NotFound(w, r)
	}
}

func TestChargersAndSmartCharging(t *testing.T) {
	fake := &fakeChargers{easeeOp: 2, zapState: "1"}
	api := httptest.NewServer(fake)
	defer api.Close()
	EaseeAPI, ZaptecAPI = api.URL, api.URL
	defer func() { EaseeAPI, ZaptecAPI = "https://api.easee.com", "https://api.zaptec.com" }()

	day := time.Date(2026, 11, 30, 0, 0, 0, 0, Oslo)
	s := newTestService(t, day.Add(1*time.Hour+5*time.Minute))
	ctx := context.Background()
	if err := s.ConnectEasee(ctx, "me@example.com", "wrong"); err == nil {
		t.Fatal("wrong Easee password accepted")
	}
	if err := s.ConnectEasee(ctx, "me@example.com", "right"); err != nil {
		t.Fatal(err)
	}
	if c := s.store.Get().Energy; c.EaseeRefresh != "er" || c.EaseeUser != "me@example.com" {
		t.Fatalf("Easee saved: %+v", c)
	}
	if err := s.ConnectZaptec(ctx, "me@example.com", "right"); err != nil {
		t.Fatal(err)
	}

	// Cheapest hours tonight: 01–03; the car is plugged in (Easee waiting) at 01:05.
	_, _ = s.store.Update(func(c *config.Config) error { c.Energy.Zone = "NO1"; return nil })
	prices := make([]float64, 24)
	for i := range prices {
		prices[i] = 3
	}
	prices[1], prices[2] = 0.4, 0.5
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.HasSuffix(r.URL.Path, "11-30_NO1.json") {
			_ = json.NewEncoder(w).Encode(priceDay(day, prices))
			return
		}
		http.NotFound(w, r)
	}))
	defer srv.Close()
	PriceURL = srv.URL
	defer func() { PriceURL = "https://www.hvakosterstrommen.no/api/v1/prices" }()

	snap := s.Snapshot(ctx)
	if len(snap.Chargers) != 2 || snap.Easee.Error != "" || snap.Zaptec.Error != "" {
		t.Fatalf("chargers: %+v easee %q zaptec %q", snap.Chargers, snap.Easee.Error, snap.Zaptec.Error)
	}
	if e := snap.Chargers[0]; e.ID != "easee:EH123456" || e.State != "waiting" || e.PowerKW != 7.2 || !e.Online {
		t.Fatalf("easee: %+v", e)
	}
	if z := snap.Chargers[1]; z.ID != "zaptec:zap-1" || z.State != "disconnected" || z.PowerKW != 11 {
		t.Fatalf("zaptec: %+v", z)
	}

	if err := s.SetSmart("easee:EH123456", config.SmartCharge{Enabled: true, Hours: 2, ReadyBy: 7}); err != nil {
		t.Fatal(err)
	}
	if err := s.SetSmart("easee:EH123456", config.SmartCharge{Enabled: true, Hours: 0, ReadyBy: 7}); err == nil {
		t.Fatal("0 hours accepted")
	}
	s.smartStep(ctx) // 01:05 is a cheap hour: resume
	s.smartStep(ctx) // already charging: nothing more
	s.now = func() time.Time { return day.Add(3*time.Hour + 5*time.Minute) }
	s.smartStep(ctx) // 03:05 is not: pause
	fake.mu.Lock()
	got := strings.Join(fake.commands, ",")
	fake.mu.Unlock()
	if got != "easee resume_charging,easee pause_charging" {
		t.Fatalf("smart commands: %s", got)
	}
	// The disconnected Zaptec gets nothing; a manual command works.
	if err := s.ChargerAction(ctx, "zaptec:zap-1", "start"); err != nil {
		t.Fatal(err)
	}
	if err := s.ChargerAction(ctx, "zaptec:../x", "start"); err != ErrBadArgs {
		t.Fatalf("bad id: %v", err)
	}
	if !strings.HasSuffix(strings.Join(fake.commands, ","), "zaptec 507") {
		t.Fatalf("zaptec resume: %v", fake.commands)
	}
	if err := s.Forget("easee"); err != nil || s.store.Get().Energy.EaseeRefresh != "" {
		t.Fatal("forget easee")
	}
}

func TestTibberPriceUsageAndLive(t *testing.T) {
	var wsURL string
	mux := http.NewServeMux()
	mux.HandleFunc("/gql", func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "Bearer good" {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		_, _ = fmt.Fprintf(w, `{"data":{"viewer":{"websocketSubscriptionUrl":%q,"homes":[{"id":"home-1","appNickname":"Hjemme",
			"address":{"address1":"Gata 1"},"features":{"realTimeConsumptionEnabled":true},
			"currentSubscription":{"priceInfo":{"current":{"total":1.234,"level":"CHEAP"}}},
			"consumption":{"nodes":[{"from":"2026-11-30T00:00:00+01:00","consumption":1.5,"cost":2.1},{"from":"2026-11-30T01:00:00+01:00","consumption":null,"cost":null}]}}]}}}`, wsURL)
	})
	mux.HandleFunc("/ws", func(w http.ResponseWriter, r *http.Request) {
		c, err := websocket.Accept(w, r, &websocket.AcceptOptions{Subprotocols: []string{"graphql-transport-ws"}})
		if err != nil {
			return
		}
		defer c.Close(websocket.StatusNormalClosure, "")
		var init map[string]any
		_ = wsjson.Read(r.Context(), c, &init)
		if p, _ := init["payload"].(map[string]any); p["token"] != "good" {
			return
		}
		_ = wsjson.Write(r.Context(), c, map[string]string{"type": "connection_ack"})
		var sub map[string]any
		_ = wsjson.Read(r.Context(), c, &sub)
		_ = wsjson.Write(r.Context(), c, map[string]any{"id": "1", "type": "next", "payload": map[string]any{"data": map[string]any{"liveMeasurement": map[string]any{"power": 1830.0}}}})
		time.Sleep(200 * time.Millisecond)
	})
	srv := httptest.NewServer(mux)
	defer srv.Close()
	wsURL = "ws" + strings.TrimPrefix(srv.URL, "http") + "/ws"
	TibberAPI = srv.URL + "/gql"
	defer func() { TibberAPI = "https://api.tibber.com/v1-beta/gql" }()

	s := newTestService(t, time.Now())
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := s.ConnectTibber(ctx, "bad"); err == nil || !strings.Contains(err.Error(), "token") {
		t.Fatalf("bad token: %v", err)
	}
	if err := s.ConnectTibber(ctx, "good"); err != nil {
		t.Fatal(err)
	}
	st := s.tibberStatus(ctx, s.store.Get().Energy)
	if !st.Connected || st.Home != "Hjemme" || *st.PriceNow != 1.234 || st.Level != "CHEAP" || len(st.Consumption) != 1 || st.Consumption[0].KWh != 1.5 {
		t.Fatalf("tibber: %+v", st)
	}
	// The live stream delivers one reading and ends; the reading is kept.
	_ = s.tibberStream(ctx, wsURL, "good", "home-1")
	if st := s.tibberStatus(ctx, s.store.Get().Energy); st.LiveW == nil || *st.LiveW != 1830 {
		t.Fatalf("live power: %+v", st.LiveW)
	}
}
