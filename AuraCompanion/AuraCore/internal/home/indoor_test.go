package home

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

func TestAirthingsAndNetatmo(t *testing.T) {
	var setpoint string
	mux := http.NewServeMux()
	mux.HandleFunc("/at/token", func(w http.ResponseWriter, r *http.Request) {
		var in map[string]any
		_ = json.NewDecoder(r.Body).Decode(&in)
		if in["client_secret"] != "s" {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		_ = json.NewEncoder(w).Encode(map[string]any{"access_token": "at", "expires_in": 10800})
	})
	mux.HandleFunc("/at/api/devices", func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(map[string]any{"devices": []map[string]any{
			{"id": "2930012345", "deviceType": "WAVE_PLUS", "segment": map[string]any{"name": "Kjeller"}},
			{"id": "2820000001", "deviceType": "HUB"},
		}})
	})
	mux.HandleFunc("/at/api/devices/2930012345/latest-samples", func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(map[string]any{"data": map[string]any{"radonShortTermAvg": 87.0, "co2": 612.0, "temp": 18.36, "humidity": 44.0, "battery": 90.0}})
	})
	mux.HandleFunc("/nt/oauth2/token", func(w http.ResponseWriter, r *http.Request) {
		_ = r.ParseForm()
		if r.Form.Get("refresh_token") != "r1" && r.Form.Get("refresh_token") != "r2" {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		_ = json.NewEncoder(w).Encode(map[string]any{"access_token": "nt", "refresh_token": "r2", "expires_in": 10800})
	})
	mux.HandleFunc("/nt/api/getstationsdata", func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(map[string]any{"body": map[string]any{"devices": []map[string]any{{
			"_id": "70:ee:50:00:00:01", "module_name": "Stue", "dashboard_data": map[string]any{"Temperature": 21.4, "Humidity": 38, "CO2": 780},
			"modules": []map[string]any{{"_id": "02:00:00:00:00:02", "module_name": "Ute", "dashboard_data": map[string]any{"Temperature": -3.2, "Humidity": 86}}},
		}}}})
	})
	mux.HandleFunc("/nt/api/homesdata", func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(map[string]any{"body": map[string]any{"homes": []map[string]any{{"id": "home1",
			"rooms": []map[string]any{{"id": "1234", "name": "Soverom"}, {"id": "9", "name": "Bod"}}}}}})
	})
	mux.HandleFunc("/nt/api/homestatus", func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(map[string]any{"body": map[string]any{"home": map[string]any{"rooms": []map[string]any{
			{"id": "1234", "therm_measured_temperature": 19.5, "therm_setpoint_temperature": 20, "reachable": true},
			{"id": "9", "reachable": true},
		}}}})
	})
	mux.HandleFunc("/nt/api/setroomthermpoint", func(w http.ResponseWriter, r *http.Request) {
		setpoint = r.URL.Query().Get("home_id") + "/" + r.URL.Query().Get("room_id") + " " + r.URL.Query().Get("mode") + " " + r.URL.Query().Get("temp")
		_ = json.NewEncoder(w).Encode(map[string]any{"status": "ok"})
	})
	srv := httptest.NewServer(mux)
	defer srv.Close()
	AirthingsAuth, AirthingsAPI, NetatmoAPI = srv.URL+"/at/token", srv.URL+"/at/api", srv.URL+"/nt"
	defer func() {
		AirthingsAuth, AirthingsAPI, NetatmoAPI = "https://accounts-api.airthings.com/v1/token", "https://ext-api.airthings.com/v1", "https://api.netatmo.com"
	}()

	store, err := config.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	s := New(store)
	ctx := context.Background()
	if _, err := s.ConnectAirthings(ctx, config.AirthingsAccount{ClientID: "c", Secret: "wrong"}); err == nil {
		t.Fatal("wrong Airthings secret accepted")
	}
	if n, err := s.ConnectAirthings(ctx, config.AirthingsAccount{ClientID: "c", Secret: "s"}); err != nil || n != 4 {
		t.Fatalf("airthings: %d %v", n, err)
	}
	if _, err := s.ConnectNetatmo(ctx, config.NetatmoAccount{ClientID: "c", Secret: "s", Refresh: "bad"}); err == nil || store.Get().SmartHome.Netatmo.Refresh != "" {
		t.Fatal("bad Netatmo token accepted or kept")
	}
	if n, err := s.ConnectNetatmo(ctx, config.NetatmoAccount{ClientID: "c", Secret: "s", Refresh: "r1"}); err != nil || n != 6 {
		t.Fatalf("netatmo: %d %v", n, err)
	}
	if store.Get().SmartHome.Netatmo.Refresh != "r2" {
		t.Fatal("the rotated refresh token was not saved")
	}

	snap := Snapshot{}
	s.indoorPart(ctx, store.Get().SmartHome, &snap)
	by := map[string]Device{}
	for _, d := range snap.Devices {
		by[d.ID] = d
	}
	if r := by["airthings:2930012345:radonShortTermAvg"]; *r.Value != 87 || r.Unit != "Bq/m³" || r.Name != "Kjeller Radon" {
		t.Fatalf("radon: %+v", r)
	}
	if tmp := by["airthings:2930012345:temp"]; *tmp.Value != 18.4 {
		t.Fatalf("temperature rounded: %+v", tmp)
	}
	if out := by["netatmo:02:00:00:00:00:02:temperature"]; *out.Value != -3.2 || out.Name != "Ute" {
		t.Fatalf("outdoor: %+v", out)
	}
	if co2 := by["netatmo:70:ee:50:00:00:01:co2"]; *co2.Value != 780 {
		t.Fatalf("co2: %+v", co2)
	}
	room := by["netatmo:room:1234"]
	if room.Kind != "climate" || *room.Target != 20 || *room.Value != 19.5 || room.Name != "Soverom" {
		t.Fatalf("room: %+v", room)
	}
	if _, ok := by["netatmo:room:9"]; ok {
		t.Fatal("a room without a thermostat was listed")
	}
	v := 21.5
	if err := s.Do(ctx, Action{EntityID: "netatmo:room:1234", Action: "temperature", Value: &v}); err != nil {
		t.Fatal(err)
	}
	if setpoint != "home1/1234 manual 21.5" {
		t.Fatalf("setpoint: %q", setpoint)
	}
	if err := s.Do(ctx, Action{EntityID: "airthings:2930012345:co2", Action: "on"}); err != ErrBadArgs {
		t.Fatal("sensors cannot be controlled")
	}
	if !strings.HasPrefix(snap.Airthings.Account, "c") || !snap.Netatmo.Connected {
		t.Fatalf("status: %+v %+v", snap.Airthings, snap.Netatmo)
	}
}
