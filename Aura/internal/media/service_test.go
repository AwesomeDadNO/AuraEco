package media

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"math"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// ebmlEl encodes one Matroska element with an 8-byte size.
func ebmlEl(id []byte, body ...[]byte) []byte {
	var b []byte
	for _, x := range body {
		b = append(b, x...)
	}
	size := make([]byte, 8)
	binary.BigEndian.PutUint64(size, uint64(len(b)))
	size[0] = 0x01
	return append(append(append([]byte{}, id...), size...), b...)
}

func uintBytes(v uint64) []byte {
	b := make([]byte, 8)
	binary.BigEndian.PutUint64(b, v)
	return b
}

func fakeMKV() []byte {
	dur := make([]byte, 8)
	binary.BigEndian.PutUint64(dur, math.Float64bits(5400000))
	info := ebmlEl([]byte{0x15, 0x49, 0xA9, 0x66}, ebmlEl([]byte{0x2A, 0xD7, 0xB1}, uintBytes(1000000)), ebmlEl([]byte{0x44, 0x89}, dur))
	video := ebmlEl([]byte{0xAE}, ebmlEl([]byte{0x83}, []byte{1}), ebmlEl([]byte{0x86}, []byte("V_MPEG4/ISO/AVC")),
		ebmlEl([]byte{0xE0}, ebmlEl([]byte{0xB0}, uintBytes(1920)), ebmlEl([]byte{0xBA}, uintBytes(1080))))
	audio := ebmlEl([]byte{0xAE}, ebmlEl([]byte{0x83}, []byte{2}), ebmlEl([]byte{0x86}, []byte("A_AAC")), ebmlEl([]byte{0x22, 0xB5, 0x9C}, []byte("nor")))
	sub := ebmlEl([]byte{0xAE}, ebmlEl([]byte{0x83}, []byte{17}), ebmlEl([]byte{0x86}, []byte("S_TEXT/UTF8")), ebmlEl([]byte{0x55, 0xAA}, []byte{1}))
	tracks := ebmlEl([]byte{0x16, 0x54, 0xAE, 0x6B}, video, audio, sub)
	seg := append([]byte{0x18, 0x53, 0x80, 0x67, 0x01, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF}, info...)
	seg = append(seg, tracks...)
	seg = append(seg, ebmlEl([]byte{0x1F, 0x43, 0xB6, 0x75}, make([]byte, 64))...)
	return append(ebmlEl([]byte{0x1A, 0x45, 0xDF, 0xA3}, ebmlEl([]byte{0x42, 0x82}, []byte("matroska"))), seg...)
}

func TestProbeMKV(t *testing.T) {
	p := filepath.Join(t.TempDir(), "x.mkv")
	if err := os.WriteFile(p, fakeMKV(), 0o644); err != nil {
		t.Fatal(err)
	}
	pr := ProbeFile(p)
	if pr.DurationMs != 5400000 || pr.Width != 1920 || pr.Height != 1080 || pr.VideoCodec != "h264" || pr.Resolution() != "1080p" {
		t.Fatalf("probe: %+v", pr)
	}
	if len(pr.Audio) != 1 || pr.Audio[0].Lang != "nor" || len(pr.Subtitles) != 1 || !pr.Subtitles[0].Forced || pr.Subtitles[0].Codec != "srt" {
		t.Fatalf("tracks: %+v", pr)
	}
}

func TestSubtitlesToVTT(t *testing.T) {
	cp := []byte("1\r\n00:00:01,500 --> 00:00:03,000\r\nBl\xe5b\xe6r og \xf8l \x96 ja\r\n")
	vtt, ok := ToVTT(cp, "srt")
	if !ok || !strings.HasPrefix(string(vtt), "WEBVTT\n\n") || !strings.Contains(string(vtt), "00:00:01.500 --> 00:00:03.000") || !strings.Contains(string(vtt), "Blåbær og øl – ja") {
		t.Fatalf("vtt: %q", vtt)
	}
}

func write(t *testing.T, root, rel string, data []byte) string {
	t.Helper()
	p := filepath.Join(root, filepath.FromSlash(rel))
	if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(p, data, 0o644); err != nil {
		t.Fatal(err)
	}
	return p
}

// fakeTMDB knows one film and one series.
func fakeTMDB(t *testing.T) *int {
	calls := new(int)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		*calls++
		if strings.HasPrefix(r.URL.Path, "/img/") {
			_, _ = w.Write([]byte("JPEG")) // TMDB's picture host needs no key
			return
		}
		if r.URL.Query().Get("api_key") != "0123456789abcdef0123456789abcdef" {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		q := r.URL.Query().Get("query")
		var out any
		switch {
		case r.URL.Path == "/search/movie" && strings.EqualFold(q, "kon-tiki"):
			out = map[string]any{"results": []any{map[string]any{"id": 70, "title": "Kon-Tiki", "release_date": "2012-08-24"}}}
		case r.URL.Path == "/search/movie":
			out = map[string]any{"results": []any{}}
		case r.URL.Path == "/movie/70":
			out = map[string]any{"id": 70, "title": "Kon-Tiki", "original_title": "Kon-Tiki", "release_date": "2012-08-24", "overview": "Thor Heyerdahl krysser Stillehavet.",
				"poster_path": "/kt.jpg", "runtime": 118, "genres": []any{map[string]any{"name": "Eventyr"}}, "credits": map[string]any{"cast": []any{map[string]any{"name": "Pål Sverre Hagen"}}}}
		case r.URL.Path == "/search/tv":
			out = map[string]any{"results": []any{map[string]any{"id": 9, "name": "Lilyhammer", "first_air_date": "2012-01-25"}}}
		case r.URL.Path == "/tv/9":
			out = map[string]any{"id": 9, "name": "Lilyhammer", "first_air_date": "2012-01-25", "number_of_seasons": 3}
		case r.URL.Path == "/tv/9/season/1":
			out = map[string]any{"episodes": []any{map[string]any{"episode_number": 1, "name": "Ny i byen"}, map[string]any{"episode_number": 2, "name": "Lammet"}}}
		default:
			w.WriteHeader(http.StatusNotFound)
			return
		}
		_ = json.NewEncoder(w).Encode(out)
	}))
	t.Cleanup(srv.Close)
	oldBase, oldImg := tmdbBase, tmdbImages
	tmdbBase, tmdbImages = srv.URL, srv.URL+"/img/"
	t.Cleanup(func() { tmdbBase, tmdbImages = oldBase, oldImg })
	return calls
}

func TestLibraryTidyAndUndo(t *testing.T) {
	calls := fakeTMDB(t)
	lib := t.TempDir()
	data := t.TempDir()
	mkv := fakeMKV()
	write(t, lib, "Nedlastinger/Kon-Tiki.2012.NORWEGIAN.1080p.WEB-DL/grp-kontiki.mkv", mkv)
	write(t, lib, "Nedlastinger/Kon-Tiki.2012.NORWEGIAN.1080p.WEB-DL/grp-kontiki.no.srt", []byte("1\n00:00:01,000 --> 00:00:02,000\nHei\n"))
	write(t, lib, "Nedlastinger/Kon-Tiki.2012.NORWEGIAN.1080p.WEB-DL/poster.jpg", []byte("JPEG"))
	write(t, lib, "Nedlastinger/Kon-Tiki.2012.NORWEGIAN.1080p.WEB-DL/Kon-Tiki.2012.sample.mkv", []byte("sample"))
	write(t, lib, "Lilyhammer.S01E01.720p.HDTV.mkv", []byte("ep1"))
	write(t, lib, "Lilyhammer.S01E02.720p.HDTV.mkv", []byte("ep2"))
	write(t, lib, "Lilyhammer.S01E02.720p.HDTV.nor.srt", []byte("sub"))
	write(t, lib, "Telefon/VID_20230617_141502.mp4", []byte("home"))
	write(t, lib, "a-ha - Take On Me (Official Video).mp4", []byte("mv"))
	write(t, lib, "Ukjent Klipp.mp4", []byte("x"))
	write(t, lib, "Nedlastinger/.DS_Store", []byte("x"))

	store, err := config.Open(filepath.Join(data, "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	if _, err := store.Update(func(c *config.Config) error {
		c.MediaManager = config.MediaManager{Enabled: true, Folders: []config.MediaFolder{{Path: lib, Kind: "auto"}},
			TMDBKey: "0123456789abcdef0123456789abcdef", Language: "nb-NO", Organize: config.MediaOrganize{Enabled: true}}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	s := New(store, data)
	ctx := context.Background()
	if err := s.scan(ctx); err != nil {
		t.Fatal(err)
	}
	ix := s.Index()
	st := ix.Stats()
	if st.Movies != 2 || st.Shows != 1 || st.Episodes != 2 || st.Home != 1 || st.Music != 1 {
		t.Fatalf("stats: %+v", st)
	}
	var kt *MovieGroup
	for _, m := range ix.Movies {
		if m.Title == "Kon-Tiki" {
			kt = m
		}
	}
	if kt == nil || kt.Year != 2012 || len(kt.Files) != 1 || kt.Files[0].Probe.Width != 1920 || len(kt.Files[0].Subs) != 1 || kt.Files[0].Subs[0].Lang != "no" || kt.Files[0].LocalPoster() == "" {
		t.Fatalf("kon-tiki: %+v", kt)
	}

	if err := s.enrich(ctx, "0123456789abcdef0123456789abcdef", "nb-NO"); err != nil {
		t.Fatal(err)
	}
	if m := s.MovieMeta(kt); m == nil || m.Overview == "" || m.Runtime != 118 || m.Cast[0] != "Pål Sverre Hagen" {
		t.Fatalf("meta: %+v", m)
	}
	// "Ukjent Klipp" has no year and TMDB does not know it: it counts as unsorted, not as a film.
	unmatched := 0
	for _, m := range ix.Movies {
		if s.Unmatched(m) {
			unmatched++
		}
	}
	if unmatched != 1 {
		t.Fatalf("unmatched: %d", unmatched)
	}
	if em := s.EpisodeMeta(ix.Shows[0], ix.Shows[0].Episodes[1]); em == nil || em.Name != "Lammet" {
		t.Fatalf("episode: %+v", em)
	}
	before := *calls
	if err := s.enrich(ctx, "0123456789abcdef0123456789abcdef", "nb-NO"); err != nil || *calls != before {
		t.Fatalf("second lookup was not cached: %v, %d calls", err, *calls-before)
	}
	if p, err := s.Image(ctx, "w342", "/kt.jpg"); err != nil || !strings.HasSuffix(p, "kt.jpg") {
		t.Fatalf("image: %v", err)
	}

	plan, err := s.Plan()
	if err != nil {
		t.Fatal(err)
	}
	want := map[string]bool{
		"Movies/Kon-Tiki (2012)/Kon-Tiki (2012) - 1080p.mkv":                     true,
		"Series/Lilyhammer (2012)/Season 01/Lilyhammer - S01E01 - Ny i byen.mkv": true,
		"Series/Lilyhammer (2012)/Season 01/Lilyhammer - S01E02 - Lammet.mkv":    true,
		"Home Videos/2023/Telefon/VID_20230617_141502.mp4":                       true,
		"Music Videos/a-ha/a-ha - Take On Me.mp4":                                true,
	}
	for _, m := range plan {
		rel, _ := filepath.Rel(lib, m.To)
		if !want[filepath.ToSlash(rel)] || m.Problem != "" {
			t.Errorf("unexpected move %s → %s (%s)", m.From, rel, m.Problem)
		}
		delete(want, filepath.ToSlash(rel))
	}
	if len(want) != 0 {
		t.Fatalf("missing moves: %v", want)
	}

	b, err := s.Apply(nil)
	if err != nil || len(b.Moves) != 5 || len(b.Failed) != 0 {
		t.Fatalf("apply: %+v %v", b, err)
	}
	for _, p := range []string{
		"Movies/Kon-Tiki (2012)/Kon-Tiki (2012) - 1080p.mkv", "Movies/Kon-Tiki (2012)/Kon-Tiki (2012) - 1080p.no.srt", "Movies/Kon-Tiki (2012)/poster.jpg",
		"Series/Lilyhammer (2012)/Season 01/Lilyhammer - S01E02 - Lammet.nor.srt", "Ukjent Klipp.mp4",
		"Nedlastinger/Kon-Tiki.2012.NORWEGIAN.1080p.WEB-DL/Kon-Tiki.2012.sample.mkv", // samples are left alone
	} {
		if _, err := os.Stat(filepath.Join(lib, p)); err != nil {
			t.Errorf("after tidying, %s is missing", p)
		}
	}
	if _, err := os.Stat(filepath.Join(lib, "Telefon")); !os.IsNotExist(err) {
		t.Error("the emptied Telefon folder was left behind")
	}
	if err := s.scan(ctx); err != nil {
		t.Fatal(err)
	}
	if again, _ := s.Plan(); len(again) != 0 {
		t.Fatalf("a second tidy-up wants to move %d files", len(again))
	}

	if _, err := s.Undo(b.ID); err != nil {
		t.Fatal(err)
	}
	for _, p := range []string{"Nedlastinger/Kon-Tiki.2012.NORWEGIAN.1080p.WEB-DL/grp-kontiki.mkv", "Nedlastinger/Kon-Tiki.2012.NORWEGIAN.1080p.WEB-DL/grp-kontiki.no.srt",
		"Nedlastinger/Kon-Tiki.2012.NORWEGIAN.1080p.WEB-DL/poster.jpg", "Telefon/VID_20230617_141502.mp4", "Lilyhammer.S01E02.720p.HDTV.nor.srt"} {
		if _, err := os.Stat(filepath.Join(lib, p)); err != nil {
			t.Errorf("after undo, %s is missing", p)
		}
	}
	for _, d := range []string{"Movies", "Series", "Home Videos", "Music Videos"} {
		if _, err := os.Stat(filepath.Join(lib, d)); !os.IsNotExist(err) {
			t.Errorf("after undo, the empty %s folder was left", d)
		}
	}
	if _, err := s.Undo(b.ID); err == nil {
		t.Fatal("undid twice")
	}
	if h := s.History(); len(h) != 1 || !h[0].Undone {
		t.Fatalf("history: %+v", h)
	}
}

func TestTidyNeverOverwrites(t *testing.T) {
	lib, data := t.TempDir(), t.TempDir()
	write(t, lib, "Heat.1995.mkv", []byte("a"))
	write(t, lib, "Movies/Heat (1995)/Heat (1995).mkv", []byte("already there"))
	store, _ := config.Open(filepath.Join(data, "config.json"))
	_, _ = store.Update(func(c *config.Config) error {
		c.MediaManager = config.MediaManager{Enabled: true, Folders: []config.MediaFolder{{Path: lib}}, Organize: config.MediaOrganize{Enabled: true}}
		return nil
	})
	s := New(store, data)
	if err := s.scan(context.Background()); err != nil {
		t.Fatal(err)
	}
	plan, _ := s.Plan()
	i := slices.IndexFunc(plan, func(m Move) bool { return strings.HasSuffix(m.From, "Heat.1995.mkv") })
	if i < 0 || plan[i].Problem == "" {
		t.Fatalf("plan: %+v", plan)
	}
	if _, err := s.Apply(nil); err == nil {
		t.Fatal("moved onto an existing file")
	}
	if b, _ := os.ReadFile(filepath.Join(lib, "Movies/Heat (1995)/Heat (1995).mkv")); string(b) != "already there" {
		t.Fatal("overwrote a file")
	}

	// Corrections survive a rescan.
	f := s.Index().Files[plan[i].FileID]
	if err := s.Correct(f.ID, Guess{Kind: HomeVideo, Title: "Ferie"}); err != nil {
		t.Fatal(err)
	}
	time.Sleep(10 * time.Millisecond)
	if err := s.scan(context.Background()); err != nil {
		t.Fatal(err)
	}
	if g := s.Index().Files[f.ID]; g == nil || g.Kind != HomeVideo || !g.Corrected {
		t.Fatalf("correction: %+v", g)
	}
}
