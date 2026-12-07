package media

import (
	"cmp"
	"context"
	"crypto/sha1"
	"encoding/hex"
	"io/fs"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"
)

// File is one video file in a library folder.
type File struct {
	ID      string    `json:"id"`
	Rel     string    `json:"rel"` // path inside its library folder, shown to the admin
	Size    int64     `json:"size"`
	ModTime time.Time `json:"modified"`
	Guess
	Probe     Probe      `json:"probe"`
	Subs      []Subtitle `json:"subtitles,omitempty"` // subtitle files next to the video
	Corrected bool       `json:"corrected,omitempty"` // the admin fixed what it is

	Path   string `json:"-"`
	Root   string `json:"-"` // the library folder it was found in
	poster string // poster.jpg / <name>-poster.jpg next to it
	nfo    string
}

// Subtitle is a subtitle file next to a video ("Film (2010).no.forced.srt").
type Subtitle struct {
	ID     string `json:"id"`
	Lang   string `json:"lang,omitempty"`
	Forced bool   `json:"forced,omitempty"`
	SDH    bool   `json:"sdh,omitempty"`
	Format string `json:"format"` // srt, vtt, ass, ssa, sub
	Path   string `json:"-"`
}

var subExts = map[string]bool{".srt": true, ".vtt": true, ".ass": true, ".ssa": true, ".sub": true}
var imageNames = []string{"poster", "folder", "cover", "movie", "show"}
var reLangTag = regexp.MustCompile(`^[a-z]{2,3}(?:-[a-z]{2,4})?$`)

func makeID(kind, key string) string {
	h := sha1.Sum([]byte(kind + "\x00" + key))
	return hex.EncodeToString(h[:10])
}

// scanFolder lists every video under root with its subtitles and posters. cache keeps probe results
// between scans (by path, size and time).
func scanFolder(ctx context.Context, root, kind string, cache map[string]cachedProbe, stamps map[string]time.Time) ([]*File, error) {
	var files []*File
	byDir := map[string][]string{} // folder -> its non-video file names
	videos := map[string][]*File{}
	err := filepath.WalkDir(root, func(p string, d fs.DirEntry, err error) error {
		if err != nil {
			if p == root {
				return err
			}
			return nil // unreadable subfolder: skip it
		}
		if ctx.Err() != nil {
			return ctx.Err()
		}
		name := d.Name()
		if d.IsDir() {
			if p != root && (strings.HasPrefix(name, ".") || strings.EqualFold(name, "@eaDir") || strings.EqualFold(name, "#recycle") || strings.EqualFold(name, "$RECYCLE.BIN")) {
				return filepath.SkipDir
			}
			if info, err := d.Info(); err == nil {
				stamps[p] = info.ModTime()
			}
			return nil
		}
		if strings.HasPrefix(name, "._") || strings.HasPrefix(name, ".") {
			return nil
		}
		dir := filepath.Dir(p)
		if !IsVideo(name) {
			byDir[dir] = append(byDir[dir], name)
			return nil
		}
		info, err := d.Info()
		if err != nil {
			return nil
		}
		rel, _ := filepath.Rel(root, p)
		rel = filepath.ToSlash(rel)
		f := &File{ID: makeID("file", p), Rel: rel, Size: info.Size(), ModTime: info.ModTime().UTC(), Path: p, Root: root}
		f.Guess = Classify(rel, kind)
		// Samples are dropped entirely; other extras are kept (they move along with their film when tidying).
		if f.Kind == Extra && f.Size < 400<<20 && strings.Contains(strings.ToLower(name), "sample") {
			return nil
		}
		if c, ok := cache[p]; ok && c.Size == f.Size && c.ModTime.Equal(f.ModTime) {
			f.Probe = c.Probe
		} else {
			f.Probe = ProbeFile(p)
		}
		if f.Quality == "" {
			f.Quality = f.Probe.Resolution()
		}
		files = append(files, f)
		videos[dir] = append(videos[dir], f)
		return nil
	})
	if err != nil {
		return nil, err
	}
	// Subtitles, posters and .nfo files belong to the video whose name they start with; in a folder with one
	// video (or one film), folder-wide ones (poster.jpg, movie.nfo) belong to it too.
	for dir, vids := range videos {
		others := byDir[dir]
		for _, f := range vids {
			base := strings.TrimSuffix(filepath.Base(f.Path), filepath.Ext(f.Path))
			lone := len(vids) == 1
			for _, o := range others {
				ext := strings.ToLower(filepath.Ext(o))
				stem := strings.TrimSuffix(o, filepath.Ext(o))
				own := strings.EqualFold(stem, base) || strings.HasPrefix(strings.ToLower(stem), strings.ToLower(base)+".") || strings.HasPrefix(strings.ToLower(stem), strings.ToLower(base)+"-")
				switch {
				case subExts[ext] && (own || lone):
					f.Subs = append(f.Subs, subtitle(filepath.Join(dir, o), stem, base))
				case ext == ".nfo" && (own || (lone && strings.EqualFold(stem, "movie"))):
					f.nfo = filepath.Join(dir, o)
				case ext == ".jpg" || ext == ".jpeg" || ext == ".png" || ext == ".webp":
					ls := strings.ToLower(stem)
					if own && (strings.HasSuffix(ls, "-poster") || strings.HasSuffix(ls, ".poster") || ls == strings.ToLower(base)) {
						f.poster = filepath.Join(dir, o)
					} else if lone && slices.Contains(imageNames, ls) && f.poster == "" {
						f.poster = filepath.Join(dir, o)
					}
				}
			}
			slices.SortFunc(f.Subs, func(a, b Subtitle) int { return cmp.Compare(a.Lang+a.Path, b.Lang+b.Path) })
			if f.nfo != "" && f.Kind != Episode {
				applyNFO(f)
			}
		}
	}
	return files, nil
}

// subtitle reads the language and flags from "Name.no.forced.srt", "Name.eng.sdh.srt", "Name.Norwegian.srt".
func subtitle(p, stem, videoBase string) Subtitle {
	s := Subtitle{ID: makeID("sub", p), Format: strings.TrimPrefix(strings.ToLower(filepath.Ext(p)), "."), Path: p}
	tags := strings.TrimPrefix(strings.ToLower(stem), strings.ToLower(videoBase))
	for _, t := range strings.FieldsFunc(tags, func(r rune) bool { return r == '.' || r == '_' || r == '-' || r == ' ' || r == '[' || r == ']' }) {
		switch t {
		case "forced", "foreign":
			s.Forced = true
		case "sdh", "cc", "hi":
			s.SDH = true
		case "default":
		default:
			if l, ok := langNames[t]; ok {
				s.Lang = l
			} else if reLangTag.MatchString(t) && s.Lang == "" {
				s.Lang = normLang(t)
			}
		}
	}
	return s
}

var langNames = map[string]string{
	"norwegian": "no", "norsk": "no", "bokmal": "nb", "bokmål": "nb", "nynorsk": "nn", "english": "en", "engelsk": "en",
	"swedish": "sv", "svenska": "sv", "danish": "da", "dansk": "da", "finnish": "fi", "german": "de", "deutsch": "de",
	"french": "fr", "spanish": "es", "italian": "it", "dutch": "nl", "polish": "pl", "russian": "ru", "japanese": "ja",
	"portuguese": "pt", "ukrainian": "uk",
}

var iso3 = map[string]string{
	"nor": "no", "nob": "nb", "nno": "nn", "eng": "en", "swe": "sv", "dan": "da", "fin": "fi", "ger": "de", "deu": "de",
	"fre": "fr", "fra": "fr", "spa": "es", "ita": "it", "dut": "nl", "nld": "nl", "pol": "pl", "rus": "ru", "jpn": "ja",
	"por": "pt", "ukr": "uk", "chi": "zh", "zho": "zh", "kor": "ko", "ara": "ar", "tur": "tr", "ice": "is", "isl": "is",
}

func normLang(s string) string {
	s = strings.ToLower(s)
	if l, ok := iso3[s]; ok {
		return l
	}
	return s
}

var (
	reNFOTitle = regexp.MustCompile(`(?s)<title>\s*(.*?)\s*</title>`)
	reNFOYear  = regexp.MustCompile(`<year>\s*(\d{4})\s*</year>`)
	reNFOTMDB  = regexp.MustCompile(`<tmdbid>\s*(\d+)\s*</tmdbid>|<uniqueid[^>]*type="tmdb"[^>]*>\s*(\d+)\s*</uniqueid>`)
)

// applyNFO takes the title, year and TMDB id from a Kodi-style .nfo file next to the video.
func applyNFO(f *File) {
	b, err := os.ReadFile(f.nfo)
	if err != nil || len(b) > 1<<20 {
		return
	}
	s := string(b)
	if m := reNFOTitle.FindStringSubmatch(s); m != nil && f.Kind == Movie {
		f.Title, f.Sure = unescapeXML(m[1]), true
	}
	if m := reNFOYear.FindStringSubmatch(s); m != nil && f.Kind == Movie {
		f.Year = atoi(m[1])
	}
	if m := reNFOTMDB.FindStringSubmatch(s); m != nil && f.Kind == Movie {
		f.TMDBID = atoi(m[1] + m[2])
		f.Sure = true
	}
}

func unescapeXML(s string) string {
	return strings.NewReplacer("&amp;", "&", "&lt;", "<", "&gt;", ">", "&quot;", `"`, "&apos;", "'", "&#39;", "'").Replace(s)
}

// ---- Index -------------------------------------------------------------------

// Index is one scan's result, grouped. It never changes after it is built.
type Index struct {
	Files    map[string]*File
	Subs     map[string]*Subtitle
	Movies   []*MovieGroup
	Shows    []*ShowGroup
	Home     []*File // newest first
	Music    []*File // by artist, title
	Unsorted []*File
	Version  string
	Built    time.Time

	movies map[string]*MovieGroup
	shows  map[string]*ShowGroup
}

// MovieGroup is one film; several files are versions of it (1080p and 2160p, theatrical and extended).
type MovieGroup struct {
	ID      string    `json:"id"`
	Title   string    `json:"title"`
	Year    int       `json:"year,omitempty"`
	TMDBID  int       `json:"tmdb_id,omitempty"`
	Sure    bool      `json:"sure"`
	AddedAt time.Time `json:"added_at"`
	Files   []*File   `json:"-"`
	Extras  []*File   `json:"-"`
}

// ShowGroup is one series.
type ShowGroup struct {
	ID       string    `json:"id"`
	Title    string    `json:"title"`
	Year     int       `json:"year,omitempty"`
	TMDBID   int       `json:"tmdb_id,omitempty"`
	AddedAt  time.Time `json:"added_at"`
	Episodes []*File   `json:"-"` // by season, episode
}

func movieKey(title string, year int) string {
	return fold(title) + ":" + itoa(year)
}

func showKey(title string) string { return fold(title) }

// itoa is strconv.Itoa with 0 as "" (no year, no id).
func itoa(n int) string {
	if n == 0 {
		return ""
	}
	return strconv.Itoa(n)
}

func buildIndex(files []*File) *Index {
	ix := &Index{Files: map[string]*File{}, Subs: map[string]*Subtitle{}, movies: map[string]*MovieGroup{}, shows: map[string]*ShowGroup{}, Built: time.Now().UTC()}
	h := sha1.New()
	slices.SortFunc(files, func(a, b *File) int { return cmp.Compare(a.Path, b.Path) })
	var extras []*File
	for _, f := range files {
		ix.Files[f.ID] = f
		for i := range f.Subs {
			ix.Subs[f.Subs[i].ID] = &f.Subs[i]
		}
		h.Write([]byte(f.Path + "\x00" + f.ModTime.String() + "\x00" + string(f.Kind) + f.Title + f.Show + itoa(f.Year) + itoa(f.TMDBID) + "\x00"))
		switch f.Kind {
		case Movie:
			key := movieKey(f.Title, f.Year)
			if f.TMDBID > 0 {
				key = "tmdb:" + itoa(f.TMDBID)
			}
			m := ix.movies[key]
			if m == nil {
				m = &MovieGroup{ID: makeID("movie", key), Title: f.Title, Year: f.Year, TMDBID: f.TMDBID}
				ix.movies[key] = m
				ix.Movies = append(ix.Movies, m)
			}
			m.Files = append(m.Files, f)
			m.Sure = m.Sure || f.Sure
			if f.ModTime.After(m.AddedAt) {
				m.AddedAt = f.ModTime
			}
		case Episode:
			key := showKey(f.Show)
			s := ix.shows[key]
			if s == nil {
				s = &ShowGroup{ID: makeID("show", key), Title: f.Show, Year: f.Year, TMDBID: f.TMDBID}
				ix.shows[key] = s
				ix.Shows = append(ix.Shows, s)
			}
			if s.Year == 0 {
				s.Year = f.Year
			}
			s.Episodes = append(s.Episodes, f)
			if f.ModTime.After(s.AddedAt) {
				s.AddedAt = f.ModTime
			}
		case HomeVideo:
			ix.Home = append(ix.Home, f)
		case MusicVideo:
			ix.Music = append(ix.Music, f)
		case Extra:
			extras = append(extras, f)
		default:
			ix.Unsorted = append(ix.Unsorted, f)
		}
	}
	// Extras belong to the film in the folder above them ("Film (2010)/Featurettes/x.mkv").
	for _, e := range extras {
		for _, m := range ix.Movies {
			if strings.HasPrefix(e.Path, filepath.Dir(m.Files[0].Path)+string(filepath.Separator)) {
				m.Extras = append(m.Extras, e)
				break
			}
		}
	}
	for _, m := range ix.Movies {
		slices.SortFunc(m.Files, func(a, b *File) int {
			return cmp.Compare(b.Probe.Width*10000+int(b.Size>>30), a.Probe.Width*10000+int(a.Size>>30))
		})
	}
	for _, s := range ix.Shows {
		slices.SortFunc(s.Episodes, func(a, b *File) int {
			return cmp.Or(cmp.Compare(a.Season, b.Season), cmp.Compare(a.Episode, b.Episode), cmp.Compare(a.Path, b.Path))
		})
	}
	slices.SortFunc(ix.Movies, func(a, b *MovieGroup) int { return cmp.Compare(sortTitle(a.Title), sortTitle(b.Title)) })
	slices.SortFunc(ix.Shows, func(a, b *ShowGroup) int { return cmp.Compare(sortTitle(a.Title), sortTitle(b.Title)) })
	slices.SortFunc(ix.Home, func(a, b *File) int { return b.When().Compare(a.When()) })
	slices.SortFunc(ix.Music, func(a, b *File) int {
		return cmp.Or(cmp.Compare(fold(a.Artist), fold(b.Artist)), cmp.Compare(fold(a.Title), fold(b.Title)))
	})
	ix.Version = hex.EncodeToString(h.Sum(nil))[:16]
	return ix
}

// When is when a home video was filmed: from its name, else the file's time.
func (f *File) When() time.Time {
	if !f.Date.IsZero() {
		return f.Date
	}
	return f.ModTime
}

// sortTitle sorts "The Matrix" under M.
func sortTitle(s string) string {
	l := strings.ToLower(s)
	for _, a := range []string{"the ", "a ", "an ", "den ", "det ", "der ", "die ", "das ", "le ", "la ", "les "} {
		if strings.HasPrefix(l, a) && len(l) > len(a) {
			return fold(l[len(a):])
		}
	}
	return fold(l)
}

func (ix *Index) Movie(id string) *MovieGroup {
	for _, m := range ix.Movies {
		if m.ID == id {
			return m
		}
	}
	return nil
}

func (ix *Index) Show(id string) *ShowGroup {
	for _, s := range ix.Shows {
		if s.ID == id {
			return s
		}
	}
	return nil
}

// Stats counts what the library holds.
type Stats struct {
	Movies   int   `json:"movies"`
	Shows    int   `json:"shows"`
	Episodes int   `json:"episodes"`
	Home     int   `json:"home_videos"`
	Music    int   `json:"music_videos"`
	Unsorted int   `json:"unsorted"`
	Files    int   `json:"files"`
	Bytes    int64 `json:"bytes"`
}

func (ix *Index) Stats() Stats {
	s := Stats{Movies: len(ix.Movies), Shows: len(ix.Shows), Home: len(ix.Home), Music: len(ix.Music), Unsorted: len(ix.Unsorted), Files: len(ix.Files)}
	for _, sh := range ix.Shows {
		s.Episodes += len(sh.Episodes)
	}
	for _, f := range ix.Files {
		s.Bytes += f.Size
	}
	return s
}
