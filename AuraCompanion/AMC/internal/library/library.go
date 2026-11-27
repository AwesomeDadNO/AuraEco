package library

import (
	"context"
	"encoding/json"
	"log"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// Library holds the current index and rescans in the background.
type Library struct {
	dirs      func() []string // folders to scan, read fresh on every scan
	cachePath string          // JSON tag cache ("" = none)
	coverDir  string          // resized cover cache ("" = none)

	// OnChange is called after a scan that changed the library (set it
	// before Run).
	OnChange func(*Index)

	mu       sync.RWMutex
	ix       *Index
	scanning bool
	lastErr  string
	trigger  chan struct{}
	roots    []string             // folders of the last scan
	stamps   map[string]time.Time // folder -> modification time at the last scan

	coverMu    sync.Mutex
	coverCalls map[string]*coverCall // resizes in progress, by cache key
	warming    sync.Mutex            // one cover warm-up at a time
}

// New creates a library. dataDir holds the tag and cover caches.
func New(dirs func() []string, dataDir string) *Library {
	l := &Library{dirs: dirs, ix: emptyIndex(), trigger: make(chan struct{}, 1)}
	if dataDir != "" {
		l.cachePath = filepath.Join(dataDir, "library-cache.json")
		l.coverDir = filepath.Join(dataDir, "covers")
	}
	return l
}

// Index returns the current snapshot; it never changes after being returned.
func (l *Library) Index() *Index {
	l.mu.RLock()
	defer l.mu.RUnlock()
	return l.ix
}

// Status is shown on the admin page.
type Status struct {
	Stats
	Scanning bool     `json:"scanning"`
	Error    string   `json:"error,omitempty"`
	Dirs     []string `json:"dirs"`
}

func (l *Library) Status() Status {
	l.mu.RLock()
	defer l.mu.RUnlock()
	return Status{Stats: l.ix.Stats(), Scanning: l.scanning, Error: l.lastErr, Dirs: cleanDirs(l.dirs())}
}

// RequestScan asks the background loop to scan soon (coalesces requests).
func (l *Library) RequestScan() {
	select {
	case l.trigger <- struct{}{}:
	default:
	}
}

// Run scans at start and on RequestScan until ctx ends. After a scan that
// changed the library it resizes new covers in the background. Every check
// interval it looks for changed folders, which is cheap (one stat per
// folder, no file reads), and scans only if something changed. A full scan
// runs every full interval anyway, to catch files edited in place (new tags)
// that do not touch their folder.
func (l *Library) Run(ctx context.Context, check, full time.Duration) {
	l.RequestScan()
	ct := time.NewTicker(check)
	defer ct.Stop()
	ft := time.NewTicker(full)
	defer ft.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-l.trigger:
		case <-ft.C:
		case <-ct.C:
			if !l.Changed() {
				continue
			}
		}
		ix, err := l.rescan(ctx)
		if err != nil && ctx.Err() == nil {
			log.Printf("library scan: %v", err)
		}
		if ix != nil {
			go func() {
				if !l.warming.TryLock() {
					return // the running warm-up picks up the newer index
				}
				defer l.warming.Unlock()
				for ix := l.Index(); ctx.Err() == nil; {
					l.warmCovers(ctx, ix)
					if ix == l.Index() {
						return
					}
					ix = l.Index()
				}
			}()
		}
	}
}

// Changed reports whether files were added, removed or renamed in the
// library folders since the last scan. Adding, removing or renaming a file
// changes its folder's modification time, so only folders are checked.
func (l *Library) Changed() bool {
	l.mu.RLock()
	roots, stamps := l.roots, l.stamps
	l.mu.RUnlock()
	if stamps == nil {
		return true
	}
	now := cleanDirs(l.dirs())
	if strings.Join(now, "\x00") != strings.Join(roots, "\x00") {
		return true
	}
	for dir, mt := range stamps {
		info, err := os.Stat(dir)
		if err != nil || !info.ModTime().Equal(mt) {
			return true
		}
	}
	return false
}

// Scan indexes a single folder without caches (tools and tests).
func Scan(root string) (*Index, error) {
	tracks, _, err := scan(context.Background(), cleanDirs([]string{root}), nil)
	if err != nil {
		return nil, err
	}
	return buildIndex(tracks, time.Now().UTC()), nil
}

// Scan rebuilds the index now.
func (l *Library) Scan(ctx context.Context) error {
	_, err := l.rescan(ctx)
	return err
}

// rescan rebuilds the index and reports whether the library changed.
func (l *Library) rescan(ctx context.Context) (*Index, error) {
	l.mu.Lock()
	if l.scanning {
		l.mu.Unlock()
		return nil, nil
	}
	l.scanning = true
	l.mu.Unlock()

	start := time.Now()
	dirs := cleanDirs(l.dirs())
	tracks, stamps, err := scan(ctx, dirs, l.loadCache())
	var ix *Index
	if err == nil {
		// Built without the lock: apps keep getting answers from the old
		// index until the new one is ready.
		ix = buildIndex(tracks, time.Now().UTC())
	}

	l.mu.Lock()
	l.scanning = false
	if err != nil {
		l.lastErr = err.Error()
		l.mu.Unlock()
		return nil, err
	}
	l.lastErr = ""
	old := l.ix
	l.ix = ix
	l.roots, l.stamps = dirs, stamps
	l.mu.Unlock()

	if old.Version == ix.Version {
		return nil, nil
	}
	l.saveCache(tracks)
	s := ix.Stats()
	log.Printf("library: %d tracks, %d albums, %d artists (%s)", s.Tracks, s.Albums, s.Artists, time.Since(start).Round(time.Millisecond))
	if l.OnChange != nil {
		l.OnChange(ix)
	}
	return ix, nil
}

// cleanDirs drops empty and missing folders and folders inside another one.
func cleanDirs(in []string) []string {
	var out []string
	for _, d := range in {
		d = filepath.Clean(strings.TrimSpace(d))
		if d == "." || d == "" {
			continue
		}
		if info, err := os.Stat(d); err != nil || !info.IsDir() {
			continue
		}
		out = append(out, d)
	}
	var keep []string
	for i, d := range out {
		nested := false
		for j, o := range out {
			if i != j && (d == o && j < i || strings.HasPrefix(d, o+string(filepath.Separator))) {
				nested = true
			}
		}
		if !nested {
			keep = append(keep, d)
		}
	}
	return keep
}

// Contains reports whether path lies inside one of the library folders
// (a last check before streaming a file).
func (l *Library) Contains(path string) bool {
	for _, d := range cleanDirs(l.dirs()) {
		if strings.HasPrefix(path, d+string(filepath.Separator)) {
			return true
		}
	}
	return false
}

func (l *Library) loadCache() map[string]cacheEntry {
	out := map[string]cacheEntry{}
	if l.cachePath == "" {
		return out
	}
	b, err := os.ReadFile(l.cachePath)
	if err != nil {
		return out
	}
	var list []cacheEntry
	if json.Unmarshal(b, &list) != nil {
		return out
	}
	for _, e := range list {
		out[e.Path] = e
	}
	return out
}

func (l *Library) saveCache(tracks []*Track) {
	if l.cachePath == "" {
		return
	}
	list := make([]cacheEntry, len(tracks))
	for i, t := range tracks {
		list[i] = cacheEntry{Track: *t, Path: t.Path, ModTime: t.ModTime, HasArt: t.HasArt}
	}
	b, err := json.Marshal(list)
	if err != nil {
		return
	}
	if os.MkdirAll(filepath.Dir(l.cachePath), 0o700) != nil {
		return
	}
	tmp := l.cachePath + ".tmp"
	if os.WriteFile(tmp, b, 0o600) == nil {
		os.Rename(tmp, l.cachePath)
	}
}
