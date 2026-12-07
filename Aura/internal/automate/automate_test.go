package automate

import (
	"context"
	"sync"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/core"
)

func num(v float64) *float64 { return &v }

type recorder struct {
	mu    sync.Mutex
	steps []config.SceneStep
}

func (r *recorder) do(_ context.Context, st config.SceneStep) error {
	r.mu.Lock()
	r.steps = append(r.steps, st)
	r.mu.Unlock()
	return nil
}

func (r *recorder) count() int { r.mu.Lock(); defer r.mu.Unlock(); return len(r.steps) }

func dimLiving(when config.AutomationTrigger) config.Automation {
	return config.Automation{ID: "a1", Name: "Film → dim", Enabled: true, When: when,
		Do: []config.AutomationStep{{SceneStep: config.SceneStep{EntityID: "hue:light:1", Action: "brightness", Value: num(20)}}}}
}

func engine(list []config.Automation, things map[string]core.Thing, now time.Time) (*Engine, *recorder) {
	rec := &recorder{}
	e := &Engine{List: func() []config.Automation { return list }, Do: rec.do, Now: func() time.Time { return now },
		Thing: func(id string) (core.Thing, bool) { t, ok := things[id]; return t, ok }}
	return e, rec
}

func TestFilmStartsOnTheTvDimsTheLights(t *testing.T) {
	a := dimLiving(config.AutomationTrigger{Type: "media", State: "play", Device: "tv1"})
	e, rec := engine([]config.Automation{a}, nil, time.Date(2026, 12, 3, 20, 0, 0, 0, time.Local))
	ctx := context.Background()
	e.Handle(ctx, core.Event{Kind: "media.play", Subject: "tv2"}) // another TV
	e.Handle(ctx, core.Event{Kind: "media.pause", Subject: "tv1"})
	e.Handle(ctx, core.Event{Kind: "media.play", Subject: "tv1"})
	e.wg.Wait()
	if rec.count() != 1 || rec.steps[0].EntityID != "hue:light:1" {
		t.Fatalf("steps run: %+v", rec.steps)
	}
	e.Handle(ctx, core.Event{Kind: "media.play", Subject: "tv1"}) // within the cooldown
	e.wg.Wait()
	if rec.count() != 1 {
		t.Fatalf("ran again within the cooldown")
	}
}

func TestDeviceTriggers(t *testing.T) {
	on := config.AutomationTrigger{Type: "device", Device: "d", State: "on"}
	ev := func(data map[string]any) core.Event {
		return core.Event{Kind: "home.changed", Subject: "d", Data: data}
	}
	if !Matches(on, ev(map[string]any{"changed": []string{"on"}, "on": true}), nil) {
		t.Error("turned on should match")
	}
	if Matches(on, ev(map[string]any{"changed": []string{"room"}, "on": true}), nil) {
		t.Error("a room change is not turning on")
	}
	if Matches(on, ev(map[string]any{"changed": []any{"on"}, "on": false}), nil) {
		t.Error("turned off is not on")
	}
	open := config.AutomationTrigger{Type: "device", Device: "d", State: "Open"}
	if !Matches(open, ev(map[string]any{"changed": []string{"state"}, "state": "open"}), nil) {
		t.Error("state should match without case")
	}
	hot := config.AutomationTrigger{Type: "device", Device: "d", Above: num(25)}
	if Matches(hot, ev(map[string]any{"changed": []string{"value"}, "value": 26.0}), nil) {
		t.Error("no earlier reading: should not fire")
	}
	if !Matches(hot, ev(map[string]any{"changed": []string{"value"}, "value": 26.0}), num(24)) {
		t.Error("crossing 25 should fire")
	}
	if Matches(hot, ev(map[string]any{"changed": []string{"value"}, "value": 27.0}), num(26)) {
		t.Error("already above: should not fire again")
	}
	bell := config.AutomationTrigger{Type: "doorbell"}
	if !Matches(bell, core.Event{Kind: "home.chime", Subject: "nest:x"}, nil) || Matches(bell, core.Event{Kind: "home.motion"}, nil) {
		t.Error("doorbell matches chime only")
	}
}

func TestReadingsAreTrackedAcrossEvents(t *testing.T) {
	a := dimLiving(config.AutomationTrigger{Type: "device", Device: "temp", Above: num(25)})
	e, rec := engine([]config.Automation{a}, nil, time.Now())
	for _, v := range []float64{22, 24, 26, 27} {
		e.Handle(context.Background(), core.Event{Kind: "home.changed", Subject: "temp", Data: map[string]any{"changed": []string{"value"}, "value": v}})
	}
	e.wg.Wait()
	if rec.count() != 1 {
		t.Fatalf("ran %d times, want once", rec.count())
	}
}

func TestLimits(t *testing.T) {
	things := map[string]core.Thing{"tv": {ID: "tv", On: true}, "lamp": {ID: "lamp", On: false}}
	at := func(h, m int) time.Time { return time.Date(2026, 12, 3, h, m, 0, 0, time.Local) } // a Thursday
	e, _ := engine(nil, things, time.Now())
	cases := []struct {
		o    config.AutomationOnly
		now  time.Time
		want bool
	}{
		{config.AutomationOnly{}, at(3, 0), true},
		{config.AutomationOnly{From: "18:00", To: "23:00"}, at(20, 0), true},
		{config.AutomationOnly{From: "18:00", To: "23:00"}, at(23, 0), false},
		{config.AutomationOnly{From: "22:00", To: "06:00"}, at(2, 30), true},
		{config.AutomationOnly{From: "22:00", To: "06:00"}, at(12, 0), false},
		{config.AutomationOnly{Days: []int{4}}, at(12, 0), true},
		{config.AutomationOnly{Days: []int{0, 6}}, at(12, 0), false},
		{config.AutomationOnly{Device: "tv", State: "on"}, at(12, 0), true},
		{config.AutomationOnly{Device: "lamp", State: "on"}, at(12, 0), false},
		{config.AutomationOnly{Device: "gone", State: "off"}, at(12, 0), false},
	}
	for i, c := range cases {
		if got := e.allowed(c.o, c.now); got != c.want {
			t.Errorf("case %d: got %v", i, got)
		}
	}
}

func TestTimeTriggerRunsOncePerMinute(t *testing.T) {
	a := dimLiving(config.AutomationTrigger{Type: "time", At: "07:30"})
	now := time.Date(2026, 12, 3, 7, 30, 10, 0, time.Local)
	e, rec := engine([]config.Automation{a}, nil, now)
	e.Tick(context.Background())
	e.Tick(context.Background())
	e.wg.Wait()
	if rec.count() != 1 {
		t.Fatalf("ran %d times", rec.count())
	}
}

func TestNeverUnlocks(t *testing.T) {
	a := config.Automation{ID: "x", Name: "x", Enabled: true, When: config.AutomationTrigger{Type: "doorbell"},
		Do: []config.AutomationStep{{SceneStep: config.SceneStep{EntityID: "lock.front", Action: "on"}}}}
	var failed int
	var err error
	e, rec := engine([]config.Automation{a}, map[string]core.Thing{"lock.front": {ID: "lock.front", Kind: "lock"}}, time.Now())
	e.Report = func(_ config.Automation, f int, er error) { failed, err = f, er }
	e.Handle(context.Background(), core.Event{Kind: "home.chime"})
	e.wg.Wait()
	if rec.count() != 0 || failed != 1 || err == nil {
		t.Fatalf("unlock was not refused: ran %d, failed %d, %v", rec.count(), failed, err)
	}
}

func TestDelayAndStop(t *testing.T) {
	a := dimLiving(config.AutomationTrigger{Type: "doorbell"})
	a.Do[0].Delay = 60
	e, rec := engine([]config.Automation{a}, nil, time.Now())
	ctx, cancel := context.WithCancel(context.Background())
	e.Handle(ctx, core.Event{Kind: "home.chime"})
	cancel()
	e.wg.Wait()
	if rec.count() != 0 {
		t.Fatal("a delayed step ran after the automation was stopped")
	}
}

func TestCheck(t *testing.T) {
	good := dimLiving(config.AutomationTrigger{Type: "media", State: "play"})
	if err := Check(good); err != nil {
		t.Fatal(err)
	}
	bad := []func(*config.Automation){
		func(a *config.Automation) { a.Name = " " },
		func(a *config.Automation) { a.When = config.AutomationTrigger{Type: "media", State: "rewind"} },
		func(a *config.Automation) { a.When = config.AutomationTrigger{Type: "device", Device: "d"} },
		func(a *config.Automation) { a.When = config.AutomationTrigger{Type: "time", At: "25:00"} },
		func(a *config.Automation) { a.When = config.AutomationTrigger{Type: "rain"} },
		func(a *config.Automation) { a.Only.From = "7" },
		func(a *config.Automation) { a.Only.Days = []int{7} },
		func(a *config.Automation) { a.Only.Device = "x" },
		func(a *config.Automation) { a.Do = nil },
		func(a *config.Automation) {
			a.Do = []config.AutomationStep{{SceneStep: config.SceneStep{EntityID: "x", Action: "explode"}}}
		},
		func(a *config.Automation) { a.Do[0].Value = num(500) },
		func(a *config.Automation) { a.Do[0].Delay = 4000 },
		func(a *config.Automation) {
			a.Do = []config.AutomationStep{{SceneStep: config.SceneStep{EntityID: "aurascene:1", Action: "off"}}}
		},
	}
	for i, f := range bad {
		a := dimLiving(config.AutomationTrigger{Type: "media", State: "play"})
		a.Do = append([]config.AutomationStep(nil), a.Do...)
		f(&a)
		if Check(a) == nil {
			t.Errorf("case %d was accepted", i)
		}
	}
}
