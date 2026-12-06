package web

// AuraMediaEngine's API: the library for Aura apps (films, series, home videos, music videos), streaming
// with seeking, subtitles and posters, and the admin's folders, TMDB key and tidying.

import (
	"context"
	"crypto/hmac"
	"log"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auraconnect"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/liveguard"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/media"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/signurl"
)

type mediaWho struct {
	dev   config.Device
	admin bool
}

type mediaWhoKey struct{}

// mediaReader lets in the admin page, paired Aura devices and (for files and pictures) signed links.
// Playing needs the device's stream permission.
func (s *Server) mediaReader(h http.HandlerFunc, files bool) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var who mediaWho
		var mediaLease string
		if dev, ok := s.devices.AuthenticateToken(auth.BearerToken(r)); ok && auth.BearerToken(r) != "" {
			if !s.deviceTransportOK(w, r, dev) {
				return
			}
			who.dev = dev
		} else if _, ok := s.loggedIn(r); ok && r.Header.Get("Authorization") == "" {
			who.admin = true
		} else if dev, ok := signurl.Verify(s.store, r); ok && files {
			who.dev, who.admin = dev, dev.ID == "admin"
		} else {
			if files && r.URL.Query().Get("s") != "" {
				// A film or picture link that does not check out: expired, or signed for a device that is gone.
				log.Printf("Media: refused a link from %s for device %q (expired or not valid)", r.RemoteAddr, r.URL.Query().Get("d"))
			}
			writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "unpaired", "detail": "Pair this device with AuraCore first."})
			return
		}
		if liveguard.DeviceOnly(r.Context()) {
			profiles := who.dev.GrantedSyncProfiles()
			query := r.URL.Query()
			profile := query.Get("profile")
			if profile == "" && len(profiles) > 0 {
				profile = auraconnect.CanonicalProfile(profiles[0])
			}
			if profile == "" || !auraconnect.AllowsProfile(profiles, profile) {
				writeErr(w, http.StatusForbidden, "This device does not have access to that profile.")
				return
			}
			// Force the same authorized profile into the catalog's age filter.
			profile = auraconnect.CanonicalProfile(profile)
			continuation := r.Header.Get("X-Aura-Media-Lease")
			validContinuation := files && s.verifyMediaContinuation(continuation, r.URL.Path, who.dev.ID, profile)
			if files && !s.verifyGuardedMedia(r.URL.Path, query, who.dev.ID, profile) && !validContinuation {
				writeErr(w, http.StatusForbidden, "A signed AuraGuard library link is required.")
				return
			}
			if files {
				if !validContinuation {
					continuation = s.mediaContinuation(r.URL.Path, who.dev.ID, profile, time.Now().Add(4*time.Hour).Unix())
				}
				mediaLease = continuation
			}
			query.Set("profile", profile)
			r = r.Clone(r.Context())
			r.URL.RawQuery = query.Encode()
		}

		if !s.store.Get().MediaManager.Enabled {
			writeErr(w, http.StatusServiceUnavailable, "AuraMediaEngine is turned off.")
			return
		}
		if r.PathValue("kind") == "" && strings.Contains(r.URL.Path, "/stream/") && !who.admin && !who.dev.CanStream {
			writeErr(w, http.StatusForbidden, "This device may not stream.")
			return
		}
		if mediaLease != "" {
			w.Header().Set("X-Aura-Media-Lease", mediaLease)
		}
		h(w, r.WithContext(context.WithValue(r.Context(), mediaWhoKey{}, who)))
	})
}

func whoFrom(r *http.Request) mediaWho { w, _ := r.Context().Value(mediaWhoKey{}).(mediaWho); return w }

// ---- Views -------------------------------------------------------------------

type mediaView struct {
	s              *Server
	ix             *media.Index
	sign           *signurl.Signer
	guardedProfile string
	guardedSecret  string
	guardedExpiry  int64
	who            mediaWho
	cfg            config.MediaManager
	// The viewer: an app asks with ?profile=<id>; kids and teens get the age limits.
	maxAge      int // -1: no limit
	hideUnrated bool
	noHome      bool
	country     string
	subLang     string
}

func (s *Server) mediaView(r *http.Request) mediaView {
	who := whoFrom(r)
	id := who.dev.ID
	if who.admin {
		id = "admin"
	}
	cfg := s.store.Get().MediaManager
	v := mediaView{s: s, ix: s.media.Index(), sign: signurl.For(s.store, id), who: who, cfg: cfg, maxAge: -1}
	if liveguard.DeviceOnly(r.Context()) {
		v.guardedProfile = r.URL.Query().Get("profile")
		v.guardedSecret = signurl.Secret(s.store)
		v.guardedExpiry = time.Now().Add(time.Hour).Unix()
	}
	v.country = strings.ToUpper(strings.TrimSpace(cfg.Access.Country))
	if v.country == "" {
		v.country = media.CountryFromLocale(cfg.Language)
	}
	v.subLang = cfg.Playback.SubtitleLang
	if v.subLang == "" {
		v.subLang = media.LangFromLocale(cfg.Language)
	}
	if pid := r.URL.Query().Get("profile"); pid != "" && s.db != nil {
		if profiles, err := s.db.GetUserProfiles(r.Context()); err == nil {
			for _, p := range profiles {
				if p.ProfileID != pid {
					continue
				}
				switch {
				case p.AgeGroup == "child" || p.AgeGroup == "kids" || (p.IsKids && p.AgeGroup != "teen"):
					v.maxAge, v.hideUnrated = ageOr(cfg.Access.KidsMaxAge, 6), !cfg.Access.ShowUnratedToKids
				case p.AgeGroup == "teen":
					v.maxAge = ageOr(cfg.Access.TeenMaxAge, 15)
				}
				v.noHome = v.maxAge >= 0 && cfg.Access.HomeVideos == "adults"
			}
		}
	}
	return v
}

func ageOr(v, def int) int {
	switch {
	case v == 0:
		return def
	case v >= 99:
		return -1
	}
	return v
}

// allowed applies the viewer's age limit to a film or series.
func (v mediaView) allowed(meta *media.Meta) bool {
	if v.maxAge < 0 {
		return true
	}
	age, ok := meta.AgeLimit(v.country)
	if !ok {
		return !v.hideUnrated
	}
	return age <= v.maxAge
}

func (v mediaView) shows() []*media.ShowGroup {
	var out []*media.ShowGroup
	for _, sh := range v.ix.Shows {
		if v.allowed(v.s.media.ShowMeta(sh)) {
			out = append(out, sh)
		}
	}
	return out
}

func (v mediaView) homeVideos() []*media.File {
	if v.noHome {
		return nil
	}
	return v.ix.Home
}

func (s *Server) verifyGuardedMedia(path string, query url.Values, device, profile string) bool {
	expiry, err := strconv.ParseInt(query.Get("e"), 10, 64)
	secret := s.store.Get().URLSecret
	if err != nil || expiry < time.Now().Unix() || secret == "" {
		return false
	}
	expected := signurl.New(secret, device+"\x00"+profile, expiry).Sum("AuraGuard media v1 " + path)
	return hmac.Equal([]byte(expected), []byte(query.Get("ag")))
}

func (v mediaView) url(p string) string {
	if v.guardedProfile != "" {
		if v.guardedSecret == "" {
			return ""
		}
		signer := signurl.New(v.guardedSecret, v.who.dev.ID+"\x00"+v.guardedProfile, v.guardedExpiry)
		query := url.Values{"profile": {v.guardedProfile}, "e": {strconv.FormatInt(v.guardedExpiry, 10)}, "ag": {signer.Sum("AuraGuard media v1 " + p)}}
		return p + "?" + query.Encode()
	}
	if v.who.admin && v.who.dev.ID == "" {
		return p // the admin page has its cookie
	}
	return v.sign.URL(p)
}

type subView struct {
	ID     string `json:"id"`
	Lang   string `json:"lang,omitempty"`
	Forced bool   `json:"forced,omitempty"`
	SDH    bool   `json:"sdh,omitempty"`
	Format string `json:"format"`
	URL    string `json:"url"`     // WebVTT for .srt/.vtt, the file itself otherwise
	RawURL string `json:"raw_url"` // the file as it is (UTF-8)
}

type fileView struct {
	ID         string            `json:"id"`
	Kind       media.Kind        `json:"kind"`
	Title      string            `json:"title"`
	Quality    string            `json:"quality,omitempty"`
	Edition    string            `json:"edition,omitempty"`
	Size       int64             `json:"size"`
	DurationMs int64             `json:"duration_ms,omitempty"`
	Width      int               `json:"width,omitempty"`
	Height     int               `json:"height,omitempty"`
	Container  string            `json:"container"`
	Mime       string            `json:"mime"`
	StreamURL  string            `json:"stream_url"`
	Subtitles  []subView         `json:"subtitles"`
	Embedded   []media.TrackInfo `json:"embedded_subtitles,omitempty"`
	Choice     *media.Choice     `json:"choice,omitempty"` // audio and subtitles to start with (films and episodes)
	Audio      []media.TrackInfo `json:"audio,omitempty"`
	Added      time.Time         `json:"added_at"`
	// Admin only.
	Rel       string       `json:"rel,omitempty"`
	Guess     *media.Guess `json:"guess,omitempty"`
	Corrected bool         `json:"corrected,omitempty"`
}

func (v mediaView) file(f *media.File) fileView {
	out := fileView{ID: f.ID, Kind: f.Kind, Title: f.Title, Quality: f.Quality, Edition: f.Edition, Size: f.Size, DurationMs: f.Probe.DurationMs,
		Width: f.Probe.Width, Height: f.Probe.Height, Container: strings.TrimPrefix(strings.ToLower(filepath.Ext(f.Path)), "."),
		Mime: media.MimeType(f.Path), StreamURL: v.url("/api/v1/media/stream/" + f.ID), Subtitles: []subView{},
		Embedded: f.Probe.Subtitles, Audio: f.Probe.Audio, Added: f.ModTime}
	for _, sb := range f.Subs {
		out.Subtitles = append(out.Subtitles, subView{ID: sb.ID, Lang: sb.Lang, Forced: sb.Forced, SDH: sb.SDH, Format: sb.Format,
			URL: v.url("/api/v1/media/subtitles/" + sb.ID), RawURL: v.url("/api/v1/media/subtitles/"+sb.ID) + rawSuffix(v)})
	}
	if f.Kind == media.Movie || f.Kind == media.Episode {
		c := media.Choose(f, v.cfg.Playback, v.subLang)
		out.Choice = &c
	}
	if v.who.admin {
		g := f.Guess
		out.Rel, out.Guess, out.Corrected = f.Rel, &g, f.Corrected
	}
	return out
}

func rawSuffix(v mediaView) string {
	if v.who.admin && v.who.dev.ID == "" {
		return "?raw=1"
	}
	return "&raw=1"
}

type movieView struct {
	ID          string     `json:"id"`
	Title       string     `json:"title"`
	Year        int        `json:"year,omitempty"`
	Original    string     `json:"original_title,omitempty"`
	Overview    string     `json:"overview,omitempty"`
	Tagline     string     `json:"tagline,omitempty"`
	Genres      []string   `json:"genres,omitempty"`
	Rating      float64    `json:"rating,omitempty"`
	Runtime     int        `json:"runtime,omitempty"`
	Cast        []string   `json:"cast,omitempty"`
	TMDBID      int        `json:"tmdb_id,omitempty"`
	PosterURL   string     `json:"poster_url,omitempty"`
	BackdropURL string     `json:"backdrop_url,omitempty"`
	Quality     string     `json:"quality,omitempty"`
	DurationMs  int64      `json:"duration_ms,omitempty"`
	Added       time.Time  `json:"added_at"`
	Versions    int        `json:"versions"`
	Age         *int       `json:"age_limit,omitempty"`
	AgeRating   string     `json:"age_rating,omitempty"`
	Files       []fileView `json:"files,omitempty"`
	Extras      []fileView `json:"extras,omitempty"`
}

func (v mediaView) movie(m *media.MovieGroup, full bool) movieView {
	out := movieView{ID: m.ID, Title: m.Title, Year: m.Year, Added: m.AddedAt, Versions: len(m.Files)}
	files := media.OrderVersions(m.Files, v.cfg.Playback.Quality)
	if len(files) > 0 {
		out.Quality, out.DurationMs = files[0].Quality, files[0].Probe.DurationMs
		if files[0].LocalPoster() != "" {
			out.PosterURL = v.url("/api/v1/media/image/poster/" + m.ID)
		}
	}
	if meta := v.s.media.MovieMeta(m); meta != nil {
		out.Title, out.Year, out.Original, out.Overview, out.Tagline = meta.Title, meta.Year, meta.Original, meta.Overview, meta.Tagline
		out.Genres, out.Rating, out.Runtime, out.Cast, out.TMDBID = meta.Genres, meta.Rating, meta.Runtime, meta.Cast, meta.TMDBID
		if age, ok := meta.AgeLimit(v.country); ok {
			out.Age, out.AgeRating = &age, meta.Ratings[v.country]
		}
		if meta.Poster != "" {
			out.PosterURL = v.url("/api/v1/media/image/poster/" + m.ID)
		}
		if meta.Backdrop != "" {
			out.BackdropURL = v.url("/api/v1/media/image/backdrop/" + m.ID)
		}
		if !full {
			out.Cast, out.Tagline = nil, ""
		}
	}
	if full {
		for _, f := range files {
			out.Files = append(out.Files, v.file(f))
		}
		for _, f := range m.Extras {
			out.Extras = append(out.Extras, v.file(f))
		}
	}
	return out
}

type episodeView struct {
	fileView
	Show       string `json:"show"`
	Season     int    `json:"season"`
	Episode    int    `json:"episode"`
	EpisodeEnd int    `json:"episode_end,omitempty"`
	Overview   string `json:"overview,omitempty"`
	AirDate    string `json:"air_date,omitempty"`
	StillURL   string `json:"still_url,omitempty"`
}

type seasonView struct {
	Number   int           `json:"number"`
	Name     string        `json:"name"`
	Episodes []episodeView `json:"episodes"`
}

type showView struct {
	ID          string       `json:"id"`
	Title       string       `json:"title"`
	Year        int          `json:"year,omitempty"`
	Overview    string       `json:"overview,omitempty"`
	Genres      []string     `json:"genres,omitempty"`
	Rating      float64      `json:"rating,omitempty"`
	Cast        []string     `json:"cast,omitempty"`
	TMDBID      int          `json:"tmdb_id,omitempty"`
	PosterURL   string       `json:"poster_url,omitempty"`
	BackdropURL string       `json:"backdrop_url,omitempty"`
	Seasons     int          `json:"season_count"`
	Age         *int         `json:"age_limit,omitempty"`
	Episodes    int          `json:"episode_count"`
	Added       time.Time    `json:"added_at"`
	SeasonList  []seasonView `json:"seasons,omitempty"`
}

func (v mediaView) show(sh *media.ShowGroup, full bool) showView {
	out := showView{ID: sh.ID, Title: sh.Title, Year: sh.Year, Episodes: len(sh.Episodes), Added: sh.AddedAt}
	seen := map[int]bool{}
	for _, e := range sh.Episodes {
		seen[e.Season] = true
	}
	out.Seasons = len(seen)
	if showPoster(sh) != "" {
		out.PosterURL = v.url("/api/v1/media/image/poster/" + sh.ID)
	}
	meta := v.s.media.ShowMeta(sh)
	if meta != nil {
		out.Title, out.Year, out.Overview, out.Genres, out.Rating, out.TMDBID = meta.Title, meta.Year, meta.Overview, meta.Genres, meta.Rating, meta.TMDBID
		if age, ok := meta.AgeLimit(v.country); ok {
			out.Age = &age
		}
		if full {
			out.Cast = meta.Cast
		}
		if meta.Poster != "" {
			out.PosterURL = v.url("/api/v1/media/image/poster/" + sh.ID)
		}
		if meta.Backdrop != "" {
			out.BackdropURL = v.url("/api/v1/media/image/backdrop/" + sh.ID)
		}
	}
	if !full {
		return out
	}
	for _, e := range sh.Episodes {
		ev := episodeView{fileView: v.file(e), Show: out.Title, Season: e.Season, Episode: e.Episode, EpisodeEnd: e.EpisodeEnd}
		if em := v.s.media.EpisodeMeta(sh, e); em != nil {
			if em.Name != "" {
				ev.Title = em.Name
			}
			ev.Overview, ev.AirDate = em.Overview, em.AirDate
			if em.Still != "" {
				ev.StillURL = v.url("/api/v1/media/image/still/" + e.ID)
			}
			if ev.DurationMs == 0 && em.Runtime > 0 {
				ev.DurationMs = int64(em.Runtime) * 60000
			}
		}
		if n := len(out.SeasonList); n == 0 || out.SeasonList[n-1].Number != e.Season {
			name := "Season " + strconv.Itoa(e.Season)
			if e.Season == 0 {
				name = "Specials"
			}
			out.SeasonList = append(out.SeasonList, seasonView{Number: e.Season, Name: name})
		}
		sv := &out.SeasonList[len(out.SeasonList)-1]
		sv.Episodes = append(sv.Episodes, ev)
	}
	return out
}

// showPoster finds poster.jpg / folder.jpg in the series folder (above the season folders).
func showPoster(sh *media.ShowGroup) string {
	if len(sh.Episodes) == 0 {
		return ""
	}
	f := sh.Episodes[0]
	dir := filepath.Dir(f.Path)
	for i := 0; i < 2 && dir != f.Root && len(dir) > len(f.Root); i++ {
		for _, n := range []string{"poster.jpg", "folder.jpg", "show.jpg", "poster.png", "cover.jpg"} {
			if _, err := os.Stat(filepath.Join(dir, n)); err == nil {
				return filepath.Join(dir, n)
			}
		}
		dir = filepath.Dir(dir)
	}
	return ""
}

type clipView struct {
	fileView
	Artist    string    `json:"artist,omitempty"`
	Date      time.Time `json:"date,omitzero"`
	PosterURL string    `json:"poster_url,omitempty"`
}

func (v mediaView) clip(f *media.File) clipView {
	c := clipView{fileView: v.file(f), Artist: f.Artist}
	if f.Kind == media.HomeVideo {
		c.Date = f.When()
	}
	if f.LocalPoster() != "" {
		c.PosterURL = v.url("/api/v1/media/image/poster/" + f.ID)
	}
	return c
}

// movies leaves out unsure films TMDB did not know (they are listed as unsorted).
func (v mediaView) movies() []*media.MovieGroup {
	var out []*media.MovieGroup
	for _, m := range v.ix.Movies {
		if !v.s.media.Unmatched(m) && v.allowed(v.s.media.MovieMeta(m)) {
			out = append(out, m)
		}
	}
	return out
}

func paged[T any](r *http.Request, all []T) ([]T, int) {
	off, _ := strconv.Atoi(r.URL.Query().Get("offset"))
	lim, _ := strconv.Atoi(r.URL.Query().Get("limit"))
	if lim <= 0 || lim > 500 {
		lim = 100
	}
	off = max(0, min(off, len(all)))
	return all[off:min(off+lim, len(all))], len(all)
}

func pageJSON(w http.ResponseWriter, items any, total int, version string) {
	writeJSON(w, http.StatusOK, map[string]any{"items": items, "total": total, "version": version})
}

// ---- Reader handlers ---------------------------------------------------------

func (s *Server) mediaHome(w http.ResponseWriter, r *http.Request) {
	v := s.mediaView(r)
	st := v.ix.Stats()
	movies := v.movies()
	shows := v.shows()
	st.Movies, st.Shows, st.Home = len(movies), len(shows), len(v.homeVideos())
	slices.SortFunc(movies, func(a, b *media.MovieGroup) int { return b.AddedAt.Compare(a.AddedAt) })
	slices.SortFunc(shows, func(a, b *media.ShowGroup) int { return b.AddedAt.Compare(a.AddedAt) })
	var rm []movieView
	for _, m := range movies[:min(20, len(movies))] {
		rm = append(rm, v.movie(m, false))
	}
	var rs []showView
	for _, sh := range shows[:min(20, len(shows))] {
		rs = append(rs, v.show(sh, false))
	}
	d := v.cfg.Display
	sections := d.Sections
	if len(sections) == 0 {
		sections = []string{"movies", "shows", "home", "music"}
	}
	if v.noHome {
		sections = slices.DeleteFunc(slices.Clone(sections), func(x string) bool { return x == "home" })
	}
	sortBy := d.Sort
	if sortBy == "" {
		sortBy = "title"
	}
	pb := v.cfg.Playback
	if pb.SubtitleMode == "" {
		pb.SubtitleMode = "auto"
	}
	if pb.Quality == "" {
		pb.Quality = "best"
	}
	pb.SubtitleLang = v.subLang
	if d.HideRecent {
		rm, rs = nil, nil
	}
	writeJSON(w, http.StatusOK, map[string]any{"stats": st, "recent_movies": rm, "recent_shows": rs, "version": v.ix.Version,
		"sections": sections, "sort": sortBy, "show_recent": !d.HideRecent, "playback": pb, "age_limit": v.maxAge})
}

func (s *Server) mediaMovies(w http.ResponseWriter, r *http.Request) {
	v := s.mediaView(r)
	all := v.movies()
	sortBy := r.URL.Query().Get("sort")
	if sortBy == "" {
		sortBy = v.cfg.Display.Sort
	}
	switch sortBy {
	case "added":
		slices.SortStableFunc(all, func(a, b *media.MovieGroup) int { return b.AddedAt.Compare(a.AddedAt) })
	case "year":
		slices.SortStableFunc(all, func(a, b *media.MovieGroup) int { return b.Year - a.Year })
	}
	page, total := paged(r, all)
	out := make([]movieView, 0, len(page))
	for _, m := range page {
		out = append(out, v.movie(m, false))
	}
	pageJSON(w, out, total, v.ix.Version)
}

func (s *Server) mediaMovie(w http.ResponseWriter, r *http.Request) {
	v := s.mediaView(r)
	m := v.ix.Movie(r.PathValue("id"))
	if m == nil || !v.allowed(s.media.MovieMeta(m)) {
		writeErr(w, http.StatusNotFound, "No such film.")
		return
	}
	writeJSON(w, http.StatusOK, v.movie(m, true))
}

func (s *Server) mediaShows(w http.ResponseWriter, r *http.Request) {
	v := s.mediaView(r)
	all := v.shows()
	if sortBy := r.URL.Query().Get("sort"); sortBy == "added" || (sortBy == "" && v.cfg.Display.Sort == "added") {
		slices.SortStableFunc(all, func(a, b *media.ShowGroup) int { return b.AddedAt.Compare(a.AddedAt) })
	}
	page, total := paged(r, all)
	out := make([]showView, 0, len(page))
	for _, sh := range page {
		out = append(out, v.show(sh, false))
	}
	pageJSON(w, out, total, v.ix.Version)
}

func (s *Server) mediaShow(w http.ResponseWriter, r *http.Request) {
	v := s.mediaView(r)
	sh := v.ix.Show(r.PathValue("id"))
	if sh == nil || !v.allowed(s.media.ShowMeta(sh)) {
		writeErr(w, http.StatusNotFound, "No such series.")
		return
	}
	writeJSON(w, http.StatusOK, v.show(sh, true))
}

func (s *Server) mediaHomeVideos(w http.ResponseWriter, r *http.Request) {
	v := s.mediaView(r)
	page, total := paged(r, v.homeVideos())
	out := make([]clipView, 0, len(page))
	for _, f := range page {
		out = append(out, v.clip(f))
	}
	pageJSON(w, out, total, v.ix.Version)
}

func (s *Server) mediaMusicVideos(w http.ResponseWriter, r *http.Request) {
	v := s.mediaView(r)
	page, total := paged(r, v.ix.Music)
	out := make([]clipView, 0, len(page))
	for _, f := range page {
		out = append(out, v.clip(f))
	}
	pageJSON(w, out, total, v.ix.Version)
}

func (s *Server) mediaUnsorted(w http.ResponseWriter, r *http.Request) {
	if !s.store.Get().MediaManager.Enabled {
		writeErr(w, http.StatusServiceUnavailable, "AuraMediaEngine is turned off.")
		return
	}
	v := mediaView{s: s, ix: s.media.Index(), who: mediaWho{admin: true}}
	all := slices.Clone(v.ix.Unsorted)
	for _, m := range v.ix.Movies {
		if s.media.Unmatched(m) {
			all = append(all, m.Files...)
		}
	}
	page, total := paged(r, all)
	out := make([]clipView, 0, len(page))
	for _, f := range page {
		out = append(out, v.clip(f))
	}
	pageJSON(w, out, total, v.ix.Version)
}

func (s *Server) mediaSearch(w http.ResponseWriter, r *http.Request) {
	v := s.mediaView(r)
	q := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("q")))
	if len(q) < 2 {
		writeJSON(w, http.StatusOK, map[string]any{"movies": []any{}, "shows": []any{}, "clips": []any{}})
		return
	}
	match := func(s ...string) bool {
		for _, x := range s {
			if strings.Contains(strings.ToLower(x), q) {
				return true
			}
		}
		return false
	}
	movies, shows, clips := []movieView{}, []showView{}, []clipView{}
	for _, m := range v.movies() {
		mv := v.movie(m, false)
		if match(mv.Title, mv.Original, m.Title) && len(movies) < 50 {
			movies = append(movies, mv)
		}
	}
	for _, sh := range v.shows() {
		sv := v.show(sh, false)
		if match(sv.Title, sh.Title) && len(shows) < 50 {
			shows = append(shows, sv)
		}
	}
	for _, f := range append(slices.Clone(v.homeVideos()), v.ix.Music...) {
		if match(f.Title, f.Artist) && len(clips) < 50 {
			clips = append(clips, v.clip(f))
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"movies": movies, "shows": shows, "clips": clips})
}

func (s *Server) mediaFile(w http.ResponseWriter, r *http.Request) {
	v := s.mediaView(r)
	f := v.ix.Files[r.PathValue("id")]
	if f == nil {
		writeErr(w, http.StatusNotFound, "No such file.")
		return
	}
	writeJSON(w, http.StatusOK, v.clip(f))
}

func (s *Server) mediaStream(w http.ResponseWriter, r *http.Request) {
	f := s.media.Index().Files[r.PathValue("id")]
	if f == nil {
		log.Printf("Media: %s asked for a file that is not in the library (scan again)", whoFrom(r).dev.Name)
		writeErr(w, http.StatusNotFound, "No such file.")
		return
	}
	// A player opens a film with many range requests; the start is the request without a range or from byte 0.
	if rg := r.Header.Get("Range"); rg == "" || strings.HasPrefix(rg, "bytes=0-") {
		name := whoFrom(r).dev.Name
		if name == "" {
			name = "the admin page"
		}
		log.Printf("Media: %s plays %q (%s)", name, f.Title, r.RemoteAddr)
	}
	fh, err := os.Open(f.Path)
	if err != nil {
		writeErr(w, http.StatusNotFound, "The file is gone; scan again.")
		return
	}
	defer fh.Close()
	w.Header().Set("Content-Type", media.MimeType(f.Path))
	w.Header().Set("Cache-Control", "private, max-age=3600")
	w.Header().Set("Accept-Ranges", "bytes")
	http.ServeContent(w, r, filepath.Base(f.Path), f.ModTime, fh)
}

func (s *Server) mediaSubtitle(w http.ResponseWriter, r *http.Request) {
	sub := s.media.Index().Subs[r.PathValue("id")]
	if sub == nil {
		writeErr(w, http.StatusNotFound, "No such subtitle.")
		return
	}
	b, err := os.ReadFile(sub.Path)
	if err != nil || len(b) > 16<<20 {
		writeErr(w, http.StatusNotFound, "The subtitle file is gone; scan again.")
		return
	}
	w.Header().Set("Cache-Control", "private, max-age=3600")
	if r.URL.Query().Get("raw") == "" {
		if vtt, ok := media.ToVTT(b, sub.Format); ok {
			w.Header().Set("Content-Type", "text/vtt; charset=utf-8")
			_, _ = w.Write(vtt)
			return
		}
	}
	ct := map[string]string{"srt": "application/x-subrip", "vtt": "text/vtt", "ass": "text/x-ssa", "ssa": "text/x-ssa"}[sub.Format]
	if ct == "" {
		w.Header().Set("Content-Type", "application/octet-stream")
		_, _ = w.Write(b)
		return
	}
	w.Header().Set("Content-Type", ct+"; charset=utf-8")
	_, _ = w.Write(media.Text(b))
}

// mediaImage serves a poster, backdrop or episode still: a picture next to the files first, else TMDB's
// (fetched once and kept).
func (s *Server) mediaImage(w http.ResponseWriter, r *http.Request) {
	ix := s.media.Index()
	kind, id := r.PathValue("kind"), r.PathValue("id")
	var local, tmdbPath, size string
	switch kind {
	case "poster", "backdrop":
		size = map[string]string{"poster": "w342", "backdrop": "w780"}[kind]
		if m := ix.Movie(id); m != nil {
			if kind == "poster" && len(m.Files) > 0 {
				local = m.Files[0].LocalPoster()
			}
			if meta := s.media.MovieMeta(m); meta != nil {
				tmdbPath = map[string]string{"poster": meta.Poster, "backdrop": meta.Backdrop}[kind]
			}
		} else if sh := ix.Show(id); sh != nil {
			if kind == "poster" {
				local = showPoster(sh)
			}
			if meta := s.media.ShowMeta(sh); meta != nil {
				tmdbPath = map[string]string{"poster": meta.Poster, "backdrop": meta.Backdrop}[kind]
			}
		} else if f := ix.Files[id]; f != nil && kind == "poster" {
			local = f.LocalPoster()
		}
	case "still":
		size = "w300"
		if f := ix.Files[id]; f != nil && f.Kind == media.Episode {
			for _, sh := range ix.Shows {
				if slices.Contains(sh.Episodes, f) {
					if em := s.media.EpisodeMeta(sh, f); em != nil {
						tmdbPath = em.Still
					}
					break
				}
			}
		}
	}
	if local == "" && tmdbPath != "" {
		p, err := s.media.Image(r.Context(), size, tmdbPath)
		if err != nil {
			writeErr(w, http.StatusBadGateway, "Could not fetch the picture.")
			return
		}
		local = p
	}
	if local == "" {
		writeErr(w, http.StatusNotFound, "No picture.")
		return
	}
	w.Header().Set("Cache-Control", "private, max-age=604800")
	http.ServeFile(w, r, local)
}

// ---- Admin -------------------------------------------------------------------

func (s *Server) mediaAdmin(w http.ResponseWriter, r *http.Request) {
	mm := s.store.Get().MediaManager
	writeJSON(w, http.StatusOK, map[string]any{"status": s.media.Status(), "history": s.media.History(), "kinds": media.FolderKinds,
		"playback": mm.Playback, "access": mm.Access, "display": mm.Display,
		"default_lang": media.LangFromLocale(mm.Language), "default_country": media.CountryFromLocale(mm.Language)})
}

func (s *Server) mediaConfig(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Enabled  *bool                 `json:"enabled"`
		Folders  *[]config.MediaFolder `json:"folders"`
		TMDBKey  *string               `json:"tmdb_key"` // "" removes it; left out keeps it
		Language *string               `json:"language"`
		Organize *config.MediaOrganize `json:"organize"`
		Playback *config.MediaPlayback `json:"playback"`
		Access   *config.MediaAccess   `json:"access"`
		Display  *config.MediaDisplay  `json:"display"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if in.Folders != nil {
		if len(*in.Folders) > 20 {
			writeErr(w, http.StatusBadRequest, "At most 20 folders.")
			return
		}
		for i, f := range *in.Folders {
			p := strings.TrimSpace(f.Path)
			if !filepath.IsAbs(p) {
				writeErr(w, http.StatusBadRequest, "Use a full folder path, like /Volumes/Media/Films.")
				return
			}
			if st, err := os.Stat(p); err != nil || !st.IsDir() {
				writeErr(w, http.StatusBadRequest, "AuraCore cannot find the folder "+p+".")
				return
			}
			if f.Kind == "" {
				f.Kind = "auto"
			}
			if !slices.Contains(media.FolderKinds, f.Kind) {
				writeErr(w, http.StatusBadRequest, "Unknown folder kind.")
				return
			}
			(*in.Folders)[i] = config.MediaFolder{Path: filepath.Clean(p), Kind: f.Kind}
		}
	}
	if in.Organize != nil && strings.TrimSpace(in.Organize.Root) != "" {
		p := strings.TrimSpace(in.Organize.Root)
		if st, err := os.Stat(p); err != nil || !st.IsDir() || !filepath.IsAbs(p) {
			writeErr(w, http.StatusBadRequest, "AuraCore cannot find the tidy folder "+p+".")
			return
		}
		in.Organize.Root = filepath.Clean(p)
	}
	if in.Language != nil && len(*in.Language) > 10 {
		writeErr(w, http.StatusBadRequest, "Bad language.")
		return
	}
	before := s.store.Get().MediaManager
	_, err := s.store.Update(func(c *config.Config) error {
		mm := &c.MediaManager
		if in.Enabled != nil {
			mm.Enabled = *in.Enabled
		}
		if in.Folders != nil {
			mm.Folders = *in.Folders
			c.MediaDir = "" // the old single folder now lives in the list
		}
		if in.TMDBKey != nil {
			mm.TMDBKey = strings.TrimSpace(*in.TMDBKey)
		}
		if in.Language != nil {
			mm.Language = *in.Language
		}
		if in.Playback != nil {
			mm.Playback = *in.Playback
		}
		if in.Access != nil {
			mm.Access = *in.Access
		}
		if in.Display != nil {
			mm.Display = *in.Display
		}
		if in.Organize != nil {
			mm.Organize = *in.Organize
		}
		return nil
	})
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	after := s.store.Get().MediaManager
	if before.Enabled != after.Enabled || in.Folders != nil {
		s.media.RequestScan()
	}
	if after.TMDBKey != before.TMDBKey || after.Language != before.Language || (!before.Enabled && after.Enabled) {
		s.media.RequestEnrich()
	}
	s.mediaAdmin(w, r)
}

func (s *Server) mediaScan(w http.ResponseWriter, r *http.Request) {
	s.media.RequestScan()
	s.media.RequestEnrich()
	s.mediaAdmin(w, r)
}

func (s *Server) mediaCorrect(w http.ResponseWriter, r *http.Request) {
	var g media.Guess
	if !readJSON(w, r, &g) {
		return
	}
	if err := s.media.Correct(r.PathValue("id"), g); err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) mediaUncorrect(w http.ResponseWriter, r *http.Request) {
	s.media.ForgetCorrection(r.PathValue("id"))
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) mediaPlan(w http.ResponseWriter, r *http.Request) {
	moves, err := s.media.Plan()
	if err != nil {
		writeErr(w, http.StatusConflict, err.Error())
		return
	}
	if moves == nil {
		moves = []media.Move{}
	}
	writeJSON(w, http.StatusOK, map[string]any{"moves": moves, "root": s.media.Status().Organize.Root})
}

func (s *Server) mediaApply(w http.ResponseWriter, r *http.Request) {
	var in struct {
		IDs []string `json:"ids"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	b, err := s.media.Apply(in.IDs)
	if err != nil {
		writeErr(w, http.StatusConflict, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, b)
}

func (s *Server) mediaHistory(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.media.History())
}

func (s *Server) mediaUndo(w http.ResponseWriter, r *http.Request) {
	var in struct {
		ID string `json:"id"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	b, err := s.media.Undo(in.ID)
	if err != nil {
		writeErr(w, http.StatusConflict, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, b)
}

// A continuation is private to a mutually authenticated device and one stream.
// It permits fresh TLS connections without extending or exposing the catalog link.
func (s *Server) mediaContinuation(path, device, profile string, expiry int64) string {
	secret := s.store.Get().URLSecret
	if secret == "" {
		return ""
	}
	return strconv.FormatInt(expiry, 10) + "." + signurl.New(secret, device+"\x00"+profile, expiry).Sum("AuraGuard media continuation v1 "+path)
}
func (s *Server) verifyMediaContinuation(value, path, device, profile string) bool {
	expires, _, ok := strings.Cut(value, ".")
	if !ok || len(value) > 256 {
		return false
	}
	expiry, err := strconv.ParseInt(expires, 10, 64)
	if err != nil || expiry < time.Now().Unix() || s.store.Get().URLSecret == "" {
		return false
	}
	return hmac.Equal([]byte(value), []byte(s.mediaContinuation(path, device, profile, expiry)))
}
