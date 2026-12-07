package library

import (
	"context"
	"io/fs"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/dhowden/tag"
)

// audioFormats maps file extensions to the format names the API reports.
var audioFormats = map[string]string{
	".flac": "flac", ".mp3": "mp3", ".m4a": "m4a", ".m4b": "m4a", ".alac": "m4a",
	".ogg": "ogg", ".oga": "ogg", ".opus": "opus", ".wav": "wav", ".aac": "aac",
}

// IsAudio reports whether name has an extension AMC plays.
func IsAudio(name string) bool {
	_, ok := audioFormats[strings.ToLower(filepath.Ext(name))]
	return ok
}

// MimeTypes for streaming.
var MimeTypes = map[string]string{
	"flac": "audio/flac", "mp3": "audio/mpeg", "m4a": "audio/mp4", "ogg": "audio/ogg",
	"opus": "audio/ogg", "wav": "audio/wav", "aac": "audio/aac",
}

var coverNames = []string{"cover", "folder", "front", "album", "albumart"}

// cacheEntry remembers a file's tags so unchanged files are not re-read.
type cacheEntry struct {
	Track   Track     `json:"track"`
	Path    string    `json:"path"`
	ModTime time.Time `json:"mod_time"`
	HasArt  bool      `json:"has_art"`
}

// scan walks dirs and returns every audio track, and the modification time
// of every folder it saw (for cheap change checks). Files whose size and
// modification time match the cache are not opened again; new and changed
// files are read in parallel.
func scan(ctx context.Context, dirs []string, cache map[string]cacheEntry) ([]*Track, map[string]time.Time, error) {
	type found struct {
		path, format string
		info         fs.FileInfo
	}
	var files []found
	stamps := map[string]time.Time{}
	covers := map[string]coverPick{} // dir -> best cover picture in it
	for _, root := range dirs {
		err := filepath.WalkDir(root, func(path string, d fs.DirEntry, err error) error {
			if ctx.Err() != nil {
				return ctx.Err()
			}
			if err != nil {
				return nil // unreadable folder: skip it, keep scanning
			}
			name := d.Name()
			if d.IsDir() {
				if path != root && strings.HasPrefix(name, ".") {
					return filepath.SkipDir
				}
				if info, err := d.Info(); err == nil {
					stamps[path] = info.ModTime()
				}
				return nil
			}
			if strings.HasPrefix(name, ".") || !d.Type().IsRegular() {
				return nil
			}
			ext := strings.ToLower(filepath.Ext(name))
			if rank := coverRank(name, ext); rank >= 0 {
				dir := filepath.Dir(path)
				if c, ok := covers[dir]; !ok || rank < c.rank {
					covers[dir] = coverPick{path, rank}
				}
				return nil
			}
			format, ok := audioFormats[ext]
			if !ok {
				return nil
			}
			if info, err := d.Info(); err == nil {
				files = append(files, found{path, format, info})
			}
			return nil
		})
		if err != nil {
			return nil, nil, err
		}
	}

	tracks := make([]*Track, len(files))
	work := make(chan int)
	var wg sync.WaitGroup
	for w := 0; w < min(runtime.NumCPU(), 8); w++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for i := range work {
				f := files[i]
				tracks[i] = readTrack(f.path, f.format, f.info)
			}
		}()
	}
	for i, f := range files {
		if c, ok := cache[f.path]; ok && c.Track.Size == f.info.Size() && c.ModTime.Equal(f.info.ModTime()) {
			tc := c.Track
			tc.Path, tc.ModTime, tc.HasArt = f.path, c.ModTime, c.HasArt
			tracks[i] = &tc
			continue
		}
		select {
		case work <- i:
		case <-ctx.Done():
		}
		if ctx.Err() != nil {
			break
		}
	}
	close(work)
	wg.Wait()
	if err := ctx.Err(); err != nil {
		return nil, nil, err
	}
	for _, t := range tracks {
		t.coverFile = covers[filepath.Dir(t.Path)].path
	}
	return tracks, stamps, nil
}

type coverPick struct {
	path string
	rank int
}

// coverRank is the preference of a picture file as an album cover (lower
// is better), or -1 when it is not one.
func coverRank(name, ext string) int {
	if ext != ".jpg" && ext != ".jpeg" && ext != ".png" {
		return -1
	}
	base := strings.ToLower(strings.TrimSuffix(name, filepath.Ext(name)))
	for rank, n := range coverNames {
		if base == n {
			return rank
		}
	}
	return -1
}

// readTrack reads tags and duration, falling back to folder and file names.
func readTrack(path, format string, info fs.FileInfo) *Track {
	t := &Track{Path: path, Format: format, Size: info.Size(), ModTime: info.ModTime(), AddedAt: info.ModTime().UTC()}
	if f, err := os.Open(path); err == nil {
		if m, err := tag.ReadFrom(f); err == nil {
			t.Title = clean(m.Title())
			t.Artist = clean(m.Artist())
			t.AlbumArtist = clean(m.AlbumArtist())
			t.Album = clean(m.Album())
			t.Genre = clean(m.Genre())
			t.Year = m.Year()
			t.TrackNo, _ = m.Track()
			t.DiscNo, _ = m.Disc()
			t.HasArt = m.Picture() != nil
		}
		t.DurationMs = probeDuration(f, format, info.Size())
		f.Close()
	}

	// Fallbacks from "Artist/Album/01 - Title.flac".
	dir := filepath.Dir(path)
	if t.Title == "" || t.TrackNo == 0 {
		no, title := parseFileName(strings.TrimSuffix(filepath.Base(path), filepath.Ext(path)))
		if t.Title == "" {
			t.Title = title
		}
		if t.TrackNo == 0 {
			t.TrackNo = no
		}
	}
	if t.Album == "" {
		t.Album = filepath.Base(dir)
	}
	if t.Artist == "" {
		t.Artist = t.AlbumArtist
	}
	if t.Artist == "" {
		if parent := filepath.Base(filepath.Dir(dir)); parent != "." && parent != string(filepath.Separator) {
			t.Artist = parent
		} else {
			t.Artist = UnknownArtist
		}
	}
	return t
}

var leadingNumber = regexp.MustCompile(`^(\d{1,3})\s*(?:[-._)]\s*|\s+)(.+)$`)

// parseFileName turns "01 - Title" or "01. Title" into (1, "Title").
func parseFileName(s string) (int, string) {
	s = strings.TrimSpace(s)
	if m := leadingNumber.FindStringSubmatch(s); m != nil {
		n, _ := strconv.Atoi(m[1])
		return n, strings.TrimSpace(m[2])
	}
	return 0, s
}

func clean(s string) string {
	return strings.TrimSpace(strings.ReplaceAll(s, "\x00", ""))
}
