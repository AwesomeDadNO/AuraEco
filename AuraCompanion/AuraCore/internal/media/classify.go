// Package media is AuraMediaManager: it reads the folders it is pointed at, works out what each video is
// (film, series episode, home video, music video), fetches posters and descriptions from TMDB, serves the
// files to Aura apps, and can tidy the files into a folder structure.
package media

import (
	"path"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// Kind is what a file is.
type Kind string

const (
	Movie      Kind = "movie"
	Episode    Kind = "episode"
	HomeVideo  Kind = "home"
	MusicVideo Kind = "music_video"
	Extra      Kind = "extra" // trailers, featurettes, deleted scenes: kept, not listed
	Other      Kind = "other" // could not tell; shown under "Unsorted"
)

// Folder kinds an admin can give a folder ("auto" works it out per file).
var FolderKinds = []string{"auto", "movies", "series", "home", "music_videos"}

// Guess is what the file and folder names say about a file.
type Guess struct {
	Kind       Kind      `json:"kind"`
	Title      string    `json:"title"`                 // film, episode, home video or song title
	Year       int       `json:"year,omitempty"`        // films and series
	Show       string    `json:"show,omitempty"`        // episodes
	Season     int       `json:"season,omitempty"`      // episodes; 0 is specials
	Episode    int       `json:"episode,omitempty"`     // episodes
	EpisodeEnd int       `json:"episode_end,omitempty"` // double episodes (S01E01E02)
	Artist     string    `json:"artist,omitempty"`      // music videos
	Date       time.Time `json:"date,omitzero"`         // home videos: when it was filmed, from the name
	Quality    string    `json:"quality,omitempty"`     // 2160p, 1080p, 720p, 480p
	Edition    string    `json:"edition,omitempty"`     // Extended, Director's Cut …
	TMDBID     int       `json:"tmdb_id,omitempty"`     // from an .nfo file or the admin's correction
	Sure       bool      `json:"sure"`                  // a clear pattern matched (episode code, year, camera name)
}

var (
	videoExts = map[string]string{
		".mkv": "video/x-matroska", ".mp4": "video/mp4", ".m4v": "video/mp4", ".mov": "video/quicktime",
		".avi": "video/x-msvideo", ".wmv": "video/x-ms-wmv", ".webm": "video/webm", ".ts": "video/mp2t",
		".m2ts": "video/mp2t", ".mts": "video/mp2t", ".mpg": "video/mpeg", ".mpeg": "video/mpeg",
		".flv": "video/x-flv", ".3gp": "video/3gpp", ".ogv": "video/ogg", ".vob": "video/mpeg",
	}

	reSxE     = regexp.MustCompile(`(?i)(?:^|[^a-z0-9])s(\d{1,2})[ ._-]?e(\d{1,3})(?:[ ._-]?-?[ ._-]?e(\d{1,3}))?(?:[^0-9]|$)`)
	reNxN     = regexp.MustCompile(`(?i)(?:^|[^a-z0-9])(\d{1,2})x(\d{2,3})(?:[^0-9p]|$)`)
	reLong    = regexp.MustCompile(`(?i)(?:season|sesong|staffel|saison|temporada)[ ._-]*(\d{1,2})[ ._-]*(?:episode|episod|folge|[ée]pisode|ep\.?|e)[ ._-]*(\d{1,3})`)
	reSeason  = regexp.MustCompile(`(?i)^(?:season|sesong|staffel|saison|temporada|series|serie|s)[ ._-]*(\d{1,2})(?:[^0-9].*)?$`)
	reSpecial = regexp.MustCompile(`(?i)^(?:specials?|spesial|extras? episodes)$`)
	reEpOnly  = regexp.MustCompile(`(?i)^(?:e|ep|episode|episod|del|part)?[ ._-]*(\d{1,3})(?:[^0-9]|$)`)
	reYear    = regexp.MustCompile(`(?:^|[^0-9])((?:19|20)\d\d)(?:[^0-9]|$)`)
	reBracket = regexp.MustCompile(`\[[^\]]*\]|\{[^}]*\}`)
	reSpaces  = regexp.MustCompile(`\s+`)
	reQuality = regexp.MustCompile(`(?i)(?:^|[^0-9a-z])(2160p|4k|uhd|1080[pi]|720p|576p|480p|sd)(?:[^0-9a-z]|$)`)

	// Camera, phone and screen-recorder file names.
	reCamera  = regexp.MustCompile(`(?i)^(?:img|vid|mvi|mov|dsc|dscf|dji|gopr|gp\d\d|g[hx]\d\d|pxl|mah|cimg|sam|hpim|clip|mvc|m2u|00\d\d\d)[_ -]?\d{3,}`)
	reDated   = regexp.MustCompile(`^(?:(?:vid|pxl|img|video|signal|whatsapp video|screen recording|skjermopptak|bildschirmaufnahme)[ _-]*)?((?:19|20)\d\d)[-_. ]?(\d\d)[-_. ]?(\d\d)(?:[ _.T-]*(\d\d)[-_.:h ]?(\d\d)[-_.:m ]?(\d\d))?`)
	reHomeDir = regexp.MustCompile(`(?i)^(?:home ?videos?|hjemme ?videoer|hjemmevideo(?:er)?|familie(?:video)?|family(?: videos?)?|kamera|camera|camera roll|dcim|phone videos?|mobil(?:video)?|ferie(?:r)?|holidays?|privat|private)$`)
	reMVDir   = regexp.MustCompile(`(?i)^(?:music ?videos?|musikk ?videoer|musikkvideo(?:er)?|musikvideos?|clips musicaux|videoclips?)$`)
	reMVName  = regexp.MustCompile(`(?i)\b(?:official (?:music |lyric )?video|music video|lyric video|official audio|offisiell (?:musikk)?video|vevo)\b`)
	reExtra   = regexp.MustCompile(`(?i)(?:^|[ ._-])(?:trailer|teaser|featurette|behind[ ._-]the[ ._-]scenes|deleted[ ._-]scenes?|making[ ._-]of|interview|bonus|extras?|sample)(?:[ ._-]|$)`)
	reExtraDr = regexp.MustCompile(`(?i)^(?:extras?|featurettes?|trailers?|behind the scenes|deleted scenes|interviews?|bonus|samples?|shorts|other)$`)
	reEdition = regexp.MustCompile(`(?i)\b(extended(?: cut| edition)?|director'?s cut|unrated|theatrical(?: cut)?|ultimate edition|special edition|remastered|imax)\b`)

	reSeasonTag = regexp.MustCompile(`(?i)[ ._-]s\d{1,2}(?:[ ._-]|$)|[ ._-](?:season|sesong)[ ._-]?\d`)
	reMVParen   = regexp.MustCompile(`(?i)\((?:[^)]*(?:official|video|audio|lyric|vevo|hd|4k|remaster)[^)]*)\)`)

	// Release tags that end a title.
	junk = map[string]bool{
		"2160p": true, "1080p": true, "1080i": true, "720p": true, "576p": true, "480p": true, "4k": true, "uhd": true,
		"bluray": true, "blu-ray": true, "bdrip": true, "brrip": true, "bdremux": true, "remux": true, "webrip": true,
		"web-dl": true, "webdl": true, "web": true, "hdtv": true, "pdtv": true, "dvdrip": true, "dvdscr": true, "dvd": true,
		"hdrip": true, "x264": true, "x265": true, "h264": true, "h265": true, "h.264": true, "h.265": true, "hevc": true,
		"avc": true, "xvid": true, "divx": true, "hdr": true, "hdr10": true, "dv": true, "dolby": true, "atmos": true,
		"aac": true, "ac3": true, "eac3": true, "dts": true, "dd5": true, "ddp5": true, "truehd": true, "10bit": true,
		"8bit": true, "proper": true, "repack": true, "internal": true, "limited": true, "multi": true, "nordic": true,
		"norwegian": true, "norsk": true, "swesub": true, "nosub": true, "subbed": true, "dubbed": true, "complete": true,
		"amzn": true, "nf": true, "dsnp": true, "hmax": true, "atvp": true, "hulu": true, "nrk": true, "tv2": true,
		"extended": true, "unrated": true, "remastered": true, "imax": true, "readnfo": true, "hc": true, "cam": true,
	}
)

// IsVideo reports whether name has a video file extension.
func IsVideo(name string) bool { _, ok := videoExts[strings.ToLower(path.Ext(name))]; return ok }

// MimeType is the Content-Type for a video file.
func MimeType(name string) string {
	if m, ok := videoExts[strings.ToLower(path.Ext(name))]; ok {
		return m
	}
	return "application/octet-stream"
}

// Classify works out what the file at rel (a path relative to its library folder, with "/") is.
// folderKind is the library folder's kind; anything but "auto" decides the kind outright.
func Classify(rel, folderKind string) Guess {
	rel = strings.Trim(strings.ReplaceAll(rel, "\\", "/"), "/")
	dirs := strings.Split(rel, "/")
	file := dirs[len(dirs)-1]
	dirs = dirs[:len(dirs)-1]
	base := strings.TrimSuffix(file, path.Ext(file))

	g := Guess{Quality: quality(rel)}
	if m := reEdition.FindStringSubmatch(spaced(base)); m != nil {
		g.Edition = titleCase(m[1])
	}

	switch folderKind {
	case "movies":
		return movieGuess(base, dirs, g)
	case "series":
		if e, ok := episodeGuess(base, dirs, g, true); ok {
			return e
		}
		g.Kind, g.Title = Other, cleanTitle(base)
		return g
	case "home":
		return homeGuess(base, dirs, g)
	case "music_videos":
		return musicVideoGuess(base, g)
	}

	// Extras and samples, by name or folder.
	if reExtra.MatchString(spaced(base)) || anyDir(dirs, reExtraDr) {
		g.Kind, g.Title = Extra, cleanTitle(base)
		return g
	}
	if e, ok := episodeGuess(base, dirs, g, false); ok {
		return e
	}
	if anyDir(dirs, reMVDir) || reMVName.MatchString(spaced(base)) {
		return musicVideoGuess(base, g)
	}
	if reCamera.MatchString(base) || reDated.MatchString(strings.ToLower(base)) || anyDir(dirs, reHomeDir) {
		return homeGuess(base, dirs, g)
	}
	return movieGuess(base, dirs, g)
}

func anyDir(dirs []string, re *regexp.Regexp) bool {
	for _, d := range dirs {
		if re.MatchString(strings.TrimSpace(d)) {
			return true
		}
	}
	return false
}

func quality(s string) string {
	m := reQuality.FindAllStringSubmatch(s, -1)
	if m == nil {
		return ""
	}
	switch q := strings.ToLower(m[len(m)-1][1]); q {
	case "4k", "uhd", "2160p":
		return "2160p"
	case "1080i":
		return "1080p"
	case "sd":
		return "480p"
	default:
		return q
	}
}

// spaced turns dots and underscores (common in release names) into spaces.
func spaced(s string) string {
	s = strings.NewReplacer("_", " ").Replace(s)
	// Dots between words are separators, but keep them in abbreviations like "S.H.I.E.L.D." and "Mr. Robot".
	if strings.Count(s, ".") >= 2 && !strings.Contains(s, " ") {
		s = strings.ReplaceAll(s, ".", " ")
	}
	return s
}

// cleanTitle turns "The.Matrix.1080p.BluRay.x264-GRP" into "The Matrix".
func cleanTitle(s string) string {
	s = reBracket.ReplaceAllString(spaced(s), " ")
	words := strings.Fields(s)
	out := words[:0]
	for _, w := range words {
		lw := strings.ToLower(strings.Trim(w, "()-,"))
		if junk[lw] || reQuality.MatchString(" "+lw+" ") {
			break
		}
		out = append(out, w)
	}
	s = strings.Join(out, " ")
	s = strings.TrimSpace(strings.Trim(s, " -_.,()"))
	// A release group glued on with a dash at the end ("Title-GRP") is dropped only after junk, above.
	return reSpaces.ReplaceAllString(s, " ")
}

// splitYear finds the release year: the last year in the name that is not at the very start (so "2012 (2009)"
// is the film 2012 from 2009, and "Blade Runner 2049 (2017)" keeps 2049 in the title).
func splitYear(s string) (string, int) {
	s = reBracket.ReplaceAllString(spaced(s), " ")
	locs := reYear.FindAllStringSubmatchIndex(s, -1)
	for i := len(locs) - 1; i >= 0; i-- {
		start, end := locs[i][2], locs[i][3]
		if strings.TrimSpace(strings.Trim(s[:start], " ([-_.")) == "" {
			continue
		}
		y, _ := strconv.Atoi(s[start:end])
		if y > time.Now().Year()+1 {
			continue
		}
		// The title is what comes before the year, as long as only release tags follow it.
		return cleanTitle(s[:start]), y
	}
	return cleanTitle(s), 0
}

func movieGuess(base string, dirs []string, g Guess) Guess {
	g.Kind = Movie
	title, year := splitYear(base)
	// Release folders often hold a file with a meaningless name ("grp-tmx.mkv"); the folder then names the film.
	if len(dirs) > 0 {
		parent := dirs[len(dirs)-1]
		if pt, py := splitYear(parent); py > 0 && (year == 0 || len(title) < 3 || !strings.Contains(fold(base), fold(pt))) {
			if year == 0 || fold(pt) != fold(title) {
				title, year = pt, py
			}
		}
	}
	g.Title, g.Year, g.Sure = title, year, year > 0
	if g.Title == "" {
		g.Title = strings.TrimSpace(spaced(base)) // a film named only by release tags: keep the name as it is
	}
	return g
}

// episodeGuess reads S01E02, 1x02, "Season 1 Episode 2", or a "Season 1" folder with a numbered file.
// loose accepts a bare episode number in a season folder even without one (used for "series" folders).
func episodeGuess(base string, dirs []string, g Guess, loose bool) (Guess, bool) {
	name := spaced(base)
	g.Kind = Episode
	var idx []int
	switch {
	case reSxE.MatchString(name):
		m := reSxE.FindStringSubmatchIndex(name)
		g.Season, g.Episode = atoi(name[m[2]:m[3]]), atoi(name[m[4]:m[5]])
		if m[6] >= 0 {
			g.EpisodeEnd = atoi(name[m[6]:m[7]])
		}
		idx = m
	case reLong.MatchString(name):
		m := reLong.FindStringSubmatchIndex(name)
		g.Season, g.Episode = atoi(name[m[2]:m[3]]), atoi(name[m[4]:m[5]])
		idx = m
	case reNxN.MatchString(name) && !reYear.MatchString(name[reNxN.FindStringSubmatchIndex(name)[2]:]):
		m := reNxN.FindStringSubmatchIndex(name)
		g.Season, g.Episode = atoi(name[m[2]:m[3]]), atoi(name[m[4]:m[5]])
		idx = m
	default:
		// "Show/Season 2/05 - Title.mkv" or "Show/Season 2/Episode 5.mkv"
		season, ok := seasonDir(dirs)
		if !ok && !loose {
			return g, false
		}
		m := reEpOnly.FindStringSubmatch(strings.TrimSpace(name))
		if m == nil {
			return g, false
		}
		g.Season, g.Episode = season, atoi(m[1])
		if !ok {
			g.Season = 1
		}
		g.Title = cleanTitle(strings.TrimLeft(strings.TrimPrefix(strings.TrimSpace(name), m[0]), " -._"))
		g.Show, g.Year = showFromDirs(dirs)
		g.Sure = ok
		return g, g.Show != ""
	}
	g.Sure = true
	before := strings.TrimSpace(name[:idx[0]])
	after := name[idx[1]:]
	if c := name[idx[1]-1]; (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') {
		after = name[idx[1]-1:] // the pattern's closing character was the title's first letter
	}
	g.Title = cleanTitle(strings.TrimLeft(after, " -._"))
	if before != "" {
		g.Show, g.Year = splitYear(before)
	}
	if g.Show == "" {
		g.Show, g.Year = showFromDirs(dirs)
	}
	if g.Show == "" {
		return g, false
	}
	return g, true
}

func seasonDir(dirs []string) (int, bool) {
	if len(dirs) == 0 {
		return 0, false
	}
	d := strings.TrimSpace(dirs[len(dirs)-1])
	if reSpecial.MatchString(d) {
		return 0, true
	}
	if m := reSeason.FindStringSubmatch(spaced(d)); m != nil {
		return atoi(m[1]), true
	}
	return 0, false
}

// showFromDirs names the show from the nearest folder that is not a season folder.
func showFromDirs(dirs []string) (string, int) {
	for i := len(dirs) - 1; i >= 0; i-- {
		d := strings.TrimSpace(dirs[i])
		if reSeason.MatchString(spaced(d)) || reSpecial.MatchString(d) {
			continue
		}
		// A release folder for a whole season: "Show.Name.S02.1080p.WEB" → "Show Name".
		if m := reSeasonTag.FindStringIndex(spaced(d)); m != nil {
			d = spaced(d)[:m[0]]
		}
		return splitYear(d)
	}
	return "", 0
}

func homeGuess(base string, dirs []string, g Guess) Guess {
	g.Kind = HomeVideo
	g.Title = strings.TrimSpace(spaced(base))
	// Without a date in the name, a year in the folder name ("Sommer 2019") says when it was filmed.
	for i := len(dirs) - 1; i >= 0 && g.Year == 0; i-- {
		if m := reYear.FindStringSubmatch(dirs[i]); m != nil {
			g.Year = atoi(m[1])
		}
	}
	if m := reDated.FindStringSubmatch(strings.ToLower(base)); m != nil {
		y, mo, d := atoi(m[1]), atoi(m[2]), atoi(m[3])
		hh, mm, ss := atoi(m[4]), atoi(m[5]), atoi(m[6])
		if t := time.Date(y, time.Month(mo), d, hh, mm, ss, 0, time.Local); mo >= 1 && mo <= 12 && d >= 1 && d <= 31 && t.Year() == y {
			g.Date = t
			g.Sure = true
		}
	}
	if reCamera.MatchString(base) {
		g.Sure = true
	}
	// A folder that is not a generic camera folder makes a better title ("Sommer på Hvaler 2019").
	if len(dirs) > 0 && !reHomeDir.MatchString(strings.TrimSpace(dirs[len(dirs)-1])) && (reCamera.MatchString(base) || reDated.MatchString(strings.ToLower(base))) {
		g.Title = strings.TrimSpace(dirs[len(dirs)-1])
	}
	return g
}

func musicVideoGuess(base string, g Guess) Guess {
	g.Kind = MusicVideo
	s := reBracket.ReplaceAllString(spaced(base), " ")
	s = reMVParen.ReplaceAllString(s, " ")
	s = reMVName.ReplaceAllString(s, " ")
	if a, t, ok := strings.Cut(s, " - "); ok {
		g.Artist, g.Title, g.Sure = strings.TrimSpace(a), cleanTitle(t), true
	} else {
		g.Title = cleanTitle(s)
	}
	return g
}

func atoi(s string) int { n, _ := strconv.Atoi(s); return n }

func titleCase(s string) string {
	words := strings.Fields(strings.ToLower(s))
	for i, w := range words {
		words[i] = strings.ToUpper(w[:1]) + w[1:]
	}
	return strings.Join(words, " ")
}

// fold makes a key for comparing names: lowercase letters and digits only, accents removed.
func fold(s string) string {
	var b strings.Builder
	for _, r := range strings.ToLower(s) {
		switch {
		case r >= 'a' && r <= 'z', r >= '0' && r <= '9':
			b.WriteRune(r)
		case r == 'æ':
			b.WriteString("ae")
		case r == 'ø', r == 'ö', r == 'ó', r == 'ò', r == 'ô', r == 'õ':
			b.WriteRune('o')
		case r == 'å', r == 'ä', r == 'á', r == 'à', r == 'â', r == 'ã':
			b.WriteRune('a')
		case r == 'é', r == 'è', r == 'ê', r == 'ë':
			b.WriteRune('e')
		case r == 'ü', r == 'ú', r == 'ù', r == 'û':
			b.WriteRune('u')
		case r == 'í', r == 'ì', r == 'î', r == 'ï':
			b.WriteRune('i')
		case r == 'ñ':
			b.WriteRune('n')
		case r == 'ç':
			b.WriteRune('c')
		case r == 'ß':
			b.WriteString("ss")
		case r > 127 && r != ' ':
			b.WriteRune(r) // other scripts as they are
		}
	}
	return b.String()
}
