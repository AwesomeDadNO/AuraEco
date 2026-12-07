package library

import (
	"bytes"
	"context"
	"encoding/binary"
	"image"
	"image/color"
	"image/jpeg"
	"image/png"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// flacFile builds a FLAC header (no audio frames) with STREAMINFO, Vorbis
// comments and optionally an embedded PNG picture — enough for tag readers.
func flacFile(t *testing.T, seconds int, tags map[string]string, picture []byte) []byte {
	t.Helper()
	var b bytes.Buffer
	b.WriteString("fLaC")
	block := func(typ byte, last bool, data []byte) {
		if last {
			typ |= 0x80
		}
		b.WriteByte(typ)
		b.Write([]byte{byte(len(data) >> 16), byte(len(data) >> 8), byte(len(data))})
		b.Write(data)
	}
	si := make([]byte, 34)
	binary.BigEndian.PutUint16(si[0:], 4096)
	binary.BigEndian.PutUint16(si[2:], 4096)
	packed := uint64(44100)<<44 | uint64(2-1)<<41 | uint64(16-1)<<36 | uint64(44100*seconds)
	binary.BigEndian.PutUint64(si[10:], packed)
	block(0, false, si)

	var vc bytes.Buffer
	le := func(n int) { binary.Write(&vc, binary.LittleEndian, uint32(n)) }
	le(4)
	vc.WriteString("test")
	le(len(tags))
	for k, v := range tags {
		le(len(k) + 1 + len(v))
		vc.WriteString(k + "=" + v)
	}
	block(4, picture == nil, vc.Bytes())

	if picture != nil {
		var p bytes.Buffer
		be := func(n int) { binary.Write(&p, binary.BigEndian, uint32(n)) }
		be(3) // front cover
		be(len("image/png"))
		p.WriteString("image/png")
		be(0)
		be(0)
		be(0)
		be(0)
		be(0)
		be(len(picture))
		p.Write(picture)
		block(6, true, p.Bytes())
	}
	return b.Bytes()
}

func pngImage(t *testing.T, w, h int) []byte {
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			img.Set(x, y, color.RGBA{200, 30, 30, 255})
		}
	}
	var b bytes.Buffer
	png.Encode(&b, img)
	return b.Bytes()
}

func write(t *testing.T, path string, data []byte) {
	t.Helper()
	os.MkdirAll(filepath.Dir(path), 0o755)
	if err := os.WriteFile(path, data, 0o644); err != nil {
		t.Fatal(err)
	}
}

func TestTagsAlbumsCoversAndCache(t *testing.T) {
	root := t.TempDir()
	art := pngImage(t, 1200, 1200)
	write(t, filepath.Join(root, "x", "a.flac"), flacFile(t, 180, map[string]string{
		"TITLE": "Hurricane", "ARTIST": "Kanye West", "ALBUMARTIST": "Kanye West", "ALBUM": "Donda",
		"TRACKNUMBER": "2", "DISCNUMBER": "1", "DATE": "2021", "GENRE": "Hip-Hop",
	}, art))
	write(t, filepath.Join(root, "x", "b.flac"), flacFile(t, 120, map[string]string{
		"TITLE": "Donda Chant", "ARTIST": "Kanye West", "ALBUMARTIST": "Kanye West", "ALBUM": "Donda", "TRACKNUMBER": "1",
	}, nil))
	// No tags, cover file next to it, artist/album from folders.
	write(t, filepath.Join(root, "Björk", "Homogenic", "03. Jóga.flac"), flacFile(t, 60, map[string]string{}, nil))
	var cover bytes.Buffer
	jpeg.Encode(&cover, image.NewRGBA(image.Rect(0, 0, 50, 50)), nil)
	write(t, filepath.Join(root, "Björk", "Homogenic", "Folder.JPG"), cover.Bytes())

	l := New(func() []string { return []string{root, filepath.Join(root, "x"), ""} }, t.TempDir())
	if err := l.Scan(context.Background()); err != nil {
		t.Fatal(err)
	}
	ix := l.Index()
	if s := ix.Stats(); s.Tracks != 3 || s.Albums != 2 || s.Artists != 2 {
		t.Fatalf("stats %+v", s)
	}

	var donda *Album
	for _, a := range ix.Albums("name") {
		if a.Title == "Donda" {
			donda = a
		}
	}
	if donda == nil || donda.Year != 2021 || donda.TrackCount != 2 || donda.DurationMs != 300_000 || !donda.HasCover || donda.Genre != "Hip-Hop" {
		t.Fatalf("donda %+v", donda)
	}
	tracks := ix.AlbumTracks(donda)
	if tracks[0].Title != "Donda Chant" || tracks[1].Title != "Hurricane" || tracks[1].DurationMs != 180_000 {
		t.Fatalf("order %s, %s", tracks[0].Title, tracks[1].Title)
	}

	joga := ix.Search("joga")
	if len(joga) != 1 || joga[0].Title != "Jóga" || joga[0].TrackNo != 3 || joga[0].Artist != "Björk" || joga[0].Album != "Homogenic" || joga[0].DurationMs != 60_000 {
		t.Fatalf("joga %+v", joga)
	}
	if r := ix.Find("bjork", 10); len(r.Artists) != 1 || len(r.Albums) != 1 {
		t.Fatalf("find bjork %+v", r)
	}
	if r := ix.Find("donda", 10); len(r.Albums) != 1 || r.Tracks[0].Title != "Donda Chant" {
		t.Fatalf("find donda ranks prefix first: %+v", r.Tracks[0])
	}

	// Embedded art, resized and cached.
	img, mime, err := l.Cover(donda, 256)
	if err != nil || mime != "image/jpeg" {
		t.Fatal(err, mime)
	}
	cfg, _, err := image.DecodeConfig(bytes.NewReader(img))
	if err != nil || cfg.Width != 256 || cfg.Height != 256 {
		t.Fatalf("cover %+v %v", cfg, err)
	}
	if _, err := os.Stat(l.coverCachePath(donda, 256)); err != nil || !strings.HasPrefix(filepath.Base(l.coverCachePath(donda, 256)), donda.ID+"-256-") {
		t.Fatal("cover not cached")
	}
	if orig, mime, _ := l.Cover(donda, 0); mime != "image/png" || !bytes.Equal(orig, art) {
		t.Fatal("original cover differs")
	}
	homo := ix.Album(joga[0].AlbumID)
	if _, _, err := l.Cover(homo, 128); err != nil {
		t.Fatalf("folder cover: %v", err)
	}

	// Rescan reuses the cache; a changed file is re-read; a removed file disappears.
	v1 := ix.Version
	l.Scan(context.Background())
	if l.Index().Version != v1 {
		t.Fatal("version changed without changes")
	}
	write(t, filepath.Join(root, "x", "b.flac"), flacFile(t, 120, map[string]string{"TITLE": "Renamed", "ARTIST": "Kanye West", "ALBUMARTIST": "Kanye West", "ALBUM": "Donda"}, nil))
	future := time.Now().Add(time.Minute)
	os.Chtimes(filepath.Join(root, "x", "b.flac"), future, future)
	os.Remove(filepath.Join(root, "Björk", "Homogenic", "03. Jóga.flac"))
	l.Scan(context.Background())
	ix = l.Index()
	if ix.Version == v1 || len(ix.Search("renamed")) != 1 || ix.Stats().Tracks != 2 || ix.Stats().Artists != 1 {
		t.Fatalf("after change: %+v", ix.Stats())
	}
}

func TestParseFileName(t *testing.T) {
	for in, want := range map[string]struct {
		n int
		s string
	}{
		"01 - Title":   {1, "Title"},
		"7. Title":     {7, "Title"},
		"12 Title":     {12, "Title"},
		"Title":        {0, "Title"},
		"1999":         {0, "1999"},
		"03_Song Name": {3, "Song Name"},
	} {
		if n, s := parseFileName(in); n != want.n || s != want.s {
			t.Errorf("%q -> %d %q", in, n, s)
		}
	}
}

func TestCleanDirsDropsNestedAndMissing(t *testing.T) {
	root := t.TempDir()
	sub := filepath.Join(root, "sub")
	os.Mkdir(sub, 0o755)
	got := cleanDirs([]string{sub, root, "/no/such/dir", "", root})
	if len(got) != 1 || got[0] != root {
		t.Fatalf("got %v", got)
	}
}

func TestPage(t *testing.T) {
	s := []int{1, 2, 3, 4, 5}
	if got := Page(s, 3, 10); len(got) != 2 || got[0] != 4 {
		t.Fatal(got)
	}
	if got := Page(s, 9, 2); len(got) != 0 {
		t.Fatal(got)
	}
}

func TestChangedAndRunPicksUpNewFiles(t *testing.T) {
	root := t.TempDir()
	write(t, filepath.Join(root, "A", "Album", "01.flac"), flacFile(t, 60, map[string]string{"TITLE": "One", "ARTIST": "A", "ALBUM": "Album"}, nil))
	l := New(func() []string { return []string{root} }, t.TempDir())
	changes := make(chan *Index, 4)
	l.OnChange = func(ix *Index) { changes <- ix }
	if !l.Changed() {
		t.Fatal("never scanned, but not changed")
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go l.Run(ctx, 20*time.Millisecond, time.Hour)
	select {
	case ix := <-changes:
		if ix.Stats().Tracks != 1 {
			t.Fatalf("first scan: %+v", ix.Stats())
		}
	case <-time.After(5 * time.Second):
		t.Fatal("no first scan")
	}
	if l.Changed() {
		t.Fatal("changed right after a scan")
	}

	// A new album folder in an existing artist folder is noticed.
	time.Sleep(20 * time.Millisecond) // folder times have coarse resolution on some systems
	write(t, filepath.Join(root, "A", "Second", "01.flac"), flacFile(t, 60, map[string]string{"TITLE": "Two", "ARTIST": "A", "ALBUM": "Second"}, nil))
	select {
	case ix := <-changes:
		if ix.Stats().Tracks != 2 || ix.Stats().Albums != 2 {
			t.Fatalf("after add: %+v", ix.Stats())
		}
	case <-time.After(5 * time.Second):
		t.Fatal("new album not picked up")
	}

	// Removing a file is noticed too; an unchanged library is not rescanned.
	os.Remove(filepath.Join(root, "A", "Album", "01.flac"))
	select {
	case ix := <-changes:
		if ix.Stats().Tracks != 1 {
			t.Fatalf("after remove: %+v", ix.Stats())
		}
	case <-time.After(5 * time.Second):
		t.Fatal("removal not picked up")
	}
	select {
	case <-changes:
		t.Fatal("OnChange without a change")
	case <-time.After(100 * time.Millisecond):
	}
}
