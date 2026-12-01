package amc

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/library"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/metadata"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// How long a search waits for the user to stop typing before asking MusicBrainz.
const searchSettle = 350 * time.Millisecond

func (s *Service) musicBrainz(m config.MetadataConfig) *metadata.MusicBrainz {
	s.mu.Lock()
	defer s.mu.Unlock()
	key := fmt.Sprintf("%t:%s", m.CoverArt, m.Contact)
	if s.mb == nil || s.mbKey != key {
		s.mb = metadata.NewMusicBrainz(m.Contact, m.CoverArt)
		s.mbKey = key
	}
	return s.mb
}

type searchSlot struct {
	cancel     context.CancelFunc
	superseded bool
}

type discoverAlbum struct {
	metadata.Album
	InLibrary string `json:"in_library,omitempty"`
}

func markAlbums(albums []metadata.Album, ix *library.Index) []discoverAlbum {
	out := make([]discoverAlbum, len(albums))
	for i, a := range albums {
		out[i].Album = a
		if ix != nil {
			if al := ix.FindAlbum(a.Artist, a.Title); al != nil {
				out[i].InLibrary = al.ID
			}
		}
	}
	return out
}

type discoverSong struct {
	metadata.Song
	InLibrary string `json:"in_library,omitempty"`
}

func (s *Service) newestSearch(r *http.Request) (ctx context.Context, superseded func() bool, done func()) {
	dev := s.deviceFrom(r).ID
	ctx, cancel := context.WithCancel(r.Context())
	mine := &searchSlot{cancel: cancel}
	s.mu.Lock()
	if s.searches == nil {
		s.searches = map[string]*searchSlot{}
	}
	if old := s.searches[dev]; old != nil {
		old.superseded = true
		old.cancel()
	}
	s.searches[dev] = mine
	s.mu.Unlock()
	superseded = func() bool {
		s.mu.Lock()
		defer s.mu.Unlock()
		return mine.superseded
	}
	done = func() {
		s.mu.Lock()
		if s.searches[dev] == mine {
			delete(s.searches, dev)
		}
		s.mu.Unlock()
		cancel()
	}
	return ctx, superseded, done
}

func (s *Service) registerMusicRoutes(
	mux *http.ServeMux,
	requireDevice func(http.HandlerFunc) http.Handler,
	requireAdmin func(http.HandlerFunc) http.Handler,
) {
	reqReader := func(h http.HandlerFunc) http.Handler {
		byToken := requireDevice(h)
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if authHdr := r.Header.Get("Authorization"); authHdr == "" {
				if s.adminLogged != nil && s.adminLogged(r) {
					h(w, r)
					return
				}
			}
			byToken.ServeHTTP(w, r)
		})
	}

	register := func(pattern string, handler http.Handler) {
		mux.Handle(pattern, handler)
		if strings.HasPrefix(pattern, "GET /api/") {
			mux.Handle(strings.Replace(pattern, "GET /api/", "GET /api/v1/", 1), handler)
		}
	}

	register("GET /api/music/status", reqReader(s.musicStatus))
	register("GET /api/music/discover", reqReader(s.musicDiscover))
	register("GET /api/music/search", reqReader(s.musicSearch))
	register("GET /api/events", reqReader(s.appEvents))
	register("GET /api/metadata/search", requireAdmin(s.metadataSearch))
}

// musicStatus tells apps what AMC offers: the library and MusicBrainz discovery. AuraCore does not
// search for or download music, so the download fields are always off (older apps still read them).
func (s *Service) musicStatus(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{
		"discover":       s.store.Get().AMC.Metadata.MusicBrainz,
		"search_sources": []string{},
		"sources":        false,
		"download":       false,
		"can_download":   false,
	})
}

func (s *Service) musicDiscover(w http.ResponseWriter, r *http.Request) {
	m := s.store.Get().AMC.Metadata
	if !m.MusicBrainz {
		writeJSON(w, http.StatusConflict, map[string]any{"status": "unavailable", "error": "MusicBrainz is turned off."})
		return
	}
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if q == "" || len(q) > 200 {
		writeErr(w, http.StatusBadRequest, "Type something to search for.")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second)
	defer cancel()
	albums, err := s.musicBrainz(m).SearchAlbums(ctx, q, 20)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	var ix *library.Index
	if s.Library != nil {
		ix = s.Library.Index()
	}
	writeJSON(w, http.StatusOK, map[string]any{"albums": markAlbums(albums, ix)})
}

func (s *Service) musicSearch(w http.ResponseWriter, r *http.Request) {
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if q == "" || len(q) > 200 {
		writeErr(w, http.StatusBadRequest, "Type something to search for.")
		return
	}
	types := r.URL.Query().Get("types")
	want := func(t string) bool { return types == "" || strings.Contains(","+types+",", ","+t+",") }

	out := map[string]any{"albums": []discoverAlbum{}, "songs": []discoverSong{}}
	var ix *library.Index
	if s.Library != nil {
		ix = s.Library.Index()
		res := ix.Find(q, 20)
		v := s.views(r, ix)
		out["library"] = map[string]any{
			"artists": v.artists(res.Artists),
			"albums":  v.albums(res.Albums),
			"tracks":  v.tracks(res.Tracks),
		}
	}

	m := s.store.Get().AMC.Metadata
	if !m.MusicBrainz {
		out["error"] = "MusicBrainz is turned off; only the library was searched."
		writeJSON(w, http.StatusOK, out)
		return
	}

	sctx, superseded, done := s.newestSearch(r)
	defer done()
	ctx, cancel := context.WithTimeout(sctx, 25*time.Second)
	defer cancel()

	answerSuperseded := func() bool {
		if !superseded() {
			return false
		}
		out["superseded"] = true
		writeJSON(w, http.StatusOK, out)
		return true
	}
	select {
	case <-ctx.Done():
	case <-time.After(searchSettle):
	}
	if answerSuperseded() || r.Context().Err() != nil {
		return
	}

	mb := s.musicBrainz(m)
	var errs []string
	if want("albums") {
		albums, err := mb.SearchAlbums(ctx, q, 15)
		if err != nil {
			errs = append(errs, err.Error())
		}
		out["albums"] = markAlbums(albums, ix)
	}
	if want("songs") {
		songs, err := mb.SearchSongs(ctx, q, 15)
		if err != nil {
			errs = append(errs, err.Error())
		}
		list := make([]discoverSong, len(songs))
		for i, sg := range songs {
			list[i].Song = sg
			if ix != nil {
				if t := ix.FindTrack(sg.Artist, sg.Title); t != nil {
					list[i].InLibrary = t.ID
				}
			}
		}
		out["songs"] = list
	}
	if answerSuperseded() {
		return
	}
	if len(errs) > 0 {
		out["error"] = strings.Join(errs, " ")
	}
	writeJSON(w, http.StatusOK, out)
}

func (s *Service) metadataSearch(w http.ResponseWriter, r *http.Request) {
	m := s.store.Get().AMC.Metadata
	if !m.MusicBrainz {
		writeErr(w, http.StatusConflict, "MusicBrainz is turned off.")
		return
	}
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if q == "" || len(q) > 200 {
		writeErr(w, http.StatusBadRequest, "Type something to search for.")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second)
	defer cancel()
	albums, err := s.musicBrainz(m).SearchAlbums(ctx, q, 8)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"albums": albums})
}

func readJSON(w http.ResponseWriter, r *http.Request, v any) bool {
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<16)).Decode(v); err != nil {
		writeErr(w, http.StatusBadRequest, "Invalid JSON.")
		return false
	}
	return true
}
