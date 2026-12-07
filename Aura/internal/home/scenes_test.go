package home

import (
	"context"
	"strings"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

func TestAuraScenes(t *testing.T) {
	v := 30.0
	scene := config.AuraScene{ID: "kveld", Name: "Kveld", Room: "Stue", Steps: []config.SceneStep{
		{EntityID: "light.sofa", Action: "brightness", Value: &v},
		{EntityID: "light.hall", Action: "off"},
		{EntityID: "scene.movie", Action: "activate"},
	}}
	if err := CheckScene(scene); err != nil {
		t.Fatal(err)
	}
	s, fake := newService(t, config.SmartHome{Enabled: true, APIKey: "good-token", Scenes: []config.AuraScene{scene}})
	snap := s.Snapshot(context.Background())
	var found *Device
	for i := range snap.Scenes {
		if snap.Scenes[i].ID == ScenePrefix+"kveld" {
			found = &snap.Scenes[i]
		}
	}
	if found == nil || !found.Custom || found.Room != "Stue" || len(snap.AuraScenes) != 1 {
		t.Fatalf("scene not in snapshot: %+v", snap.Scenes)
	}
	if err := s.Do(context.Background(), Action{EntityID: ScenePrefix + "kveld", Action: "activate"}); err != nil {
		t.Fatal(err)
	}
	fake.mu.Lock()
	got := strings.Join(fake.calls, "|")
	fake.mu.Unlock()
	for _, want := range []string{`/api/services/light/turn_on {"brightness_pct":30`, "/api/services/light/turn_off", "/api/services/scene/turn_on"} {
		if !strings.Contains(got, want) {
			t.Errorf("missing %s in %s", want, got)
		}
	}
	if err := s.Do(context.Background(), Action{EntityID: ScenePrefix + "nope", Action: "activate"}); err == nil {
		t.Fatal("unknown scene ran")
	}

	// Validation: no unlocking, no scenes inside scenes, values in range.
	bad := []config.AuraScene{
		{Name: "", Steps: scene.Steps},
		{Name: "x", Steps: []config.SceneStep{{EntityID: "lock.door", Action: "unlock"}}},
		{Name: "x", Steps: []config.SceneStep{{EntityID: ScenePrefix + "kveld", Action: "activate"}}},
		{Name: "x", Steps: []config.SceneStep{{EntityID: "light.a", Action: "brightness"}}},
	}
	for _, b := range bad {
		if CheckScene(b) == nil {
			t.Errorf("accepted %+v", b)
		}
	}

	// "Save as it is now": the sofa is on at 50 %, the hall is off; locks are only captured as locked.
	b := 50
	steps := Capture([]Device{
		{ID: "light.sofa", Kind: "light", On: true, Dimmable: true, Brightness: &b, Available: true},
		{ID: "light.hall", Kind: "light", Available: true},
		{ID: "lock.door", Kind: "lock", On: true, Available: true},
		{ID: "light.other", Kind: "light", On: true, Available: true},
	}, []string{"light.sofa", "light.hall", "lock.door"})
	if len(steps) != 3 || steps[0].Action != "brightness" || *steps[0].Value != 50 || steps[1].Action != "off" || steps[2].Action != "off" {
		t.Fatalf("capture: %+v", steps)
	}
}
