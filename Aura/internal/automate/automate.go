// Package automate runs AuraCore's automations: "when this happens in the home, do that". It reads the core's
// event log (a film starts on an Aura device, a light turns on, the doorbell rings) and the clock, checks the
// automation's limits (time window, days, another device's state) and runs its steps through AuraHome.
package automate

import (
	"context"
	"errors"
	"fmt"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/core"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"
)

// Triggers an automation can start from.
var Triggers = []string{"media", "device", "time", "doorbell", "person", "motion", "sound"}

// nestKinds are the event kinds the Nest triggers listen for.
var nestKinds = map[string]string{"doorbell": "home.chime", "person": "home.person", "motion": "home.motion", "sound": "home.sound"}

const (
	// Cooldown keeps one automation from running again right away, so two automations that set off each other
	// cannot loop fast.
	Cooldown = 5 * time.Second
	MaxSteps = 30
	MaxDelay = 3600
	MaxCount = 100
	stepTime = 10 * time.Second
)

// Engine runs automations. Fill in the functions; Now defaults to time.Now.
type Engine struct {
	List   func() []config.Automation
	Do     func(ctx context.Context, step config.SceneStep) error
	Thing  func(id string) (core.Thing, bool)
	Report func(a config.Automation, failed int, err error) // after every run
	Now    func() time.Time

	mu       sync.Mutex
	last     map[string]time.Time // automation id → when it last ran
	readings map[string]float64   // device → its last reading, for "goes above / below"
	lastTick string               // the minute time triggers were last checked
	wg       sync.WaitGroup
}

func (e *Engine) now() time.Time {
	if e.Now != nil {
		return e.Now()
	}
	return time.Now()
}

// Run handles events and the clock until ctx ends, then waits for steps still running.
func (e *Engine) Run(ctx context.Context, events <-chan core.Event) {
	defer e.wg.Wait()
	for {
		now := e.now()
		next := now.Truncate(time.Minute).Add(time.Minute)
		timer := time.NewTimer(next.Sub(now) + 50*time.Millisecond)
		select {
		case <-ctx.Done():
			timer.Stop()
			return
		case ev, ok := <-events:
			timer.Stop()
			if !ok {
				return
			}
			e.Handle(ctx, ev)
		case <-timer.C:
			e.Tick(ctx)
		}
	}
}

// Handle runs the automations ev sets off.
func (e *Engine) Handle(ctx context.Context, ev core.Event) {
	var prev *float64
	if v, ok := number(ev.Data["value"]); ok && ev.Kind == "home.changed" {
		e.mu.Lock()
		if e.readings == nil {
			e.readings = map[string]float64{}
		}
		if p, had := e.readings[ev.Subject]; had {
			prev = &p
		}
		e.readings[ev.Subject] = v
		e.mu.Unlock()
	}
	now := e.now()
	for _, a := range e.List() {
		if a.Enabled && Matches(a.When, ev, prev) && e.allowed(a.Only, now) {
			e.Start(ctx, a)
		}
	}
}

// Tick runs the time automations for the current minute (once per minute, however often it is called).
func (e *Engine) Tick(ctx context.Context) {
	now := e.now()
	minute := now.Format("2006-01-02 15:04")
	e.mu.Lock()
	if e.lastTick == minute {
		e.mu.Unlock()
		return
	}
	e.lastTick = minute
	e.mu.Unlock()
	hm := now.Format("15:04")
	for _, a := range e.List() {
		if a.Enabled && a.When.Type == "time" && a.When.At == hm && e.allowed(a.Only, now) {
			e.Start(ctx, a)
		}
	}
}

// Matches says whether ev is what trigger t waits for. prev is the device's reading before this event, when known.
func Matches(t config.AutomationTrigger, ev core.Event, prev *float64) bool {
	switch t.Type {
	case "media":
		return ev.Kind == "media."+t.State && (t.Device == "" || ev.Subject == t.Device)
	case "device":
		if ev.Kind != "home.changed" || t.Device == "" || ev.Subject != t.Device {
			return false
		}
		changed := strs(ev.Data["changed"])
		if t.Above != nil || t.Below != nil {
			v, ok := number(ev.Data["value"])
			if !ok || prev == nil {
				return false
			}
			if t.Above != nil && v > *t.Above && *prev <= *t.Above {
				return true
			}
			return t.Below != nil && v < *t.Below && *prev >= *t.Below
		}
		switch t.State {
		case "on", "off":
			on, _ := ev.Data["on"].(bool)
			return slices.Contains(changed, "on") && on == (t.State == "on")
		case "":
			return false
		default:
			st, _ := ev.Data["state"].(string)
			return slices.Contains(changed, "state") && strings.EqualFold(st, t.State)
		}
	default:
		kind, ok := nestKinds[t.Type]
		return ok && ev.Kind == kind && (t.Device == "" || ev.Subject == t.Device)
	}
}

func (e *Engine) allowed(o config.AutomationOnly, now time.Time) bool {
	if len(o.Days) > 0 && !slices.Contains(o.Days, int(now.Weekday())) {
		return false
	}
	if o.From != "" || o.To != "" {
		m := now.Hour()*60 + now.Minute()
		from, to := 0, 24*60
		if o.From != "" {
			from, _ = minutes(o.From)
		}
		if o.To != "" {
			to, _ = minutes(o.To)
		}
		inside := m >= from && m < to
		if from > to { // passes midnight: 22:00–06:00
			inside = m >= from || m < to
		}
		if !inside {
			return false
		}
	}
	if o.Device != "" {
		if e.Thing == nil {
			return false
		}
		t, ok := e.Thing(o.Device)
		if !ok {
			return false
		}
		switch o.State {
		case "on":
			return t.On
		case "off":
			return !t.On
		default:
			return strings.EqualFold(t.State, o.State)
		}
	}
	return true
}

// Start runs a's steps (each after its delay), unless a ran less than Cooldown ago. It returns at once.
func (e *Engine) Start(ctx context.Context, a config.Automation) bool {
	now := e.now()
	e.mu.Lock()
	if e.last == nil {
		e.last = map[string]time.Time{}
	}
	if t, ok := e.last[a.ID]; ok && now.Sub(t) < Cooldown && now.Sub(t) >= 0 {
		e.mu.Unlock()
		return false
	}
	e.last[a.ID] = now
	e.mu.Unlock()
	e.wg.Add(1)
	go func() {
		defer e.wg.Done()
		failed, err := e.runSteps(ctx, a.Do)
		if e.Report != nil {
			e.Report(a, failed, err)
		}
	}()
	return true
}

func (e *Engine) runSteps(ctx context.Context, steps []config.AutomationStep) (int, error) {
	var (
		mu     sync.Mutex
		failed int
		first  error
		wg     sync.WaitGroup
	)
	for _, st := range steps {
		wg.Add(1)
		go func(st config.AutomationStep) {
			defer wg.Done()
			if st.Delay > 0 {
				t := time.NewTimer(time.Duration(st.Delay) * time.Second)
				select {
				case <-ctx.Done():
					t.Stop()
					return
				case <-t.C:
				}
			}
			err := e.step(ctx, st.SceneStep)
			if err != nil {
				mu.Lock()
				failed++
				if first == nil {
					first = fmt.Errorf("%s: %w", st.EntityID, err)
				}
				mu.Unlock()
			}
		}(st)
	}
	wg.Wait()
	return failed, first
}

// ErrUnlock: an automation never unlocks or opens a lock; it may only lock.
var ErrUnlock = errors.New("an automation may only lock, never unlock")

func (e *Engine) step(ctx context.Context, st config.SceneStep) error {
	if e.Thing != nil {
		if t, ok := e.Thing(st.EntityID); ok && t.Kind == "lock" && st.Action != "off" {
			return ErrUnlock
		}
	}
	sctx, cancel := context.WithTimeout(ctx, stepTime)
	defer cancel()
	return e.Do(sctx, st)
}

// Check validates an automation before it is saved.
func Check(a config.Automation) error {
	if n := len([]rune(strings.TrimSpace(a.Name))); n == 0 || n > 60 {
		return errors.New("give the automation a name (at most 60 characters)")
	}
	w := a.When
	if len(w.Device) > 200 {
		return errors.New("the device id is too long")
	}
	switch w.Type {
	case "media":
		if w.State != "play" && w.State != "pause" && w.State != "stop" {
			return errors.New("pick when: starts, pauses or stops")
		}
	case "device":
		if w.Device == "" {
			return errors.New("pick the device that starts the automation")
		}
		if w.State == "" && w.Above == nil && w.Below == nil {
			return errors.New("pick what the device does: turns on, turns off, or a reading above or below")
		}
		if len(w.State) > 40 {
			return errors.New("the state is too long")
		}
	case "time":
		if _, ok := minutes(w.At); !ok {
			return errors.New("give the time as HH:MM")
		}
	default:
		if _, ok := nestKinds[w.Type]; !ok {
			return fmt.Errorf("%q is not a trigger", w.Type)
		}
	}
	o := a.Only
	for _, s := range []string{o.From, o.To} {
		if _, ok := minutes(s); s != "" && !ok {
			return errors.New("give the times as HH:MM")
		}
	}
	if len(o.Days) > 7 {
		return errors.New("at most seven days")
	}
	for _, d := range o.Days {
		if d < 0 || d > 6 {
			return errors.New("days are 0 (Sunday) to 6 (Saturday)")
		}
	}
	if o.Device != "" && (o.State == "" || len(o.State) > 40 || len(o.Device) > 200) {
		return errors.New("pick the state the other device must be in")
	}
	if len(a.Do) == 0 || len(a.Do) > MaxSteps {
		return fmt.Errorf("an automation needs between 1 and %d steps", MaxSteps)
	}
	for _, st := range a.Do {
		r, ok := home.SceneActions[st.Action]
		if !ok || st.EntityID == "" || len(st.EntityID) > 200 {
			return fmt.Errorf("step %q %q is not allowed", st.EntityID, st.Action)
		}
		if strings.HasPrefix(st.EntityID, home.ScenePrefix) && st.Action != "activate" {
			return errors.New("a scene can only be run")
		}
		if r[1] > 0 && (st.Value == nil || *st.Value < r[0] || *st.Value > r[1]) {
			return fmt.Errorf("%s needs a value between %g and %g", st.Action, r[0], r[1])
		}
		if st.Action == "mode" && st.Option == "" {
			return errors.New("mode needs an option")
		}
		if st.Delay < 0 || st.Delay > MaxDelay {
			return errors.New("a delay is at most an hour")
		}
	}
	return nil
}

// minutes turns "HH:MM" into minutes after midnight.
func minutes(s string) (int, bool) {
	h, m, ok := strings.Cut(s, ":")
	if !ok || len(h) != 2 || len(m) != 2 {
		return 0, false
	}
	hh, err1 := strconv.Atoi(h)
	mm, err2 := strconv.Atoi(m)
	if err1 != nil || err2 != nil || hh < 0 || hh > 23 || mm < 0 || mm > 59 {
		return 0, false
	}
	return hh*60 + mm, true
}

func number(v any) (float64, bool) {
	switch n := v.(type) {
	case float64:
		return n, true
	case float32:
		return float64(n), true
	case int:
		return float64(n), true
	case int64:
		return float64(n), true
	}
	return 0, false
}

func strs(v any) []string {
	switch l := v.(type) {
	case []string:
		return l
	case []any:
		out := make([]string, 0, len(l))
		for _, x := range l {
			if s, ok := x.(string); ok {
				out = append(out, s)
			}
		}
		return out
	}
	return nil
}
