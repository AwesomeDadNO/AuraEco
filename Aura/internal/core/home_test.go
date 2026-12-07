package core

import (
	"context"
	"testing"
	"time"
)

// kinds lists the logged events, oldest first, as kind:subject.
func kinds(t *testing.T, l *Log) []string {
	t.Helper()
	all, err := l.Query(context.Background(), Filter{})
	if err != nil {
		t.Fatal(err)
	}
	out := make([]string, len(all))
	for i, e := range all {
		out[len(all)-1-i] = e.Kind + ":" + e.Subject
	}
	return out
}

func TestHomeModelReportsWhatChanged(t *testing.T) {
	l := testLog(t)
	now := time.Date(2026, 12, 2, 18, 0, 0, 0, time.UTC)
	h, err := NewHome(l.db, l)
	if err != nil {
		t.Fatal(err)
	}
	h.now = func() time.Time { return now }
	temp := func(v float64) *float64 { return &v }

	lamp := Thing{ID: "hue:light:1", Name: "Taklampe", Kind: "light", Room: "Stue", Available: true}
	sensor := Thing{ID: "sensor.stue", Name: "Temperatur", Kind: "sensor", Room: "Stue", Available: true, Value: temp(21.0), Unit: "°C"}
	h.Report("hue", []Thing{lamp})
	h.Report("homeassistant", []Thing{sensor})
	h.Report("hue", []Thing{lamp}) // nothing changed: nothing logged

	lamp.On = true
	now = now.Add(time.Minute)
	h.Report("hue", []Thing{lamp})
	sensor.Value = temp(21.5) // within ten minutes of the last reading: not logged yet
	h.Report("homeassistant", []Thing{sensor})
	now = now.Add(11 * time.Minute)
	sensor.Value = temp(22.0)
	h.Report("homeassistant", []Thing{sensor})

	want := []string{"home.added:hue:light:1", "home.added:sensor.stue", "home.changed:hue:light:1", "home.changed:sensor.stue"}
	if got := kinds(t, l); len(got) != len(want) || got[2] != want[2] || got[3] != want[3] {
		t.Fatalf("events %v, want %v", got, want)
	}
	last, _ := l.Query(context.Background(), Filter{Limit: 1})
	if last[0].Data["value"] != 22.0 || last[0].Room != "Stue" {
		t.Fatalf("sensor event: %+v", last[0])
	}

	// A restart: the saved model is loaded, the same devices are not "added" again.
	h2, _ := NewHome(l.db, l)
	h2.now = h.now
	h2.Report("hue", []Thing{lamp})
	if got := kinds(t, l); len(got) != 4 {
		t.Fatalf("after restart: %v", got)
	}
	if len(h2.Things()) != 2 || h2.Rooms()[0] != "Stue" {
		t.Fatalf("model after restart: %+v", h2.Things())
	}

	// The lamp drops out (Hue bridge off): unavailable first, removed after a day.
	h2.Report("hue", nil)
	now = now.Add(25 * time.Hour)
	h2.Report("hue", nil)
	got := kinds(t, l)
	if got[len(got)-2] != "home.changed:hue:light:1" || got[len(got)-1] != "home.removed:hue:light:1" {
		t.Fatalf("missing lamp: %v", got)
	}
	if len(h2.Things()) != 1 {
		t.Fatalf("lamp still in the model: %+v", h2.Things())
	}
}
