package home

// AuraCore's own scenes: made on the admin page from any device AuraCore knows, independent of Home
// Assistant and Hue. A scene is a list of steps run together; it shows up with the other scenes
// (quick scenes, cinema mode, the apps).

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// ScenePrefix starts the id of an AuraCore scene.
const ScenePrefix = "aurascene:"

func scenePart(scenes []config.AuraScene, snap *Snapshot) {
	snap.AuraScenes = []config.AuraScene{}
	for _, sc := range scenes {
		snap.AuraScenes = append(snap.AuraScenes, sc)
		snap.Scenes = append(snap.Scenes, Device{ID: ScenePrefix + sc.ID, Name: sc.Name, Room: sc.Room, Kind: "scene", State: "scening", Available: true, Custom: true})
	}
}

// sceneDo runs a scene's steps at the same time. It fails only if every step failed; otherwise it reports
// how many did not work.
func (s *Service) sceneDo(ctx context.Context, a Action) error {
	switch a.Action {
	case "activate", "on", "toggle":
	default:
		return ErrBadArgs
	}
	id := strings.TrimPrefix(a.EntityID, ScenePrefix)
	var scene *config.AuraScene
	for _, sc := range s.settings().Scenes {
		if sc.ID == id {
			scene = &sc
			break
		}
	}
	if scene == nil {
		return ErrBadArgs
	}
	ctx, cancel := context.WithTimeout(ctx, 30*time.Second)
	defer cancel()
	var wg sync.WaitGroup
	errs := make([]error, len(scene.Steps))
	for i, st := range scene.Steps {
		if strings.HasPrefix(st.EntityID, ScenePrefix) {
			continue // no scene inside a scene
		}
		wg.Add(1)
		go func(i int, st config.SceneStep) {
			defer wg.Done()
			errs[i] = s.Do(ctx, Action{EntityID: st.EntityID, Action: st.Action, Value: st.Value, Option: st.Option})
		}(i, st)
	}
	wg.Wait()
	failed := 0
	var first error
	for _, err := range errs {
		if err != nil {
			failed++
			if first == nil {
				first = err
			}
		}
	}
	switch {
	case failed == 0:
		return nil
	case failed == len(scene.Steps):
		return first
	default:
		return fmt.Errorf("%d of %d steps did not work: %w", failed, len(scene.Steps), first)
	}
}

// SceneActions are the actions a step may use, with the value range they take.
var SceneActions = map[string][2]float64{
	"on": {}, "off": {}, "activate": {}, "mode": {},
	"brightness": {1, 100}, "temperature": {5, 35}, "volume": {0, 100},
}

// CheckScene validates a scene before it is saved.
func CheckScene(sc config.AuraScene) error {
	if n := len([]rune(strings.TrimSpace(sc.Name))); n == 0 || n > 60 {
		return errors.New("give the scene a name (at most 60 characters)")
	}
	if len(sc.Steps) == 0 || len(sc.Steps) > 60 {
		return errors.New("a scene needs between 1 and 60 steps")
	}
	for _, st := range sc.Steps {
		r, ok := SceneActions[st.Action]
		if !ok || st.EntityID == "" || len(st.EntityID) > 200 || strings.HasPrefix(st.EntityID, ScenePrefix) {
			return fmt.Errorf("step %q %q is not allowed", st.EntityID, st.Action)
		}
		if r[1] > 0 && (st.Value == nil || *st.Value < r[0] || *st.Value > r[1]) {
			return fmt.Errorf("%s needs a value between %g and %g", st.Action, r[0], r[1])
		}
		if st.Action == "mode" && st.Option == "" {
			return errors.New("mode needs an option")
		}
	}
	return nil
}

// Capture turns the devices' current state into scene steps ("save as it is now"). Locks are only ever
// captured as locked, so a scene never unlocks a door.
func Capture(devices []Device, ids []string) []config.SceneStep {
	want := map[string]bool{}
	for _, id := range ids {
		want[id] = true
	}
	var out []config.SceneStep
	num := func(v float64) *float64 { return &v }
	for _, d := range devices {
		if !want[d.ID] || !d.Available {
			continue
		}
		switch d.Kind {
		case "light":
			switch {
			case d.On && d.Dimmable && d.Brightness != nil && *d.Brightness > 0:
				out = append(out, config.SceneStep{EntityID: d.ID, Action: "brightness", Value: num(float64(*d.Brightness))})
			case d.On:
				out = append(out, config.SceneStep{EntityID: d.ID, Action: "on"})
			default:
				out = append(out, config.SceneStep{EntityID: d.ID, Action: "off"})
			}
		case "switch", "fan", "cover", "media":
			act := "off"
			if d.On {
				act = "on"
			}
			out = append(out, config.SceneStep{EntityID: d.ID, Action: act})
		case "climate":
			if !d.On && d.Modes != nil {
				out = append(out, config.SceneStep{EntityID: d.ID, Action: "off"})
				continue
			}
			if d.Mode != "" && d.Modes != nil {
				out = append(out, config.SceneStep{EntityID: d.ID, Action: "mode", Option: d.Mode})
			}
			if d.Target != nil {
				out = append(out, config.SceneStep{EntityID: d.ID, Action: "temperature", Value: num(*d.Target)})
			}
		case "lock":
			out = append(out, config.SceneStep{EntityID: d.ID, Action: "off"})
		}
	}
	return out
}
