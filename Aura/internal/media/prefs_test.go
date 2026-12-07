package media

import (
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

func TestRatings(t *testing.T) {
	m := &Meta{Ratings: map[string]string{"NO": "12", "US": "PG-13"}}
	if a, ok := m.AgeLimit("NO"); !ok || a != 12 {
		t.Fatalf("NO: %d %v", a, ok)
	}
	if a, ok := m.AgeLimit("SE"); !ok || a != 13 {
		t.Fatalf("fallback to US: %d %v", a, ok)
	}
	for r, want := range map[string]int{"A": 0, "6": 6, "15": 15, "TV-MA": 17, "TV-Y7": 7, "R": 17, "FSK 16": 16} {
		if a, ok := parseRating(r); !ok || a != want {
			t.Errorf("%s: %d %v", r, a, ok)
		}
	}
	if _, ok := parseRating("NR"); ok {
		t.Error("NR is not a rating")
	}
	if _, ok := (*Meta)(nil).AgeLimit("NO"); ok {
		t.Error("nil meta has no rating")
	}
}

func TestChoose(t *testing.T) {
	f := &File{
		Probe: Probe{Audio: []TrackInfo{{Lang: "eng", Default: true}, {Lang: "nor"}},
			Subtitles: []TrackInfo{{Lang: "nor", Codec: "pgs"}, {Lang: "nor", Codec: "srt"}}},
		Subs: []Subtitle{{ID: "forced-no", Lang: "no", Forced: true}},
	}
	// English audio, Norwegian viewer: full Norwegian subtitles, the text track before the picture one.
	if c := Choose(f, config.MediaPlayback{}, "no"); c.Audio != -1 || c.Subtitle != "embedded:1" {
		t.Fatalf("auto: %+v", c)
	}
	// Norwegian audio chosen: only forced subtitles.
	if c := Choose(f, config.MediaPlayback{AudioLang: "nb"}, "no"); c.Audio != 1 || c.Subtitle != "forced-no" {
		t.Fatalf("norwegian audio: %+v", c)
	}
	if c := Choose(f, config.MediaPlayback{SubtitleMode: "off"}, "no"); c.Subtitle != "" {
		t.Fatalf("off: %+v", c)
	}
	if c := Choose(f, config.MediaPlayback{SubtitleMode: "forced"}, "no"); c.Subtitle != "forced-no" {
		t.Fatalf("forced: %+v", c)
	}
}

func TestOrderVersions(t *testing.T) {
	a, b, c := &File{Quality: "2160p"}, &File{Quality: "1080p"}, &File{Quality: "720p"}
	if got := OrderVersions([]*File{c, b, a}, ""); got[0] != a {
		t.Fatal("best first")
	}
	if got := OrderVersions([]*File{a, c, b}, "1080p"); got[0] != b || got[1] != c {
		t.Fatalf("1080p wish: %v %v", got[0].Quality, got[1].Quality)
	}
}
