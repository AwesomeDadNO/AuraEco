package media

// What Aura apps pick when a film starts: the version, the audio track and the subtitles, from the
// admin's playback settings. Apps can still let the viewer change it.

import (
	"slices"
	"strconv"
	"strings"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// langKey makes language codes comparable: "nor", "nob", "nb", "nn" and "no" are all Norwegian.
func langKey(s string) string {
	s = strings.ToLower(strings.TrimSpace(s))
	if i := strings.IndexAny(s, "-_"); i > 0 {
		s = s[:i]
	}
	s = normLang(s)
	switch s {
	case "nb", "nn":
		return "no"
	}
	return s
}

// SameLang reports whether two language codes mean the same language.
func SameLang(a, b string) bool { return a != "" && b != "" && langKey(a) == langKey(b) }

// LangFromLocale turns a TMDB language ("nb-NO") into a language code ("no").
func LangFromLocale(l string) string {
	if l == "" {
		return "en"
	}
	return langKey(l)
}

// CountryFromLocale turns "nb-NO" into "NO" (US when there is no region).
func CountryFromLocale(l string) string {
	if i := strings.IndexAny(l, "-_"); i > 0 && len(l) > i+1 {
		return strings.ToUpper(l[i+1:])
	}
	return "US"
}

var qualityRank = map[string]int{"2160p": 4, "1080p": 3, "720p": 2, "576p": 1, "480p": 0}

// OrderVersions puts the preferred version of a film first: the chosen quality if there is one,
// otherwise the best.
func OrderVersions(files []*File, quality string) []*File {
	out := slices.Clone(files)
	want, exact := qualityRank[quality]
	slices.SortStableFunc(out, func(a, b *File) int {
		ra, rb := qualityRank[a.Quality], qualityRank[b.Quality]
		if exact {
			if (ra == want) != (rb == want) {
				if ra == want {
					return -1
				}
				return 1
			}
			// Otherwise the closest below the wish, so a 1080p TV does not get 2160p.
			if (ra <= want) != (rb <= want) {
				if ra <= want {
					return -1
				}
				return 1
			}
		}
		return rb - ra
	})
	return out
}

// Choice is what plays by default: an audio track (index among the file's audio tracks, -1 for the
// file's own default) and subtitles ("" for none, a subtitle file id, or "embedded:N").
type Choice struct {
	Audio    int    `json:"audio"`
	Subtitle string `json:"subtitle"`
}

// Choose picks the audio and subtitles for f. subLang is the subtitle language to use (already defaulted).
func Choose(f *File, p config.MediaPlayback, subLang string) Choice {
	c := Choice{Audio: -1}
	audioLang := ""
	if p.AudioLang != "" {
		for i, a := range f.Probe.Audio {
			if SameLang(a.Lang, p.AudioLang) {
				c.Audio, audioLang = i, a.Lang
				break
			}
		}
	}
	if audioLang == "" && len(f.Probe.Audio) > 0 {
		audioLang = f.Probe.Audio[0].Lang
		for _, a := range f.Probe.Audio {
			if a.Default {
				audioLang = a.Lang
				break
			}
		}
	}
	mode := p.SubtitleMode
	if mode == "" {
		mode = "auto"
	}
	if mode == "off" {
		return c
	}
	understood := SameLang(audioLang, subLang) || SameLang(audioLang, p.AudioLang)
	forcedOnly := mode == "forced" || (mode == "auto" && understood)
	if mode == "auto" && audioLang == "" {
		forcedOnly = true // unknown audio language: do not cover the picture with full subtitles
	}
	pick := func(forced bool) string {
		for _, sb := range f.Subs {
			if SameLang(sb.Lang, subLang) && sb.Forced == forced {
				return sb.ID
			}
		}
		for i, sb := range f.Probe.Subtitles {
			if SameLang(sb.Lang, subLang) && sb.Forced == forced && sb.Codec != "pgs" && sb.Codec != "vobsub" {
				return "embedded:" + strconv.Itoa(i)
			}
		}
		for i, sb := range f.Probe.Subtitles { // picture subtitles only when nothing else exists
			if SameLang(sb.Lang, subLang) && sb.Forced == forced {
				return "embedded:" + strconv.Itoa(i)
			}
		}
		return ""
	}
	if forcedOnly {
		c.Subtitle = pick(true)
		return c
	}
	if c.Subtitle = pick(false); c.Subtitle == "" {
		c.Subtitle = pick(true)
	}
	return c
}
