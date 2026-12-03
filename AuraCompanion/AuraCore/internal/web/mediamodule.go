package web

import (
	"context"
	"net/http"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/core"
)

// mediaModule is AuraMediaEngine: films and TV (the library, TMDB, tidying) and music (AMC), one module the
// owner switches on and off. Films and TV live under /api/v1/media. Music keeps the addresses the apps already
// use (/api/library…, /api/v1/music…, /library); they answer 404 while the module is off. Photo backup comes here
// later.
type mediaModule struct{ s *Server }

func (mediaModule) ID() string   { return "media" }
func (mediaModule) Name() string { return "AuraMediaEngine" }

func (m mediaModule) Register(h *core.Host) error {
	s := m.s
	// Reading and playing: the admin page, paired devices and signed links (for films and pictures). The core
	// lets these through; mediaReader does the checking, as signed links are media's own.
	read := func(fn http.HandlerFunc) http.HandlerFunc { return s.mediaReader(fn, false).ServeHTTP }
	file := func(fn http.HandlerFunc) http.HandlerFunc { return s.mediaReader(fn, true).ServeHTTP }
	h.Handle("GET", "", core.Public, read(s.mediaHome))
	h.Handle("GET", "/movies", core.Public, read(s.mediaMovies))
	h.Handle("GET", "/movies/{id}", core.Public, read(s.mediaMovie))
	h.Handle("GET", "/shows", core.Public, read(s.mediaShows))
	h.Handle("GET", "/shows/{id}", core.Public, read(s.mediaShow))
	h.Handle("GET", "/home-videos", core.Public, read(s.mediaHomeVideos))
	h.Handle("GET", "/music-videos", core.Public, read(s.mediaMusicVideos))
	h.Handle("GET", "/search", core.Public, read(s.mediaSearch))
	h.Handle("GET", "/files/{id}", core.Public, read(s.mediaFile))
	h.Handle("GET", "/stream/{id}", core.Public, file(s.mediaStream))
	h.Handle("GET", "/subtitles/{id}", core.Public, file(s.mediaSubtitle))
	h.Handle("GET", "/image/{kind}/{id}", core.Public, file(s.mediaImage))

	h.Handle("GET", "/admin", core.Admin, s.mediaAdmin)
	h.Handle("PUT", "/config", core.Admin, s.mediaConfig)
	h.Handle("POST", "/scan", core.Admin, s.mediaScan)
	h.Handle("GET", "/unsorted", core.Admin, s.mediaUnsorted)
	h.Handle("PUT", "/files/{id}", core.Admin, s.mediaCorrect)
	h.Handle("DELETE", "/files/{id}/correction", core.Admin, s.mediaUncorrect)
	h.Handle("GET", "/tidy", core.Admin, s.mediaPlan)
	h.Handle("POST", "/tidy", core.Admin, s.mediaApply)
	h.Handle("GET", "/tidy/history", core.Admin, s.mediaHistory)
	h.Handle("POST", "/tidy/undo", core.Admin, s.mediaUndo)
	return nil
}

// Run keeps the film and TV library up to date while the module is on.
func (m mediaModule) Run(ctx context.Context) {
	if m.s.media != nil {
		m.s.media.Run(ctx)
	}
}

// EnabledByDefault: on where films or music were already in use (both are, on a new install).
func (m mediaModule) EnabledByDefault() bool {
	c := m.s.store.Get()
	return c.MediaManager.Enabled || c.AMC.Enabled
}

// mountMediaAlone puts AuraMediaEngine's routes on mux without the core (no database): on as set up.
func (s *Server) mountMediaAlone(mux *http.ServeMux) {
	k := core.NewKernel(nil, nil, "", s.moduleGate, nil)
	if err := k.Add(mediaModule{s}); err == nil {
		k.Mount(mux)
	}
}

// mediaOn reports whether AuraMediaEngine is switched on (always, before the core is up).
func (s *Server) mediaOn() bool { return s.kernel == nil || s.kernel.Enabled("media") }

// MediaOn reports whether AuraMediaEngine is switched on, for the music service.
func (s *Server) MediaOn() bool { return s.mediaOn() }

// gatedMux registers music's routes so they answer 404 while AuraMediaEngine is off.
type gatedMux struct {
	mux *http.ServeMux
	on  func() bool
}

func (g gatedMux) Handle(pattern string, h http.Handler) {
	g.mux.Handle(pattern, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !g.on() {
			http.NotFound(w, r)
			return
		}
		h.ServeHTTP(w, r)
	}))
}

func (g gatedMux) HandleFunc(pattern string, fn func(http.ResponseWriter, *http.Request)) {
	g.Handle(pattern, http.HandlerFunc(fn))
}
