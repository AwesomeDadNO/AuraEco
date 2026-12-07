package energy

import (
	"context"
	"log"
	"net/http"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// Service gathers power price, Tibber and the EV chargers, and runs smart charging.
type Service struct {
	store  *config.Store
	client *http.Client
	now    func() time.Time

	mu       sync.Mutex
	prices   map[string][]PricePoint // zone+date -> points
	easee    tokenCache
	zaptec   tokenCache
	tibber   tibberLive
	lastPlan map[string]string // charger id -> last smart command ("pause"/"resume"), to avoid repeating it
	// sessions holds each plugged-in car's chosen hours, fixed when it was plugged in, so hours that have
	// passed are not replaced by new ones (which would charge it again).
	sessions map[string]smartSession
	logf     func(string, ...any)
}

type smartSession struct {
	hours []time.Time
	until time.Time
	plan  config.SmartCharge
}

type tokenCache struct {
	token string
	until time.Time
	for_  string
}

func New(store *config.Store) *Service {
	return &Service{store: store, client: &http.Client{Timeout: 15 * time.Second}, now: time.Now,
		prices: map[string][]PricePoint{}, lastPlan: map[string]string{}, sessions: map[string]smartSession{}, logf: log.Printf}
}

// Charger is an EV charger from Easee or Zaptec, the same shape for both.
type Charger struct {
	ID       string       `json:"id"` // easee:<id> or zaptec:<id>
	Name     string       `json:"name"`
	Provider string       `json:"provider"`
	Online   bool         `json:"online"`
	State    string       `json:"state"` // disconnected, waiting, charging, paused, completed, error, unknown
	PowerKW  float64      `json:"power_kw"`
	Smart    SmartPlanOut `json:"smart"`
}

type SmartPlanOut struct {
	config.SmartCharge
	ChargeNow bool        `json:"charge_now"` // inside one of the chosen cheap hours right now
	Hours     []time.Time `json:"hours_chosen,omitempty"`
}

// Snapshot is GET /api/v1/energy.
type Snapshot struct {
	Zone       string       `json:"zone,omitempty"`
	IncludeVAT bool         `json:"include_vat"`
	Now        *PricePoint  `json:"now,omitempty"`
	Today      []PricePoint `json:"today"`
	Tomorrow   []PricePoint `json:"tomorrow"`
	PriceError string       `json:"price_error,omitempty"`
	Tibber     TibberStatus `json:"tibber"`
	Chargers   []Charger    `json:"chargers"`
	Easee      Account      `json:"easee"`
	Zaptec     Account      `json:"zaptec"`
}

// Account is a charger account's state for the dashboard.
type Account struct {
	Configured bool   `json:"configured"`
	User       string `json:"user,omitempty"`
	Error      string `json:"error,omitempty"`
}

func (s *Service) Snapshot(ctx context.Context) Snapshot {
	c := s.store.Get().Energy
	snap := Snapshot{Zone: c.Zone, IncludeVAT: c.IncludeVAT, Today: []PricePoint{}, Tomorrow: []PricePoint{}, Chargers: []Charger{}}
	today, tomorrow, err := s.Prices(ctx)
	if err != nil {
		snap.PriceError = err.Error()
	}
	if today != nil {
		snap.Today = today
	}
	if tomorrow != nil {
		snap.Tomorrow = tomorrow
	}
	snap.Now = current(today, s.now())
	snap.Tibber = s.tibberStatus(ctx, c)
	snap.Easee = Account{Configured: c.EaseeRefresh != "", User: c.EaseeUser}
	snap.Zaptec = Account{Configured: c.ZaptecUser != "" && c.ZaptecPassword != "", User: c.ZaptecUser}
	if snap.Easee.Configured {
		list, err := s.easeeChargers(ctx)
		if err != nil {
			snap.Easee.Error = err.Error()
		}
		snap.Chargers = append(snap.Chargers, list...)
	}
	if snap.Zaptec.Configured {
		list, err := s.zaptecChargers(ctx)
		if err != nil {
			snap.Zaptec.Error = err.Error()
		}
		snap.Chargers = append(snap.Chargers, list...)
	}
	all := append(append([]PricePoint{}, today...), tomorrow...)
	for i := range snap.Chargers {
		plan := c.Smart[snap.Chargers[i].ID]
		snap.Chargers[i].Smart.SmartCharge = plan
		if plan.Enabled {
			hours := s.sessionHours(snap.Chargers[i].ID, plan, all, isPlugged(snap.Chargers[i].State))
			snap.Chargers[i].Smart.Hours = hours
			snap.Chargers[i].Smart.ChargeNow = inHours(hours, s.now())
		}
	}
	return snap
}

// ChargerAction starts or stops charging on one charger.
func (s *Service) ChargerAction(ctx context.Context, id, action string) error {
	provider, raw, ok := strings.Cut(id, ":")
	if !ok || (action != "start" && action != "stop") {
		return ErrBadArgs
	}
	switch provider {
	case "easee":
		return s.easeeCommand(ctx, raw, action == "start")
	case "zaptec":
		return s.zaptecCommand(ctx, raw, action == "start")
	}
	return ErrBadArgs
}

// SetSmart saves a charger's smart charging plan.
func (s *Service) SetSmart(id string, plan config.SmartCharge) error {
	if !strings.HasPrefix(id, "easee:") && !strings.HasPrefix(id, "zaptec:") || len(id) > 80 ||
		plan.Hours < 1 || plan.Hours > 12 || plan.ReadyBy < 0 || plan.ReadyBy > 23 {
		return ErrBadArgs
	}
	_, err := s.store.Update(func(c *config.Config) error {
		next := map[string]config.SmartCharge{}
		for k, v := range c.Energy.Smart {
			next[k] = v
		}
		next[id] = plan
		c.Energy.Smart = next
		return nil
	})
	s.mu.Lock()
	delete(s.lastPlan, id)
	s.mu.Unlock()
	return err
}

func isPlugged(state string) bool {
	return state == "waiting" || state == "charging" || state == "paused"
}

// sessionHours is the plugged-in car's fixed plan (made now if it has none, or the old one ran out or the
// plan changed); for a car that is not plugged in it is a preview and nothing is kept.
func (s *Service) sessionHours(id string, plan config.SmartCharge, prices []PricePoint, plugged bool) []time.Time {
	now := s.now()
	s.mu.Lock()
	defer s.mu.Unlock()
	if !plugged {
		delete(s.sessions, id)
		return cheapestHours(prices, now, plan)
	}
	if ss, ok := s.sessions[id]; ok && now.Before(ss.until) && ss.plan == plan {
		return ss.hours
	}
	hours := cheapestHours(prices, now, plan)
	local := now.In(Oslo)
	until := time.Date(local.Year(), local.Month(), local.Day(), plan.ReadyBy, 0, 0, 0, Oslo)
	if !until.After(local) {
		until = until.AddDate(0, 0, 1)
	}
	s.sessions[id] = smartSession{hours: hours, until: until, plan: plan}
	return hours
}

// cheapestHours picks the plan's number of cheapest whole hours between now and the next ReadyBy.
// Hours without a known price yet count as expensive; if too few hours are known, it charges at once.
func cheapestHours(points []PricePoint, now time.Time, plan config.SmartCharge) []time.Time {
	local := now.In(Oslo)
	ready := time.Date(local.Year(), local.Month(), local.Day(), plan.ReadyBy, 0, 0, 0, Oslo)
	if !ready.After(local) {
		ready = ready.AddDate(0, 0, 1)
	}
	thisHour := local.Truncate(time.Hour)
	var window []PricePoint
	for _, p := range hourly(points) {
		if !p.Start.Before(thisHour) && p.Start.Before(ready) {
			window = append(window, p)
		}
	}
	hoursLeft := int(ready.Sub(thisHour).Hours())
	if len(window) < plan.Hours || plan.Hours >= hoursLeft {
		// Not enough known prices (or no slack): charge from now on.
		var out []time.Time
		for h := 0; h < min(plan.Hours, max(hoursLeft, 1)); h++ {
			out = append(out, thisHour.Add(time.Duration(h)*time.Hour))
		}
		return out
	}
	sort.SliceStable(window, func(i, j int) bool { return window[i].NOK < window[j].NOK })
	out := make([]time.Time, 0, plan.Hours)
	for _, p := range window[:plan.Hours] {
		out = append(out, p.Start)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Before(out[j]) })
	return out
}

func inHours(hours []time.Time, now time.Time) bool {
	for _, h := range hours {
		if !now.Before(h) && now.Before(h.Add(time.Hour)) {
			return true
		}
	}
	return false
}

// RunSmartCharging checks every five minutes whether chargers with a plan should charge now, and
// pauses or resumes them. It only acts on a car that is plugged in.
func (s *Service) RunSmartCharging(ctx context.Context) {
	tick := time.NewTicker(5 * time.Minute)
	defer tick.Stop()
	for {
		s.smartStep(ctx)
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
		}
	}
}

func (s *Service) smartStep(ctx context.Context) {
	c := s.store.Get().Energy
	if len(c.Smart) == 0 {
		return
	}
	step, cancel := context.WithTimeout(ctx, time.Minute)
	defer cancel()
	snap := s.Snapshot(step)
	for _, ch := range snap.Chargers {
		if !ch.Smart.Enabled || !ch.Online {
			continue
		}
		if !isPlugged(ch.State) {
			s.mu.Lock()
			delete(s.lastPlan, ch.ID)
			s.mu.Unlock()
			continue
		}
		want := "pause"
		if ch.Smart.ChargeNow {
			want = "resume"
		}
		s.mu.Lock()
		same := s.lastPlan[ch.ID] == want
		s.mu.Unlock()
		if same || (want == "resume" && ch.State == "charging") || (want == "pause" && ch.State == "paused") {
			continue
		}
		if err := s.ChargerAction(step, ch.ID, map[string]string{"resume": "start", "pause": "stop"}[want]); err != nil {
			s.logf("smart charging %s: %v", ch.Name, err)
			continue
		}
		s.mu.Lock()
		s.lastPlan[ch.ID] = want
		s.mu.Unlock()
		s.logf("smart charging: %s → %s", ch.Name, want)
	}
}
