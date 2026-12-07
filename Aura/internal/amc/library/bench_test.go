package library

import (
	"fmt"
	"image"
	"image/color"
	"testing"
	"time"
)

// benchIndex is a library about the size of a large home collection:
// 400 artists, 2,000 albums, 24,000 tracks.
func benchIndex(b testing.TB) *Index {
	b.Helper()
	var tracks []*Track
	at := time.Date(2024, 1, 1, 0, 0, 0, 0, time.UTC)
	for a := 0; a < 400; a++ {
		artist := fmt.Sprintf("Artíst %03d Björk", a)
		for al := 0; al < 5; al++ {
			album := fmt.Sprintf("Album %d of %s", al, artist)
			for t := 1; t <= 12; t++ {
				tracks = append(tracks, &Track{
					Title: fmt.Sprintf("Song %d from %s", t, album), Artist: artist, Album: album,
					Year: 1990 + al, TrackNo: t, Format: "flac", DurationMs: 200000,
					Path:    fmt.Sprintf("/music/%s/%s/%02d.flac", artist, album, t),
					ModTime: at, AddedAt: at.Add(time.Duration(a*60+al) * time.Hour),
				})
			}
		}
	}
	return buildIndex(tracks, at)
}

func BenchmarkBuildIndex(b *testing.B) {
	ix := benchIndex(b)
	tracks := ix.Tracks()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		cp := make([]*Track, len(tracks))
		for j, t := range tracks {
			c := *t
			cp[j] = &c
		}
		buildIndex(cp, time.Now())
	}
}

func BenchmarkFind(b *testing.B) {
	ix := benchIndex(b)
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		ix.Find("bjork song 7", 20)
	}
}

func BenchmarkFindAlbum(b *testing.B) {
	ix := benchIndex(b)
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		// A search result page checks 15 albums and 15 songs.
		for j := 0; j < 15; j++ {
			ix.FindAlbum("Artist 399 Bjork", "missing album")
			ix.FindTrack("Artist 399 Bjork", "missing song")
		}
	}
}

func BenchmarkAlbumsRecent(b *testing.B) {
	ix := benchIndex(b)
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		ix.Albums("recent")
	}
}

func BenchmarkDownscale(b *testing.B) {
	src := image.NewYCbCr(image.Rect(0, 0, 1500, 1500), image.YCbCrSubsampleRatio420)
	for i := range src.Y {
		src.Y[i] = uint8(i)
	}
	_ = color.RGBA{}
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		downscale(src, 512)
	}
}

func TestAlbumsUnderSiblings(t *testing.T) {
	at := time.Now()
	mk := func(path, album string) *Track {
		return &Track{Title: "t", Artist: "A", Album: album, Path: path, ModTime: at}
	}
	ix := buildIndex([]*Track{
		mk("/dl/Album/01.flac", "Album"),
		mk("/dl/Album/CD2/01.flac", "Album CD2"),
		mk("/dl/Album (Deluxe)/01.flac", "Deluxe"),
		mk("/dl/Album0/01.flac", "Zero"),
		mk("/dl/Albums/01.flac", "Other"),
	}, at)
	got := map[string]bool{}
	for _, al := range ix.AlbumsUnder("/dl/Album/") {
		got[al.Title] = true
	}
	if len(got) != 2 || !got["Album"] || !got["Album CD2"] {
		t.Fatalf("AlbumsUnder = %v", got)
	}
	if n := len(ix.AlbumsUnder("/dl/Nothing")); n != 0 {
		t.Fatalf("missing folder gave %d albums", n)
	}
}

func TestFindAlbumAndTrackFolded(t *testing.T) {
	at := time.Now()
	ix := buildIndex([]*Track{
		{Title: "Jóga", Artist: "Björk", Album: "Homogenic", Path: "/m/1.flac", ModTime: at},
		{Title: "Jóga", Artist: "Other", AlbumArtist: "Various", Album: "Hits", Path: "/m/2.flac", ModTime: at},
	}, at)
	if al := ix.FindAlbum(" bjork ", "HOMOGENIC"); al == nil || al.Title != "Homogenic" {
		t.Fatalf("FindAlbum = %+v", al)
	}
	if tr := ix.FindTrack("various", "joga"); tr == nil || tr.Album != "Hits" {
		t.Fatalf("FindTrack by album artist = %+v", tr)
	}
	if tr := ix.FindTrack("", "joga"); tr == nil {
		t.Fatal("FindTrack without artist")
	}
	if ix.FindTrack("nobody", "joga") != nil || ix.FindAlbum("björk", "nope") != nil {
		t.Fatal("false match")
	}
}
