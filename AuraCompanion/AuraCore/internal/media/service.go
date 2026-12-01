package media

import (
	"context"
	"encoding/json"
	"errors"
	"log"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// BuiltinTMDBKey is AuraSystems' own TMDB key, set when building (-ldflags "-X …/media.BuiltinTMDBKey=…")
// from tmdb.key or AURA_TMDB_KEY, so it is never in the source. The admin's own key, if set, is used instead.
var BuiltinTMDBKey = ""

func tmdbKey(mm config.MediaManager) string {
	if k := strings.TrimSpace(mm.TMDBKey); k != "" {
		return k
	}
	return strings.TrimSpace(BuiltinTMDBKey)
}

// Service is AuraMediaManager. It is always there; while the module is turned off it does nothing.
type Service struct {
	store   *config.Store
	dataDir string
	meta    *tmdb
	org     *organizer

	mu        sync.RWMutex
	ix        *Index
	scanning  bool
	lastErr   string
	folderErr map[string]string
	scannedAt time.Time
	stamps    map[string]time.Time
	rootsKey  string
	probes    map[string]cachedProbe
	overrides map[string]Guess // by file path: what the admin said a file is
	enriching bool
	enrichErr string
	trigger   chan struct{}
	enrichNow chan struct{}

	// OnChange is called after a scan that changed the library.
	OnChange func()
}

type cachedProbe struct {
	Size    int64     `json:"size"`
	ModTime time.Time `json:"mtime"`
	Probe   Probe     `json:"probe"`
}

// New makes the service; dataDir is AuraCore's data folder.
func New(store *config.Store, dataDir string) *Service {
	dir := ""
	if dataDir != "" {
		dir = filepath.Join(dataDir, "media")
		_ = os.MkdirAll(dir, 0o700)
	}
	s := &Service{store: store, dataDir: dir, meta: newTMDB(dir), org: newOrganizer(dir), ix: buildIndex(nil),
		probes: map[string]cachedProbe{}, overrides: map[string]Guess{}, folderErr: map[string]string{},
		trigger: make(chan struct{}, 1), enrichNow: make(chan struct{}, 1)}
	s.load("media-probes.json", &s.probes)
	s.load("media-overrides.json", &s.overrides)
	return s
}

func (s *Service) load(name string, v any) {
	if s.dataDir == "" {
		return
	}
	if b, err := os.ReadFile(filepath.Join(s.dataDir, name)); err == nil {
		_ = json.Unmarshal(b, v)
	}
}

func (s *Service) save(name string, v any) {
	if s.dataDir == "" {
		return
	}
	b, err := json.Marshal(v)
	if err != nil {
		return
	}
	p := filepath.Join(s.dataDir, name)
	if os.WriteFile(p+".tmp", b, 0o600) == nil {
		_ = os.Rename(p+".tmp", p)
	}
}

// Folders are the library folders: the module's own, or the old "movies and series" folder setting.
func Folders(c config.Config) []config.MediaFolder {
	var out []config.MediaFolder
	for _, f := range c.MediaManager.Folders {
		if p := strings.TrimSpace(f.Path); p != "" {
			k := f.Kind
			if !slices.Contains(FolderKinds, k) {
				k = "auto"
			}
			out = append(out, config.MediaFolder{Path: filepath.Clean(p), Kind: k})
		}
	}
	if len(out) == 0 && strings.TrimSpace(c.MediaDir) != "" {
		out = append(out, config.MediaFolder{Path: filepath.Clean(c.MediaDir), Kind: "auto"})
	}
	return out
}

// Enabled reports whether the module is on.
func (s *Service) Enabled() bool { return s.store.Get().MediaManager.Enabled }

// Index is the current library (empty while the module is off).
func (s *Service) Index() *Index {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.ix
}

// RequestScan asks for a scan soon.
func (s *Service) RequestScan() {
	select {
	case s.trigger <- struct{}{}:
	default:
	}
}

// RequestEnrich asks for TMDB lookups soon (after the key or language changed).
func (s *Service) RequestEnrich() {
	select {
	case s.enrichNow <- struct{}{}:
	default:
	}
}

// Run scans at start, on request, when a folder changes (checked every minute) and every six hours.
func (s *Service) Run(ctx context.Context) {
	go s.runEnrich(ctx)
	s.RequestScan()
	check := time.NewTicker(time.Minute)
	full := time.NewTicker(6 * time.Hour)
	defer check.Stop()
	defer full.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-s.trigger:
		case <-full.C:
		case <-check.C:
			if !s.changed() {
				continue
			}
		}
		if !s.Enabled() {
			s.mu.Lock()
			s.ix, s.stamps, s.rootsKey = buildIndex(nil), nil, ""
			s.mu.Unlock()
			continue
		}
		if err := s.scan(ctx); err != nil && ctx.Err() == nil {
			log.Printf("Media: %v", err)
		}
	}
}

func rootsKey(fs []config.MediaFolder) string {
	var b strings.Builder
	for _, f := range fs {
		b.WriteString(f.Path + "\x00" + f.Kind + "\x00")
	}
	return b.String()
}

// changed is cheap: one stat per folder. Adding, removing or renaming a file changes its folder's time.
func (s *Service) changed() bool {
	if !s.Enabled() {
		s.mu.RLock()
		defer s.mu.RUnlock()
		return s.rootsKey != "" // turned off: clear the library
	}
	s.mu.RLock()
	stamps, key := s.stamps, s.rootsKey
	s.mu.RUnlock()
	if stamps == nil || key != rootsKey(Folders(s.store.Get())) {
		return true
	}
	for dir, mt := range stamps {
		if info, err := os.Stat(dir); err != nil || !info.ModTime().Equal(mt) {
			return true
		}
	}
	return false
}

// Scan reads the folders now (tools and tests; the service scans by itself).
func (s *Service) Scan(ctx context.Context) error { return s.scan(ctx) }

func (s *Service) scan(ctx context.Context) error {
	s.mu.Lock()
	if s.scanning {
		s.mu.Unlock()
		return nil
	}
	s.scanning = true
	probes, overrides := s.probes, s.overrides
	s.mu.Unlock()

	start := time.Now()
	folders := Folders(s.store.Get())
	stamps := map[string]time.Time{}
	folderErr := map[string]string{}
	var files []*File
	seen := map[string]bool{}
	for _, f := range folders {
		list, err := scanFolder(ctx, f.Path, f.Kind, probes, stamps)
		if err != nil {
			if ctx.Err() != nil {
				break
			}
			folderErr[f.Path] = err.Error()
			continue
		}
		for _, file := range list {
			if seen[file.Path] { // nested library folders: the file counts once
				continue
			}
			seen[file.Path] = true
			if g, ok := overrides[file.Path]; ok {
				if g.Quality == "" {
					g.Quality = file.Quality
				}
				file.Guess, file.Corrected = g, true
			}
			files = append(files, file)
		}
	}
	ix := buildIndex(files)
	nextProbes := make(map[string]cachedProbe, len(files))
	for _, f := range files {
		nextProbes[f.Path] = cachedProbe{Size: f.Size, ModTime: f.ModTime, Probe: f.Probe}
	}

	s.mu.Lock()
	s.scanning = false
	old := s.ix
	s.ix, s.stamps, s.rootsKey, s.folderErr, s.scannedAt, s.probes = ix, stamps, rootsKey(folders), folderErr, time.Now().UTC(), nextProbes
	s.lastErr = ""
	if ctx.Err() != nil {
		s.lastErr = ctx.Err().Error()
	}
	s.mu.Unlock()
	if old.Version == ix.Version {
		return nil
	}
	s.save("media-probes.json", nextProbes)
	st := ix.Stats()
	log.Printf("Media: %d films, %d series (%d episodes), %d home videos, %d music videos, %d unsorted (%s)",
		st.Movies, st.Shows, st.Episodes, st.Home, st.Music, st.Unsorted, time.Since(start).Round(time.Millisecond))
	s.RequestEnrich()
	if s.OnChange != nil {
		s.OnChange()
	}
	return nil
}

// runEnrich looks up films and series on TMDB after scans and when the key changes.
func (s *Service) runEnrich(ctx context.Context) {
	for {
		select {
		case <-ctx.Done():
			return
		case <-s.enrichNow:
		}
		cfg := s.store.Get().MediaManager
		key := tmdbKey(cfg)
		if !cfg.Enabled || key == "" {
			continue
		}
		s.mu.Lock()
		s.enriching = true
		s.mu.Unlock()
		err := s.enrich(ctx, key, cfg.Language)
		s.mu.Lock()
		s.enriching = false
		s.enrichErr = ""
		if err != nil && ctx.Err() == nil {
			s.enrichErr = err.Error()
			log.Printf("Media: TMDB: %v", err)
		}
		s.mu.Unlock()
		if s.OnChange != nil {
			s.OnChange()
		}
	}
}

func (s *Service) enrich(ctx context.Context, key, lang string) error {
	defer s.meta.save()
	ix := s.Index()
	pause := func() bool {
		select {
		case <-ctx.Done():
			return false
		case <-time.After(60 * time.Millisecond):
			return true
		}
	}
	for _, m := range ix.Movies {
		if _, ok := s.meta.cachedMovie(m); ok {
			continue
		}
		if _, err := s.meta.movie(ctx, key, lang, m.Title, m.Year, m.TMDBID); err != nil {
			return err
		}
		if !pause() {
			return ctx.Err()
		}
	}
	for _, sh := range ix.Shows {
		meta, ok := s.meta.cachedShow(sh)
		if !ok {
			var err error
			if meta, err = s.meta.show(ctx, key, lang, sh.Title, sh.Year, sh.TMDBID); err != nil {
				return err
			}
			if !pause() {
				return ctx.Err()
			}
		}
		if meta == nil {
			continue
		}
		seasons := map[int]bool{}
		for _, e := range sh.Episodes {
			seasons[e.Season] = true
		}
		for n := range seasons {
			if _, err := s.meta.season(ctx, key, lang, meta.TMDBID, n); err != nil {
				return err
			}
			if !pause() {
				return ctx.Err()
			}
		}
	}
	return nil
}

// ---- Status ------------------------------------------------------------------

// FolderStatus is one library folder on the admin page.
type FolderStatus struct {
	Path  string `json:"path"`
	Kind  string `json:"kind"`
	Error string `json:"error,omitempty"`
}

// Status is shown on the admin page.
type Status struct {
	Enabled   bool           `json:"enabled"`
	Scanning  bool           `json:"scanning"`
	ScannedAt time.Time      `json:"scanned_at,omitzero"`
	Error     string         `json:"error,omitempty"`
	Folders   []FolderStatus `json:"folders"`
	Stats     Stats          `json:"stats"`
	TMDB      struct {
		KeySet   bool   `json:"key_set"` // the admin's own key
		Builtin  bool   `json:"builtin"` // this build carries AuraSystems' key
		Active   bool   `json:"active"`  // lookups run (own or built-in key)
		Language string `json:"language"`
		Working  bool   `json:"working"`
		Matched  int    `json:"matched"`
		Missing  int    `json:"missing"`
		Error    string `json:"error,omitempty"`
	} `json:"tmdb"`
	Organize struct {
		Enabled bool   `json:"enabled"`
		Root    string `json:"root"`   // where files go
		Custom  string `json:"custom"` // the folder the admin picked ("" = the first media folder)
	} `json:"organize"`
}

func (s *Service) Status() Status {
	cfg := s.store.Get()
	mm := cfg.MediaManager
	s.mu.RLock()
	defer s.mu.RUnlock()
	st := Status{Enabled: mm.Enabled, Scanning: s.scanning, ScannedAt: s.scannedAt, Error: s.lastErr, Stats: s.ix.Stats(), Folders: []FolderStatus{}}
	for _, f := range Folders(cfg) {
		st.Folders = append(st.Folders, FolderStatus{Path: f.Path, Kind: f.Kind, Error: s.folderErr[f.Path]})
	}
	st.TMDB.KeySet, st.TMDB.Language, st.TMDB.Working, st.TMDB.Error = mm.TMDBKey != "", mm.Language, s.enriching, s.enrichErr
	st.TMDB.Builtin, st.TMDB.Active = BuiltinTMDBKey != "", tmdbKey(mm) != ""
	if st.TMDB.Language == "" {
		st.TMDB.Language = "en-US"
	}
	for _, m := range s.ix.Movies {
		if meta, ok := s.meta.cachedMovie(m); ok && meta != nil {
			st.TMDB.Matched++
		} else if ok {
			st.TMDB.Missing++
		}
	}
	for _, sh := range s.ix.Shows {
		if meta, ok := s.meta.cachedShow(sh); ok && meta != nil {
			st.TMDB.Matched++
		} else if ok {
			st.TMDB.Missing++
		}
	}
	st.Organize.Enabled, st.Organize.Root, st.Organize.Custom = mm.Organize.Enabled, s.tidyRoot(cfg), mm.Organize.Root
	return st
}

func (s *Service) tidyRoot(cfg config.Config) string {
	if r := strings.TrimSpace(cfg.MediaManager.Organize.Root); r != "" {
		return filepath.Clean(r)
	}
	if fs := Folders(cfg); len(fs) > 0 {
		return fs[0].Path
	}
	return ""
}

// ---- Metadata for views ------------------------------------------------------

// MovieMeta is TMDB's information about a film, from the cache only (nil if not looked up or not found).
func (s *Service) MovieMeta(m *MovieGroup) *Meta { meta, _ := s.meta.cachedMovie(m); return meta }

// ShowMeta is TMDB's information about a series, from the cache only.
func (s *Service) ShowMeta(sh *ShowGroup) *Meta { meta, _ := s.meta.cachedShow(sh); return meta }

// EpisodeMeta is an episode's name and description, from the cache only.
func (s *Service) EpisodeMeta(sh *ShowGroup, f *File) *EpisodeMeta {
	if meta := s.ShowMeta(sh); meta != nil {
		return s.meta.cachedEpisode(meta.TMDBID, f.Season, f.Episode)
	}
	return nil
}

// Unmatched reports whether TMDB was asked about an unsure film and knew nothing: such files are shown as
// unsorted instead of as films.
func (s *Service) Unmatched(m *MovieGroup) bool {
	if m.Sure {
		return false
	}
	meta, asked := s.meta.cachedMovie(m)
	return asked && meta == nil
}

// Image returns a local copy of a TMDB picture (size "w342", "w780", "w300").
func (s *Service) Image(ctx context.Context, size, path string) (string, error) {
	if s.dataDir == "" {
		return "", errors.New("no data folder")
	}
	switch size {
	case "w185", "w300", "w342", "w500", "w780":
	default:
		return "", errors.New("bad size")
	}
	return s.meta.image(ctx, filepath.Join(s.dataDir, "images"), size, path)
}

// LocalPoster is a poster image next to the file, if there is one.
func (f *File) LocalPoster() string { return f.poster }

// ---- Corrections -------------------------------------------------------------

// Correct records what a file really is; it applies at once and survives rescans and tidying.
func (s *Service) Correct(fileID string, g Guess) error {
	f := s.Index().Files[fileID]
	if f == nil {
		return errors.New("no such file")
	}
	switch g.Kind {
	case Movie, Episode, HomeVideo, MusicVideo, Extra, Other:
	default:
		return errors.New("unknown kind")
	}
	g.Title, g.Show, g.Artist = strings.TrimSpace(g.Title), strings.TrimSpace(g.Show), strings.TrimSpace(g.Artist)
	if (g.Kind == Movie && g.Title == "" && g.TMDBID == 0) || (g.Kind == Episode && (g.Show == "" || g.Episode < 1)) {
		return errors.New("a film needs a title and an episode needs a series and an episode number")
	}
	if g.Quality == "" {
		g.Quality = f.Quality
	}
	g.Sure = true
	s.mu.Lock()
	next := make(map[string]Guess, len(s.overrides)+1)
	for k, v := range s.overrides {
		next[k] = v
	}
	next[f.Path] = g
	s.overrides = next
	s.stamps = nil // rescan with the correction
	s.mu.Unlock()
	s.save("media-overrides.json", next)
	s.RequestScan()
	return nil
}

// ForgetCorrection goes back to what the file name says.
func (s *Service) ForgetCorrection(fileID string) {
	f := s.Index().Files[fileID]
	if f == nil {
		return
	}
	s.mu.Lock()
	next := make(map[string]Guess, len(s.overrides))
	for k, v := range s.overrides {
		if k != f.Path {
			next[k] = v
		}
	}
	s.overrides = next
	s.stamps = nil
	s.mu.Unlock()
	s.save("media-overrides.json", next)
	s.RequestScan()
}

// ---- Tidying -----------------------------------------------------------------

var errTidyOff = errors.New("tidying is turned off")

// Plan proposes where every file should go. Files already in place, extras, unsorted files and films
// AuraCore is unsure about (no year, no TMDB match) are left alone.
func (s *Service) Plan() ([]Move, error) {
	cfg := s.store.Get()
	if !cfg.MediaManager.Enabled || !cfg.MediaManager.Organize.Enabled {
		return nil, errTidyOff
	}
	root := s.tidyRoot(cfg)
	if root == "" {
		return nil, errors.New("add a media folder first")
	}
	ix := s.Index()
	var moves []Move
	taken := map[string]string{}
	perDir := map[string]int{}
	for _, f := range ix.Files {
		perDir[filepath.Dir(f.Path)]++
	}
	add := func(f *File, to string) {
		if to == "" || to == f.Path {
			return
		}
		m := Move{ID: makeID("move", f.Path+"\x00"+to), FileID: f.ID, Kind: f.Kind, From: f.Path, To: to}
		key := strings.ToLower(to)
		switch {
		case taken[key] != "":
			m.Problem = "another file would get the same name"
		case exists(to) && !sameFile(f.Path, to):
			m.Problem = "a file with that name is already there"
		}
		taken[key] = f.Path
		m.Sidecars = sidecars(f, to, perDir[filepath.Dir(f.Path)] == 1)
		moves = append(moves, m)
	}
	for _, m := range ix.Movies {
		title, year := m.Title, m.Year
		if meta := s.MovieMeta(m); meta != nil {
			title, year = meta.Title, meta.Year
		} else if !m.Sure {
			continue
		}
		for _, f := range m.Files {
			add(f, target(root, f, title, year, ""))
		}
		// Extras follow their film: Movies/Title (Year)/Extras/…
		if len(m.Files) > 0 {
			dir := filepath.Dir(target(root, m.Files[0], title, year, ""))
			for _, e := range m.Extras {
				add(e, filepath.Join(dir, "Extras", filepath.Base(e.Path)))
			}
		}
	}
	for _, sh := range ix.Shows {
		title, year := sh.Title, sh.Year
		meta := s.ShowMeta(sh)
		if meta != nil {
			title, year = meta.Title, meta.Year
		}
		for _, f := range sh.Episodes {
			name := f.Title
			if em := s.EpisodeMeta(sh, f); em != nil && em.Name != "" {
				name = em.Name
			}
			add(f, target(root, f, title, year, name))
		}
	}
	for _, f := range ix.Home {
		add(f, target(root, f, "", 0, ""))
	}
	for _, f := range ix.Music {
		add(f, target(root, f, "", 0, ""))
	}
	slices.SortFunc(moves, func(a, b Move) int { return strings.Compare(a.To, b.To) })
	return moves, nil
}

// Apply moves the planned files with the given ids (all of them when ids is empty).
func (s *Service) Apply(ids []string) (Batch, error) {
	plan, err := s.Plan()
	if err != nil {
		return Batch{}, err
	}
	var todo []Move
	for _, m := range plan {
		if m.Problem == "" && (len(ids) == 0 || slices.Contains(ids, m.ID)) {
			todo = append(todo, m)
		}
	}
	if len(todo) == 0 {
		return Batch{}, errors.New("nothing to move")
	}
	cfg := s.store.Get()
	root := s.tidyRoot(cfg)
	b := s.org.apply(todo, s.roots(cfg))
	s.afterMoves(b.Moves, false)
	// Files moved outside every library folder would disappear from the library: add the tidy folder.
	if !s.covered(cfg, root) {
		_, _ = s.store.Update(func(c *config.Config) error {
			if len(c.MediaManager.Folders) == 0 && c.MediaDir != "" {
				c.MediaManager.Folders = append(c.MediaManager.Folders, config.MediaFolder{Path: c.MediaDir, Kind: "auto"})
			}
			c.MediaManager.Folders = append(c.MediaManager.Folders, config.MediaFolder{Path: root, Kind: "auto"})
			return nil
		})
	}
	return b, nil
}

// Undo moves a tidy-up's files back.
func (s *Service) Undo(id string) (Batch, error) {
	b, err := s.org.undo(id, s.roots(s.store.Get()))
	if err != nil {
		return b, err
	}
	s.afterMoves(b.Moves, true)
	return b, nil
}

// History lists earlier tidy-ups, newest first.
func (s *Service) History() []Batch { return s.org.history() }

func (s *Service) roots(cfg config.Config) []string {
	var out []string
	for _, f := range Folders(cfg) {
		out = append(out, f.Path)
	}
	if r := s.tidyRoot(cfg); r != "" {
		out = append(out, r)
	}
	return out
}

func (s *Service) covered(cfg config.Config, p string) bool {
	for _, f := range Folders(cfg) {
		if rel, err := filepath.Rel(f.Path, p); err == nil && rel != ".." && !strings.HasPrefix(rel, ".."+string(filepath.Separator)) {
			return true
		}
	}
	return false
}

// afterMoves keeps corrections attached to moved files and rescans.
func (s *Service) afterMoves(moves []Move, back bool) {
	s.mu.Lock()
	next := make(map[string]Guess, len(s.overrides))
	for k, v := range s.overrides {
		next[k] = v
	}
	for _, m := range moves {
		from, to := m.From, m.To
		if back {
			from, to = to, from
		}
		if g, ok := next[from]; ok {
			delete(next, from)
			next[to] = g
		}
	}
	s.overrides = next
	s.stamps = nil
	s.mu.Unlock()
	s.save("media-overrides.json", next)
	s.RequestScan()
}
