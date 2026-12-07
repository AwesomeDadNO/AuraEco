package library

import (
	"crypto/sha256"
	"encoding/hex"
	"io/fs"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"
)

// Index is an immutable snapshot of the library. A new scan builds a new one.
type Index struct {
	Version   string // changes whenever any track is added, removed or changed
	ScannedAt time.Time

	tracks  map[string]*Track
	albums  map[string]*Album
	artists map[string]*Artist

	trackList  []*Track  // artist, album, disc, track
	albumList  []*Album  // artist, year, title
	artistList []*Artist // name
	byRecent   []*Album  // newest added first
	byYear     []*Album  // newest year first

	// Folded title -> items, so "is this already on the server?" is a map
	// lookup instead of a scan of the whole library.
	albumsByTitle map[string][]*Album
	tracksByTitle map[string][]*Track
	dirs          []trackDir // sorted by dir, for AlbumsUnder
}

func emptyIndex() *Index {
	return &Index{tracks: map[string]*Track{}, albums: map[string]*Album{}, artists: map[string]*Artist{},
		albumsByTitle: map[string][]*Album{}, tracksByTitle: map[string][]*Track{}}
}

func buildIndex(tracks []*Track, at time.Time) *Index {
	ix := emptyIndex()
	ix.ScannedAt = at
	ver := sha256.New()

	sort.Slice(tracks, func(i, j int) bool { return tracks[i].Path < tracks[j].Path })
	for _, t := range tracks {
		artistName := t.AlbumArtist
		if artistName == "" {
			artistName = t.Artist
		}
		t.ID = makeID("track", t.Path)
		t.ArtistID = makeID("artist", artistName)
		t.AlbumID = makeID("album", artistName+"\x00"+t.Album)
		ix.tracks[t.ID] = t
		ver.Write([]byte(t.ID + t.ModTime.UTC().Format(time.RFC3339Nano) + "\n"))

		ar := ix.artists[t.ArtistID]
		if ar == nil {
			ar = &Artist{ID: t.ArtistID, Name: artistName}
			ix.artists[ar.ID] = ar
		}
		ar.TrackCount++

		al := ix.albums[t.AlbumID]
		if al == nil {
			al = &Album{ID: t.AlbumID, Title: t.Album, Artist: artistName, ArtistID: t.ArtistID}
			ix.albums[al.ID] = al
			ar.albumIDs = append(ar.albumIDs, al.ID)
			ar.AlbumCount++
		}
		al.trackIDs = append(al.trackIDs, t.ID)
		al.TrackCount++
		al.DurationMs += t.DurationMs
		if t.Year > al.Year {
			al.Year = t.Year
		}
		if al.Genre == "" {
			al.Genre = t.Genre
		}
		if t.AddedAt.After(al.AddedAt) {
			al.AddedAt = t.AddedAt
		}
		if al.cover.embeddedIn == "" && t.HasArt {
			al.cover.embeddedIn = t.Path
		}
		if al.cover.file == "" && t.coverFile != "" {
			al.cover.file = t.coverFile
		}
	}
	ix.Version = hex.EncodeToString(ver.Sum(nil))[:16]

	// Fold every name once; searches and sorting use these keys.
	for _, t := range ix.tracks {
		title, artist, album := fold(t.Title), fold(t.Artist), fold(t.Album)
		t.f = folded{first: title, all: title + " " + artist + " " + album, artist: artist, extra: fold(t.AlbumArtist), sort: sortKey(t.Title)}
	}
	for _, al := range ix.albums {
		title, artist := fold(al.Title), fold(al.Artist)
		al.f = folded{first: title, all: title + " " + artist, artist: strings.TrimSpace(artist), sort: sortKey(al.Title), extra: sortKey(al.Artist)}
	}
	for _, ar := range ix.artists {
		name := fold(ar.Name)
		ar.f = folded{first: name, all: name, sort: sortKey(ar.Name)}
	}

	for _, al := range ix.albums {
		al.HasCover = al.cover.ok()
		sort.Slice(al.trackIDs, func(i, j int) bool { return trackLess(ix.tracks[al.trackIDs[i]], ix.tracks[al.trackIDs[j]]) })
		ix.albumList = append(ix.albumList, al)
	}
	sort.Slice(ix.albumList, func(i, j int) bool {
		a, b := ix.albumList[i], ix.albumList[j]
		if a.f.extra != b.f.extra { // artist sort key
			return a.f.extra < b.f.extra
		}
		if a.Year != b.Year {
			return a.Year < b.Year
		}
		return a.f.sort < b.f.sort
	})
	ix.byRecent = append([]*Album(nil), ix.albumList...)
	sort.SliceStable(ix.byRecent, func(i, j int) bool { return ix.byRecent[i].AddedAt.After(ix.byRecent[j].AddedAt) })
	ix.byYear = append([]*Album(nil), ix.albumList...)
	sort.SliceStable(ix.byYear, func(i, j int) bool { return ix.byYear[i].Year > ix.byYear[j].Year })

	for _, ar := range ix.artists {
		ix.artistList = append(ix.artistList, ar)
	}
	sort.Slice(ix.artistList, func(i, j int) bool { return ix.artistList[i].f.sort < ix.artistList[j].f.sort })
	// Each artist's albums oldest first.
	for _, ar := range ix.artists {
		sort.Slice(ar.albumIDs, func(i, j int) bool {
			a, b := ix.albums[ar.albumIDs[i]], ix.albums[ar.albumIDs[j]]
			if a.Year != b.Year {
				return a.Year < b.Year
			}
			return a.f.sort < b.f.sort
		})
	}
	ix.trackList = make([]*Track, 0, len(ix.tracks))
	for _, al := range ix.albumList {
		k := strings.TrimSpace(al.f.first)
		ix.albumsByTitle[k] = append(ix.albumsByTitle[k], al)
		for _, id := range al.trackIDs {
			t := ix.tracks[id]
			ix.trackList = append(ix.trackList, t)
			k := strings.TrimSpace(t.f.first)
			ix.tracksByTitle[k] = append(ix.tracksByTitle[k], t)
		}
	}
	byDir := map[string][]string{}
	for _, t := range ix.trackList {
		d := filepath.Dir(t.Path)
		if a := byDir[d]; len(a) == 0 || a[len(a)-1] != t.AlbumID {
			byDir[d] = append(a, t.AlbumID)
		}
	}
	for d, albums := range byDir {
		ix.dirs = append(ix.dirs, trackDir{d, albums})
	}
	sort.Slice(ix.dirs, func(i, j int) bool { return ix.dirs[i].dir < ix.dirs[j].dir })
	return ix
}

func trackLess(a, b *Track) bool {
	if a.DiscNo != b.DiscNo {
		return a.DiscNo < b.DiscNo
	}
	if a.TrackNo != b.TrackNo {
		return a.TrackNo < b.TrackNo
	}
	return a.f.sort < b.f.sort
}

// Stats summarises the index.
type Stats struct {
	Version   string    `json:"version"`
	Artists   int       `json:"artists"`
	Albums    int       `json:"albums"`
	Tracks    int       `json:"tracks"`
	ScannedAt time.Time `json:"scanned_at"`
}

func (ix *Index) Stats() Stats {
	return Stats{Version: ix.Version, Artists: len(ix.artists), Albums: len(ix.albums), Tracks: len(ix.tracks), ScannedAt: ix.ScannedAt}
}

// Page cuts a list for offset/limit paging.
func Page[T any](items []T, offset, limit int) []T {
	if offset < 0 {
		offset = 0
	}
	if offset >= len(items) {
		return []T{}
	}
	end := min(len(items), offset+limit)
	return items[offset:end]
}

func (ix *Index) Artists() []*Artist { return ix.artistList }
func (ix *Index) Tracks() []*Track   { return ix.trackList }

// Albums in the given order: "name" (artist, year), "recent" (newest
// added first) or "year" (newest first).
func (ix *Index) Albums(sortBy string) []*Album {
	switch sortBy {
	case "recent":
		return ix.byRecent
	case "year":
		return ix.byYear
	}
	return ix.albumList
}

func (ix *Index) Track(id string) *Track   { return ix.tracks[id] }
func (ix *Index) Album(id string) *Album   { return ix.albums[id] }
func (ix *Index) Artist(id string) *Artist { return ix.artists[id] }

func (ix *Index) AlbumTracks(al *Album) []*Track {
	out := make([]*Track, len(al.trackIDs))
	for i, id := range al.trackIDs {
		out[i] = ix.tracks[id]
	}
	return out
}

func (ix *Index) ArtistAlbums(ar *Artist) []*Album {
	out := make([]*Album, len(ar.albumIDs))
	for i, id := range ar.albumIDs {
		out[i] = ix.albums[id]
	}
	return out
}

// SearchResult holds matches per kind, best first.
type SearchResult struct {
	Artists []*Artist
	Albums  []*Album
	Tracks  []*Track
}

// Search returns the tracks matching q (title, artist or album), best first,
// at most 100.
func (ix *Index) Search(q string) []*Track { return ix.Find(q, 100).Tracks }

// Open opens a track's file by id. Unknown ids give an error satisfying
// os.IsNotExist, so ids can never be used to reach other files; a file that
// was swapped for a symlink since the scan is refused too.
func (ix *Index) Open(id string) (*os.File, *Track, error) {
	t := ix.tracks[id]
	if t == nil {
		return nil, nil, &fs.PathError{Op: "open", Path: id, Err: fs.ErrNotExist}
	}
	if info, err := os.Lstat(t.Path); err != nil || !info.Mode().IsRegular() {
		return nil, nil, &fs.PathError{Op: "open", Path: id, Err: fs.ErrNotExist}
	}
	f, err := os.Open(t.Path)
	if err != nil {
		return nil, nil, err
	}
	return f, t, nil
}

// Find matches every word of q against names (case-insensitive,
// accents ignored), up to limit per kind. Exact and prefix matches rank first.
func (ix *Index) Find(q string, limit int) SearchResult {
	words := strings.Fields(fold(q))
	var r SearchResult
	if len(words) == 0 {
		return r
	}
	q = strings.Join(words, " ")
	r.Artists = best(ix.artistList, words, q, limit, func(a *Artist) *folded { return &a.f })
	r.Albums = best(ix.albumList, words, q, limit, func(a *Album) *folded { return &a.f })
	r.Tracks = best(ix.trackList, words, q, limit, func(t *Track) *folded { return &t.f })
	return r
}

// best returns up to limit items matching every word, best score first and
// in list order within a score.
func best[T any](items []T, words []string, q string, limit int, key func(T) *folded) []T {
	var byScore [4][]T
	for _, it := range items {
		if s, ok := match(words, q, key(it)); ok {
			byScore[s] = append(byScore[s], it)
		}
	}
	var out []T
	for s := 3; s >= 0 && len(out) < limit; s-- {
		out = append(out, byScore[s][:min(len(byScore[s]), limit-len(out))]...)
	}
	return out
}

// match reports whether every word occurs in f; the score rewards the
// first name matching q exactly or by prefix.
func match(words []string, q string, f *folded) (int, bool) {
	for _, w := range words {
		if !strings.Contains(f.all, w) {
			return 0, false
		}
	}
	switch {
	case f.first == q:
		return 3, true
	case strings.HasPrefix(f.first, q):
		return 2, true
	case strings.Contains(f.first, q):
		return 1, true
	}
	return 0, true
}

var foldReplacer = strings.NewReplacer(
	"á", "a", "à", "a", "â", "a", "ä", "a", "ã", "a", "å", "a",
	"é", "e", "è", "e", "ê", "e", "ë", "e",
	"í", "i", "ì", "i", "î", "i", "ï", "i",
	"ó", "o", "ò", "o", "ô", "o", "ö", "o", "õ", "o", "ø", "o",
	"ú", "u", "ù", "u", "û", "u", "ü", "u",
	"ñ", "n", "ç", "c", "ß", "ss", "æ", "ae", "œ", "oe", "ý", "y", "ÿ", "y",
)

// fold lowercases and strips common accents so "Bjork" finds "Björk".
func fold(s string) string {
	s = strings.ToLower(s)
	for i := 0; i < len(s); i++ {
		if s[i] >= 0x80 { // only non-ASCII text can hold accents
			return foldReplacer.Replace(s)
		}
	}
	return s
}

// FindTrack returns a track with this artist and title (case and accents
// ignored), or nil.
func (ix *Index) FindTrack(artist, title string) *Track {
	a, t := strings.TrimSpace(fold(artist)), strings.TrimSpace(fold(title))
	if t == "" {
		return nil
	}
	for _, tr := range ix.tracksByTitle[t] {
		if a == "" || strings.TrimSpace(tr.f.artist) == a || strings.TrimSpace(tr.f.extra) == a {
			return tr
		}
	}
	return nil
}

// AlbumsUnder returns the albums with at least one track inside dir.
func (ix *Index) AlbumsUnder(dir string) []*Album {
	dir = strings.TrimRight(dir, "/\\")
	sep := string(os.PathSeparator)
	// Folders inside dir sort between dir+"/" and dir+"0" ('0' follows '/').
	lo := sort.Search(len(ix.dirs), func(i int) bool { return ix.dirs[i].dir >= dir+sep })
	hi := sort.Search(len(ix.dirs), func(i int) bool { return ix.dirs[i].dir >= dir+string(os.PathSeparator+1) })
	seen := map[string]bool{}
	var out []*Album
	add := func(d trackDir) {
		for _, id := range d.albums {
			if !seen[id] {
				seen[id] = true
				out = append(out, ix.albums[id])
			}
		}
	}
	if i := sort.Search(len(ix.dirs), func(i int) bool { return ix.dirs[i].dir >= dir }); i < len(ix.dirs) && ix.dirs[i].dir == dir {
		add(ix.dirs[i])
	}
	for _, d := range ix.dirs[lo:hi] {
		add(d)
	}
	return out
}

// trackDir is a folder holding tracks, and the albums they belong to.
type trackDir struct {
	dir    string
	albums []string
}

// Fold is the normalisation search uses: lower case, common accents removed.
func Fold(s string) string { return fold(s) }

// FindAlbum returns the album with this artist and title (case and accents
// ignored), or nil. Used to tell apps an album is already on the server.
func (ix *Index) FindAlbum(artist, title string) *Album {
	a, t := strings.TrimSpace(fold(artist)), strings.TrimSpace(fold(title))
	if t == "" {
		return nil
	}
	for _, al := range ix.albumsByTitle[t] {
		if a == "" || al.f.artist == a {
			return al
		}
	}
	return nil
}
