package media

// Tidying: AuraMediaManager proposes moving each file to where it belongs, the admin approves, and the
// files are moved (renamed) together with their subtitles, posters and .nfo files. Every move is logged
// and can be undone. Nothing is ever deleted, except folders the moves left empty (with any .DS_Store or
// Thumbs.db left in them).
//
//   Movies/Title (Year)/Title (Year) - 1080p.mkv
//   Series/Show (Year)/Season 01/Show - S01E02 - Episode name.mkv
//   Home Videos/2023/Summer at the cabin/VID_20230617_141502.mp4
//   Music Videos/Artist/Artist - Title.mp4

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Folder names inside the tidy root.
const (
	DirMovies = "Movies"
	DirSeries = "Series"
	DirHome   = "Home Videos"
	DirMusic  = "Music Videos"
)

// Move is one proposed or done move. Sidecars are the subtitles, posters and .nfo files that go along.
type Move struct {
	ID       string      `json:"id"`
	FileID   string      `json:"file_id"`
	Kind     Kind        `json:"kind"`
	From     string      `json:"from"`
	To       string      `json:"to"`
	Sidecars [][2]string `json:"sidecars,omitempty"`
	Problem  string      `json:"problem,omitempty"` // why it cannot be moved as planned
}

// Batch is one approved set of moves.
type Batch struct {
	ID     string    `json:"id"`
	At     time.Time `json:"at"`
	Moves  []Move    `json:"moves"`
	Failed []Move    `json:"failed,omitempty"`
	Undone bool      `json:"undone,omitempty"`
}

var unsafeName = strings.NewReplacer("/", "-", "\\", "-", ":", " -", "*", "", "?", "", `"`, "'", "<", "", ">", "", "|", "-", "\x00", "")

// safeName makes s usable as a file or folder name on every system.
func safeName(s string) string {
	s = strings.TrimSpace(unsafeName.Replace(s))
	s = strings.TrimRight(s, ". ")
	s = reSpaces.ReplaceAllString(s, " ")
	if len(s) > 150 {
		s = strings.TrimSpace(s[:150])
	}
	return s
}

func withYear(title string, year int) string {
	if year > 0 {
		return fmt.Sprintf("%s (%d)", title, year)
	}
	return title
}

// target is where f belongs under root; "" means it stays where it is. names gives the canonical film or
// series name (from TMDB when matched) and the episode name.
func target(root string, f *File, title string, year int, episodeName string) string {
	ext := strings.ToLower(filepath.Ext(f.Path))
	switch f.Kind {
	case Movie:
		if title == "" {
			return ""
		}
		dir := safeName(withYear(title, year))
		name := dir
		if f.Edition != "" {
			name += " - " + safeName(f.Edition)
		}
		if f.Quality != "" {
			name += " - " + f.Quality
		}
		return filepath.Join(root, DirMovies, dir, name+ext)
	case Episode:
		if title == "" {
			return ""
		}
		show := safeName(withYear(title, year))
		code := fmt.Sprintf("S%02dE%02d", f.Season, f.Episode)
		if f.EpisodeEnd > f.Episode {
			code += fmt.Sprintf("-E%02d", f.EpisodeEnd)
		}
		name := safeName(title) + " - " + code
		if episodeName != "" {
			name += " - " + safeName(episodeName)
		}
		return filepath.Join(root, DirSeries, show, fmt.Sprintf("Season %02d", f.Season), name+ext)
	case HomeVideo:
		year := f.When().Format("2006")
		if f.Date.IsZero() && f.Year > 0 {
			year = strconv.Itoa(f.Year) // the folder's year beats the file's time, which copying often changes
		}
		dir := filepath.Join(root, DirHome, year)
		// A named event folder is kept ("Summer at the cabin"); camera folders are not.
		if parent := filepath.Base(filepath.Dir(f.Path)); filepath.Dir(f.Path) != f.Root && !reHomeDir.MatchString(parent) && !isYear(parent) {
			dir = filepath.Join(dir, safeName(parent))
		}
		return filepath.Join(dir, filepath.Base(f.Path))
	case MusicVideo:
		if f.Artist == "" {
			return filepath.Join(root, DirMusic, filepath.Base(f.Path))
		}
		return filepath.Join(root, DirMusic, safeName(f.Artist), safeName(f.Artist+" - "+f.Title)+ext)
	}
	return ""
}

// isYear reports whether a folder is named only by a year ("2019"), as camera imports often are.
func isYear(s string) bool { y := atoi(s); return len(s) == 4 && y >= 1900 && y <= 2100 }

// sidecars are the files that move with f: subtitles and its own poster/.nfo, renamed to the new base name.
// Folder-wide files (poster.jpg, movie.nfo, fanart.jpg) go along when f is the only video in its folder.
func sidecars(f *File, to string, lone bool) [][2]string {
	var out [][2]string
	oldBase := strings.TrimSuffix(filepath.Base(f.Path), filepath.Ext(f.Path))
	newBase := strings.TrimSuffix(filepath.Base(to), filepath.Ext(to))
	newDir := filepath.Dir(to)
	add := func(p string) {
		name := filepath.Base(p)
		if strings.HasPrefix(name, oldBase) {
			name = newBase + name[len(oldBase):]
		}
		if !slices.ContainsFunc(out, func(m [2]string) bool { return m[0] == p }) {
			out = append(out, [2]string{p, filepath.Join(newDir, name)})
		}
	}
	for _, s := range f.Subs {
		add(s.Path)
	}
	dir := filepath.Dir(f.Path)
	entries, _ := os.ReadDir(dir)
	for _, e := range entries {
		if e.IsDir() || IsVideo(e.Name()) {
			continue
		}
		name := e.Name()
		stem := strings.TrimSuffix(name, filepath.Ext(name))
		ls := strings.ToLower(stem)
		own := stem == oldBase || strings.HasPrefix(stem, oldBase+".") || strings.HasPrefix(stem, oldBase+"-")
		folderWide := lone && f.Kind == Movie && (slices.Contains(imageNames, ls) || ls == "fanart" || ls == "backdrop" || ls == "banner" || ls == "logo" || ls == "clearlogo" || ls == "movie")
		if own || folderWide {
			add(filepath.Join(dir, name))
		}
	}
	return out
}

// organizer holds the move log.
type organizer struct {
	mu   sync.Mutex
	path string
	log  []Batch
}

func newOrganizer(dataDir string) *organizer {
	o := &organizer{}
	if dataDir != "" {
		o.path = filepath.Join(dataDir, "media-moves.json")
		if b, err := os.ReadFile(o.path); err == nil {
			_ = json.Unmarshal(b, &o.log)
		}
	}
	return o
}

func (o *organizer) saveLocked() error {
	if o.path == "" {
		return nil
	}
	if len(o.log) > 50 {
		o.log = o.log[len(o.log)-50:]
	}
	b, err := json.MarshalIndent(o.log, "", " ")
	if err != nil {
		return err
	}
	tmp := o.path + ".tmp"
	if err := os.WriteFile(tmp, b, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, o.path)
}

func (o *organizer) history() []Batch {
	o.mu.Lock()
	defer o.mu.Unlock()
	out := slices.Clone(o.log)
	slices.Reverse(out)
	return out
}

func newID() string {
	var b [8]byte
	_, _ = rand.Read(b[:])
	return hex.EncodeToString(b[:])
}

// exists reports whether p is taken. On case-insensitive disks "a.mkv" and "A.mkv" are the same file, which
// is fine when it is the file being moved (a rename that only changes case).
func exists(p string) bool { _, err := os.Lstat(p); return err == nil }

// moveFile renames from to to, making folders as needed. It refuses to overwrite and does not copy across
// disks (a copy would leave two files or need a delete).
func moveFile(from, to string) error {
	if from == to {
		return nil
	}
	if exists(to) && !sameFile(from, to) {
		return errors.New("a file with that name is already there")
	}
	if err := os.MkdirAll(filepath.Dir(to), 0o755); err != nil {
		return err
	}
	if err := os.Rename(from, to); err != nil {
		var le *os.LinkError
		if errors.As(err, &le) && strings.Contains(le.Err.Error(), "cross-device") {
			return errors.New("the target folder is on another disk; pick a tidy folder on the same disk")
		}
		return err
	}
	return nil
}

func sameFile(a, b string) bool {
	ai, err1 := os.Stat(a)
	bi, err2 := os.Stat(b)
	return err1 == nil && err2 == nil && os.SameFile(ai, bi)
}

// apply carries out moves and logs them as one batch. roots are never removed even if they end up empty.
func (o *organizer) apply(moves []Move, roots []string) Batch {
	o.mu.Lock()
	defer o.mu.Unlock()
	b := Batch{ID: newID(), At: time.Now().UTC()}
	emptied := map[string]bool{}
	for _, m := range moves {
		if err := moveFile(m.From, m.To); err != nil {
			m.Problem = err.Error()
			b.Failed = append(b.Failed, m)
			continue
		}
		done := m
		done.Sidecars = nil
		for _, sc := range m.Sidecars {
			if !exists(sc[0]) {
				continue
			}
			if err := moveFile(sc[0], sc[1]); err == nil {
				done.Sidecars = append(done.Sidecars, sc)
				emptied[filepath.Dir(sc[0])] = true
			}
		}
		b.Moves = append(b.Moves, done)
		emptied[filepath.Dir(m.From)] = true
	}
	removeEmpty(emptied, roots)
	if len(b.Moves) > 0 {
		o.log = append(o.log, b)
		_ = o.saveLocked()
	}
	return b
}

// undo moves a batch's files back where they were.
func (o *organizer) undo(id string, roots []string) (Batch, error) {
	o.mu.Lock()
	defer o.mu.Unlock()
	i := slices.IndexFunc(o.log, func(b Batch) bool { return b.ID == id })
	if i < 0 {
		return Batch{}, errors.New("no such tidy-up")
	}
	if o.log[i].Undone {
		return Batch{}, errors.New("already undone")
	}
	b := o.log[i]
	back := Batch{ID: b.ID, At: time.Now().UTC()}
	emptied := map[string]bool{}
	for j := len(b.Moves) - 1; j >= 0; j-- {
		m := b.Moves[j]
		if err := moveFile(m.To, m.From); err != nil {
			m.Problem = err.Error()
			back.Failed = append(back.Failed, m)
			continue
		}
		for _, sc := range m.Sidecars {
			if exists(sc[1]) {
				_ = moveFile(sc[1], sc[0])
				emptied[filepath.Dir(sc[1])] = true
			}
		}
		back.Moves = append(back.Moves, m)
		emptied[filepath.Dir(m.To)] = true
	}
	removeEmpty(emptied, roots)
	o.log[i].Undone = true
	_ = o.saveLocked()
	return back, nil
}

// removeEmpty removes folders that the moves left empty (and their parents, up to a library folder).
// os.Remove refuses non-empty folders, so nothing else is ever removed. Leftover system files (.DS_Store,
// Thumbs.db) do not keep a folder alive.
func removeEmpty(dirs map[string]bool, roots []string) {
	isRoot := func(d string) bool {
		for _, r := range roots {
			if filepath.Clean(r) == filepath.Clean(d) {
				return true
			}
		}
		return false
	}
	for d := range dirs {
		for !isRoot(d) && d != filepath.Dir(d) {
			entries, err := os.ReadDir(d)
			if err != nil {
				break
			}
			junkOnly := true
			for _, e := range entries {
				if n := e.Name(); n != ".DS_Store" && n != "Thumbs.db" && n != "desktop.ini" {
					junkOnly = false
					break
				}
			}
			if !junkOnly {
				break
			}
			for _, e := range entries {
				_ = os.Remove(filepath.Join(d, e.Name()))
			}
			if os.Remove(d) != nil {
				break
			}
			d = filepath.Dir(d)
		}
	}
}
