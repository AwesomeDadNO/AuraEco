package info

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

func newService(t *testing.T) *Service {
	store, err := config.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	return New(store)
}

func TestWeatherAndDepartures(t *testing.T) {
	start := time.Now().Truncate(time.Hour)
	var series []map[string]any
	for i := 0; i < 30; i++ {
		series = append(series, map[string]any{"time": start.Add(time.Duration(i) * time.Hour).UTC().Format(time.RFC3339),
			"data": map[string]any{"instant": map[string]any{"details": map[string]any{"air_temperature": float64(i % 10), "wind_speed": 3.2}},
				"next_1_hours": map[string]any{"summary": map[string]any{"symbol_code": "cloudy"}, "details": map[string]any{"precipitation_amount": 0.2}}}})
	}
	var gotUA, gotClient string
	mux := http.NewServeMux()
	mux.HandleFunc("/met", func(w http.ResponseWriter, r *http.Request) {
		gotUA = r.Header.Get("User-Agent")
		if r.URL.Query().Get("lat") != "59.9139" {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		_ = json.NewEncoder(w).Encode(map[string]any{"properties": map[string]any{"meta": map[string]any{"updated_at": start.Format(time.RFC3339)}, "timeseries": series}})
	})
	mux.HandleFunc("/entur", func(w http.ResponseWriter, r *http.Request) {
		gotClient = r.Header.Get("ET-Client-Name")
		_, _ = fmt.Fprintf(w, `{"data":{"stopPlace":{"name":"Jernbanetorget","estimatedCalls":[{"expectedDepartureTime":%q,"realtime":true,
			"destinationDisplay":{"frontText":"Vestli"},"quay":{"publicCode":"2"},"serviceJourney":{"line":{"publicCode":"5","transportMode":"metro"}}}]}}}`,
			start.Add(4*time.Minute).Format(time.RFC3339))
	})
	mux.HandleFunc("/search", func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(map[string]any{"features": []map[string]any{
			{"properties": map[string]any{"id": "NSR:StopPlace:4000", "name": "Jernbanetorget", "locality": "Oslo"}},
			{"properties": map[string]any{"id": "KVE:TopographicPlace:1", "name": "Not a stop", "locality": "Oslo"}, "geometry": map[string]any{"coordinates": []float64{10.75, 59.91}}},
		}})
	})
	srv := httptest.NewServer(mux)
	defer srv.Close()
	MetAPI, EnturAPI, EnturSearch = srv.URL+"/met", srv.URL+"/entur", srv.URL+"/search"

	s := newService(t)
	ctx := context.Background()
	if err := s.SetPlace("Oslo", 59.91387, 10.75225); err != nil {
		t.Fatal(err)
	}
	wx, err := s.Weather(ctx)
	if err != nil || wx == nil || wx.Now == nil || len(wx.Hours) != 24 || len(wx.Days) == 0 || wx.Place != "Oslo" {
		t.Fatalf("weather: %+v %v", wx, err)
	}
	if wx.Now.Symbol != "cloudy" || gotUA == "" {
		t.Fatalf("now: %+v ua %q", wx.Now, gotUA)
	}
	stops, err := s.SearchStops(ctx, "jernbane")
	if err != nil || len(stops) != 1 || stops[0].Name != "Jernbanetorget, Oslo" {
		t.Fatalf("search: %+v %v", stops, err)
	}
	places, err := s.SearchPlaces(ctx, "oslo")
	if err != nil || len(places) != 1 || places[0].Lat != 59.91 || places[0].Name != "Not a stop, Oslo" {
		t.Fatalf("places: %+v %v", places, err)
	}
	if err := s.SetStops(stops); err != nil {
		t.Fatal(err)
	}
	if err := s.SetStops([]config.TransitStop{{ID: "../x", Name: "x"}}); err == nil {
		t.Fatal("bad stop id accepted")
	}
	deps := s.Departures(ctx)
	if len(deps) != 1 || len(deps[0].Departures) != 1 || deps[0].Departures[0].Line != "5" || deps[0].Departures[0].To != "Vestli" || gotClient != "aurasystems-auracore" {
		t.Fatalf("departures: %+v client %q", deps, gotClient)
	}
}

// Live check against the real MET and Entur APIs (public data), run with INFO_LIVE=1.
func TestInfoLive(t *testing.T) {
	if os.Getenv("INFO_LIVE") != "1" {
		t.Skip()
	}
	MetAPI, EnturAPI, EnturSearch = "https://api.met.no/weatherapi/locationforecast/2.0/compact", "https://api.entur.io/journey-planner/v3/graphql", "https://api.entur.io/geocoder/v1/autocomplete"
	s := newService(t)
	ctx := context.Background()
	_ = s.SetPlace("Oslo", 59.9139, 10.7522)
	wx, err := s.Weather(ctx)
	if err != nil || wx.Now == nil {
		t.Fatalf("weather: %v", err)
	}
	fmt.Printf("LIVE weather now %.1f°C %s, %d hours, %d days\n", wx.Now.Temp, wx.Now.Symbol, len(wx.Hours), len(wx.Days))
	stops, err := s.SearchStops(ctx, "Jernbanetorget")
	if err != nil || len(stops) == 0 {
		t.Fatalf("search: %v", err)
	}
	_ = s.SetStops(stops[:1])
	d := s.Departures(ctx)
	fmt.Printf("LIVE %s: %d departures, first %+v, err %q\n", d[0].Name, len(d[0].Departures), d[0].Departures[0], d[0].Error)
}
