// Package energy is power price, Tibber and EV chargers (Easee, Zaptec) with smart charging.
package energy

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"sort"
	"time"
)

// PricePoint is the spot price for one interval (an hour, or a quarter since Nord Pool's 15-minute market).
type PricePoint struct {
	Start time.Time `json:"start"`
	End   time.Time `json:"end"`
	NOK   float64   `json:"nok_per_kwh"` // incl. VAT when the setting is on (never in NO4, which has no VAT)
}

// PriceURL is hvakosterstrommen.no's free price API (no key). A variable so tests can point it elsewhere.
var PriceURL = "https://www.hvakosterstrommen.no/api/v1/prices"

var Zones = map[string]bool{"NO1": true, "NO2": true, "NO3": true, "NO4": true, "NO5": true}

// Oslo is the market's time zone: days and hours follow Norwegian time.
var Oslo = func() *time.Location {
	if l, err := time.LoadLocation("Europe/Oslo"); err == nil {
		return l
	}
	return time.FixedZone("CET", 3600)
}()

func (s *Service) dayPrices(ctx context.Context, zone string, day time.Time) ([]PricePoint, error) {
	key := zone + day.Format("2006-01-02")
	s.mu.Lock()
	if p, ok := s.prices[key]; ok {
		s.mu.Unlock()
		return p, nil
	}
	s.mu.Unlock()
	url := fmt.Sprintf("%s/%s/%s_%s.json", PriceURL, day.Format("2006"), day.Format("01-02"), zone)
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, url, nil)
	if err != nil {
		return nil, err
	}
	res, err := s.client.Do(req)
	if err != nil {
		return nil, err
	}
	defer res.Body.Close()
	if res.StatusCode == http.StatusNotFound {
		return nil, nil // not published yet (tomorrow's prices come around 13:00)
	}
	if res.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("power price: HTTP %d", res.StatusCode)
	}
	var raw []struct {
		NOK   float64 `json:"NOK_per_kWh"`
		Start string  `json:"time_start"`
		End   string  `json:"time_end"`
	}
	if err := json.NewDecoder(io.LimitReader(res.Body, 1<<20)).Decode(&raw); err != nil {
		return nil, fmt.Errorf("power price: unreadable answer")
	}
	out := make([]PricePoint, 0, len(raw))
	for _, r := range raw {
		start, err1 := time.Parse(time.RFC3339, r.Start)
		end, err2 := time.Parse(time.RFC3339, r.End)
		if err1 != nil || err2 != nil {
			continue
		}
		out = append(out, PricePoint{Start: start, End: end, NOK: r.NOK})
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Start.Before(out[j].Start) })
	s.mu.Lock()
	s.prices[key] = out
	s.mu.Unlock()
	return out, nil
}

// Prices returns today's and (when published) tomorrow's prices for the configured zone.
func (s *Service) Prices(ctx context.Context) (today, tomorrow []PricePoint, err error) {
	c := s.store.Get().Energy
	if !Zones[c.Zone] {
		return nil, nil, nil
	}
	now := s.now().In(Oslo)
	day := time.Date(now.Year(), now.Month(), now.Day(), 0, 0, 0, 0, Oslo)
	if today, err = s.dayPrices(ctx, c.Zone, day); err != nil {
		return nil, nil, err
	}
	tomorrow, _ = s.dayPrices(ctx, c.Zone, day.AddDate(0, 0, 1))
	vat := 1.0
	if c.IncludeVAT && c.Zone != "NO4" {
		vat = 1.25
	}
	scale := func(list []PricePoint) []PricePoint {
		out := make([]PricePoint, len(list))
		for i, p := range list {
			p.NOK = round4(p.NOK * vat)
			out[i] = p
		}
		return out
	}
	return scale(today), scale(tomorrow), nil
}

func round4(v float64) float64 { return float64(int64(v*10000+0.5)) / 10000 }

// hourly averages the points per whole hour (the 15-minute market gives four per hour).
func hourly(points []PricePoint) []PricePoint {
	var out []PricePoint
	for _, p := range points {
		h := p.Start.Truncate(time.Hour)
		if n := len(out); n > 0 && out[n-1].Start.Equal(h) {
			continue
		}
		var sum float64
		var count int
		for _, q := range points {
			if q.Start.Truncate(time.Hour).Equal(h) {
				sum += q.NOK
				count++
			}
		}
		out = append(out, PricePoint{Start: h, End: h.Add(time.Hour), NOK: round4(sum / float64(count))})
	}
	return out
}

// Current is the price right now, or nil.
func current(points []PricePoint, now time.Time) *PricePoint {
	for i := range points {
		if !now.Before(points[i].Start) && now.Before(points[i].End) {
			return &points[i]
		}
	}
	return nil
}
