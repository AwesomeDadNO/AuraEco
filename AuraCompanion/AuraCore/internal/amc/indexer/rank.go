package indexer

import (
	"math"
	"sort"
	"strings"
	"unicode"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/library"
)

// AlbumQuery is the search text used to find an album.
func AlbumQuery(artist, album string) string {
	if isVarious(artist) {
		return album
	}
	return strings.TrimSpace(artist + " " + album)
}

// Matching returns the releases that look like this album, best first:
// every word of the artist and album must be in the title, lossless beats
// lossy, and more seeders beat fewer. Discographies and releases with no
// seeders are left out.
func Matching(releases []Release, artist, album string) []Release {
	need := words(album)
	if !isVarious(artist) {
		need = append(need, words(artist)...)
	}
	if len(need) == 0 {
		return nil
	}
	bundle := false
	for _, w := range words(album) {
		bundle = bundle || bundleWords[w]
	}

	type scored struct {
		r Release
		s float64
	}
	var hits []scored
	for _, r := range releases {
		have := map[string]bool{}
		tw := words(r.Title)
		for _, w := range tw {
			have[w] = true
		}
		ok := r.Seeders > 0
		for _, w := range need {
			ok = ok && have[w]
		}
		if !ok {
			continue
		}
		if !bundle {
			for _, w := range tw {
				if bundleWords[w] {
					ok = false
				}
			}
		}
		if !ok || r.Size > 6<<30 {
			continue
		}
		// Seeders matter until there are enough for a quick download;
		// after that the format decides.
		s := min(math.Log2(float64(r.Seeders)+1), 5)
		f := r.Format
		if f == "" {
			f = GuessFormat(r.Title)
		}
		switch {
		case f == "FLAC":
			s += 5
		case f == "FLAC 24-bit":
			s += 4
		case f == "MP3 320" || f == "MP3 V0":
			s += 2
		case f != "":
			s++
		}
		// Fewer extra words = closer to just "Artist - Album".
		s -= float64(max(len(tw)-len(need)-4, 0)) * 0.1
		hits = append(hits, scored{r, s})
	}
	sort.SliceStable(hits, func(i, j int) bool { return hits[i].s > hits[j].s })
	out := make([]Release, len(hits))
	for i, h := range hits {
		out[i] = h.r
	}
	return out
}

var bundleWords = map[string]bool{"discography": true, "diskografi": true, "collection": true, "anthology": true, "box": true, "albums": true}

func isVarious(artist string) bool {
	a := library.Fold(strings.TrimSpace(artist))
	return a == "" || a == "various artists" || a == "various"
}

// words splits s into folded words of letters and digits, dropping
// "the", "and" and one-letter words that titles often leave out.
func words(s string) []string {
	f := strings.FieldsFunc(library.Fold(s), func(r rune) bool { return !unicode.IsLetter(r) && !unicode.IsDigit(r) })
	out := f[:0]
	for _, w := range f {
		if len([]rune(w)) > 1 && w != "the" && w != "and" {
			out = append(out, w)
		}
	}
	return out
}
