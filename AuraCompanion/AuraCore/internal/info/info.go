// Package info is everyday information for the home: the weather from Yr (MET Norway) and live departures
// from Entur. Both are free and open; AuraCore serves them to the dashboard and the Aura apps.
package info

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"net/http"
	"net/url"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// API addresses; variables so tests can point them at fakes.
var (
	MetAPI      = "https://api.met.no/weatherapi/locationforecast/2.0/compact"
	EnturAPI    = "https://api.entur.io/journey-planner/v3/graphql"
	EnturSearch = "https://api.entur.io/geocoder/v1/autocomplete"
	stopID      = regexp.MustCompile(`^NSR:StopPlace:[0-9]{1,10}$`)
)

// MET Norway and Entur ask every client to identify itself (no personal details are sent).
const (
	userAgent   = "AuraCore/1.0"
	enturClient = "aurasystems-auracore"
)

type Service struct {
	store  *config.Store
	client *http.Client
	mu     sync.Mutex
	wx     *Weather
	wxAt   time.Time
	wxFor  string
}

func New(store *config.Store) *Service {
	return &Service{store: store, client: &http.Client{Timeout: 15 * time.Second}}
}

// ---- Weather ----------------------------------------------------------------------------------------

type Hour struct {
	Time   time.Time `json:"time"`
	Temp   float64   `json:"temp"`
	Symbol string    `json:"symbol,omitempty"` // Yr symbol code, e.g. partlycloudy_day
	Rain   float64   `json:"rain_mm"`          // next hour
	Wind   float64   `json:"wind_ms"`
}

type Day struct {
	Date   string  `json:"date"` // YYYY-MM-DD, Norwegian time
	Min    float64 `json:"min"`
	Max    float64 `json:"max"`
	Rain   float64 `json:"rain_mm"`
	Symbol string  `json:"symbol,omitempty"` // around midday
}

type Weather struct {
	Place   string    `json:"place,omitempty"`
	Now     *Hour     `json:"now,omitempty"`
	Hours   []Hour    `json:"hours"`
	Days    []Day     `json:"days"`
	Updated time.Time `json:"updated"`
	Credit  string    `json:"credit"`
}

var oslo = func() *time.Location {
	if l, err := time.LoadLocation("Europe/Oslo"); err == nil {
		return l
	}
	return time.FixedZone("CET", 3600)
}()

func (s *Service) get(ctx context.Context, rawURL string, headers map[string]string, out any) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
	if err != nil {
		return err
	}
	req.Header.Set("User-Agent", userAgent)
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	res, err := s.client.Do(req)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return fmt.Errorf("HTTP %d", res.StatusCode)
	}
	return json.NewDecoder(io.LimitReader(res.Body, 4<<20)).Decode(out)
}

// Weather returns the forecast for the configured place, cached for 30 minutes (MET asks clients not to
// fetch more often than the data changes).
func (s *Service) Weather(ctx context.Context) (*Weather, error) {
	c := s.store.Get().Info
	if c.Lat == 0 && c.Lon == 0 {
		return nil, nil
	}
	// MET wants coordinates with at most four decimals.
	key := fmt.Sprintf("%.4f,%.4f", c.Lat, c.Lon)
	s.mu.Lock()
	if s.wx != nil && s.wxFor == key && time.Since(s.wxAt) < 30*time.Minute {
		w := *s.wx
		s.mu.Unlock()
		w.Place = c.Place
		return &w, nil
	}
	s.mu.Unlock()
	var raw struct {
		Properties struct {
			Meta struct {
				Updated time.Time `json:"updated_at"`
			} `json:"meta"`
			Timeseries []struct {
				Time time.Time `json:"time"`
				Data struct {
					Instant struct {
						Details struct {
							Temp float64 `json:"air_temperature"`
							Wind float64 `json:"wind_speed"`
						} `json:"details"`
					} `json:"instant"`
					Next1 *struct {
						Summary struct {
							Symbol string `json:"symbol_code"`
						} `json:"summary"`
						Details struct {
							Rain float64 `json:"precipitation_amount"`
						} `json:"details"`
					} `json:"next_1_hours"`
					Next6 *struct {
						Summary struct {
							Symbol string `json:"symbol_code"`
						} `json:"summary"`
						Details struct {
							Rain float64 `json:"precipitation_amount"`
						} `json:"details"`
					} `json:"next_6_hours"`
				} `json:"data"`
			} `json:"timeseries"`
		} `json:"properties"`
	}
	q := url.Values{"lat": {fmt.Sprintf("%.4f", c.Lat)}, "lon": {fmt.Sprintf("%.4f", c.Lon)}}
	if err := s.get(ctx, MetAPI+"?"+q.Encode(), nil, &raw); err != nil {
		return nil, fmt.Errorf("weather: %w", err)
	}
	w := &Weather{Place: c.Place, Updated: raw.Properties.Meta.Updated, Hours: []Hour{}, Days: []Day{},
		Credit: "Weather forecast from Yr, delivered by the Norwegian Meteorological Institute and NRK"}
	days := map[string]*Day{}
	var order []string
	now := time.Now()
	for _, ts := range raw.Properties.Timeseries {
		d := ts.Data
		h := Hour{Time: ts.Time, Temp: d.Instant.Details.Temp, Wind: d.Instant.Details.Wind}
		if d.Next1 != nil {
			h.Symbol, h.Rain = d.Next1.Summary.Symbol, d.Next1.Details.Rain
		} else if d.Next6 != nil {
			h.Symbol = d.Next6.Summary.Symbol
		}
		if ts.Time.Add(time.Hour).After(now) && len(w.Hours) < 24 && d.Next1 != nil {
			w.Hours = append(w.Hours, h)
		}
		date := ts.Time.In(oslo).Format("2006-01-02")
		day := days[date]
		if day == nil {
			day = &Day{Date: date, Min: h.Temp, Max: h.Temp}
			days[date] = day
			order = append(order, date)
		}
		day.Min, day.Max = math.Min(day.Min, h.Temp), math.Max(day.Max, h.Temp)
		if d.Next1 != nil {
			day.Rain += d.Next1.Details.Rain
		}
		if hr := ts.Time.In(oslo).Hour(); hr >= 12 && hr <= 14 && day.Symbol == "" {
			day.Symbol = h.Symbol
		}
	}
	if len(w.Hours) > 0 {
		now := w.Hours[0]
		w.Now = &now
	}
	sort.Strings(order)
	for _, date := range order {
		if len(w.Days) == 7 {
			break
		}
		d := days[date]
		d.Rain = math.Round(d.Rain*10) / 10
		w.Days = append(w.Days, *d)
	}
	s.mu.Lock()
	s.wx, s.wxAt, s.wxFor = w, time.Now(), key
	s.mu.Unlock()
	return w, nil
}

// ---- Departures -------------------------------------------------------------------------------------

type Departure struct {
	Time     time.Time `json:"time"`
	Realtime bool      `json:"realtime"`
	Line     string    `json:"line"`
	Mode     string    `json:"mode"` // bus, tram, metro, rail, water …
	To       string    `json:"to"`
	Platform string    `json:"platform,omitempty"`
}

type StopDepartures struct {
	ID         string      `json:"id"`
	Name       string      `json:"name"`
	Departures []Departure `json:"departures"`
	Error      string      `json:"error,omitempty"`
}

const departuresQuery = `query($id: String!) { stopPlace(id: $id) { name estimatedCalls(numberOfDepartures: 12, timeRange: 72000) {
  expectedDepartureTime realtime destinationDisplay { frontText } quay { publicCode }
  serviceJourney { line { publicCode transportMode } } } } }`

func (s *Service) departures(ctx context.Context, stop config.TransitStop) StopDepartures {
	out := StopDepartures{ID: stop.ID, Name: stop.Name, Departures: []Departure{}}
	body, _ := json.Marshal(map[string]any{"query": departuresQuery, "variables": map[string]string{"id": stop.ID}})
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, EnturAPI, bytes.NewReader(body))
	if err != nil {
		out.Error = err.Error()
		return out
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("ET-Client-Name", enturClient)
	res, err := s.client.Do(req)
	if err != nil {
		out.Error = "Entur: " + err.Error()
		return out
	}
	defer res.Body.Close()
	var raw struct {
		Data struct {
			StopPlace *struct {
				Name  string `json:"name"`
				Calls []struct {
					Time     time.Time `json:"expectedDepartureTime"`
					Realtime bool      `json:"realtime"`
					Dest     struct {
						Front string `json:"frontText"`
					} `json:"destinationDisplay"`
					Quay struct {
						Code string `json:"publicCode"`
					} `json:"quay"`
					Journey struct {
						Line struct {
							Code string `json:"publicCode"`
							Mode string `json:"transportMode"`
						} `json:"line"`
					} `json:"serviceJourney"`
				} `json:"estimatedCalls"`
			} `json:"stopPlace"`
		} `json:"data"`
	}
	if res.StatusCode != http.StatusOK || json.NewDecoder(io.LimitReader(res.Body, 2<<20)).Decode(&raw) != nil || raw.Data.StopPlace == nil {
		out.Error = "Entur did not know this stop"
		return out
	}
	if out.Name == "" {
		out.Name = raw.Data.StopPlace.Name
	}
	for _, c := range raw.Data.StopPlace.Calls {
		out.Departures = append(out.Departures, Departure{Time: c.Time, Realtime: c.Realtime, Line: c.Journey.Line.Code,
			Mode: c.Journey.Line.Mode, To: c.Dest.Front, Platform: c.Quay.Code})
	}
	return out
}

// Departures for every saved stop, fetched in parallel (live data: not cached).
func (s *Service) Departures(ctx context.Context) []StopDepartures {
	stops := s.store.Get().Info.Stops
	out := make([]StopDepartures, len(stops))
	var wg sync.WaitGroup
	for i, st := range stops {
		wg.Add(1)
		go func(i int, st config.TransitStop) {
			defer wg.Done()
			out[i] = s.departures(ctx, st)
		}(i, st)
	}
	wg.Wait()
	return out
}

// SearchStops finds stop places by name (Entur's geocoder).
func (s *Service) SearchStops(ctx context.Context, text string) ([]config.TransitStop, error) {
	text = strings.TrimSpace(text)
	if len([]rune(text)) < 2 || len(text) > 80 {
		return nil, errors.New("type at least two letters")
	}
	q := url.Values{"text": {text}, "layers": {"venue"}, "size": {"10"}, "lang": {"no"}}
	var raw struct {
		Features []struct {
			Properties struct {
				ID       string `json:"id"`
				Name     string `json:"name"`
				Locality string `json:"locality"`
			} `json:"properties"`
		} `json:"features"`
	}
	if err := s.get(ctx, EnturSearch+"?"+q.Encode(), map[string]string{"ET-Client-Name": enturClient}, &raw); err != nil {
		return nil, fmt.Errorf("Entur: %w", err)
	}
	out := []config.TransitStop{}
	for _, f := range raw.Features {
		if !stopID.MatchString(f.Properties.ID) {
			continue
		}
		name := f.Properties.Name
		if f.Properties.Locality != "" && !strings.Contains(name, f.Properties.Locality) {
			name += ", " + f.Properties.Locality
		}
		out = append(out, config.TransitStop{ID: f.Properties.ID, Name: name})
	}
	return out, nil
}

// Place is a town or address with coordinates, for the weather location.
type Place struct {
	Name string  `json:"name"`
	Lat  float64 `json:"lat"`
	Lon  float64 `json:"lon"`
}

// SearchPlaces looks up towns and addresses in Norway with Entur's geocoder.
func (s *Service) SearchPlaces(ctx context.Context, text string) ([]Place, error) {
	text = strings.TrimSpace(text)
	if len([]rune(text)) < 2 || len(text) > 80 {
		return nil, errors.New("type at least two letters")
	}
	q := url.Values{"text": {text}, "layers": {"locality,address"}, "size": {"8"}, "lang": {"no"}}
	var raw struct {
		Features []struct {
			Geometry struct {
				Coordinates []float64 `json:"coordinates"` // lon, lat
			} `json:"geometry"`
			Properties struct {
				Name     string `json:"name"`
				Locality string `json:"locality"`
				County   string `json:"county"`
			} `json:"properties"`
		} `json:"features"`
	}
	if err := s.get(ctx, EnturSearch+"?"+q.Encode(), map[string]string{"ET-Client-Name": enturClient}, &raw); err != nil {
		return nil, fmt.Errorf("Entur: %w", err)
	}
	out := []Place{}
	for _, f := range raw.Features {
		c := f.Geometry.Coordinates
		if len(c) != 2 || f.Properties.Name == "" {
			continue
		}
		name := f.Properties.Name
		for _, extra := range []string{f.Properties.Locality, f.Properties.County} {
			if extra != "" && !strings.Contains(name, extra) {
				name += ", " + extra
				break
			}
		}
		out = append(out, Place{Name: name, Lat: c[1], Lon: c[0]})
	}
	return out, nil
}

// SetPlace saves the weather location; SetStops the departure boards.
func (s *Service) SetPlace(place string, lat, lon float64) error {
	if lat < -90 || lat > 90 || lon < -180 || lon > 180 || len(place) > 80 {
		return errors.New("invalid place")
	}
	_, err := s.store.Update(func(c *config.Config) error {
		c.Info.Place, c.Info.Lat, c.Info.Lon = strings.TrimSpace(place), math.Round(lat*1e4)/1e4, math.Round(lon*1e4)/1e4
		return nil
	})
	return err
}

func (s *Service) SetStops(stops []config.TransitStop) error {
	if len(stops) > 6 {
		return errors.New("at most six stops")
	}
	for _, st := range stops {
		if !stopID.MatchString(st.ID) || len(st.Name) > 80 {
			return errors.New("invalid stop")
		}
	}
	_, err := s.store.Update(func(c *config.Config) error {
		c.Info.Stops = append([]config.TransitStop{}, stops...)
		return nil
	})
	return err
}
