package web

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"path/filepath"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/debrid"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/downloads"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/indexer"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/library"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/link"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/metadata"
)

// Finding and downloading music: MusicBrainz for "what exists", Knaben
// and/or Prowlarr for "where to get it", a debrid service to fetch it, and the download
// queue to copy it into the library. See docs/download-api.md.

const (
	maxActivePerDevice = 5
	sourceTTL          = 6 * time.Hour
)

func (s *Server) musicRoutes(mux *http.ServeMux) {
	// Aura apps.
	mux.Handle("GET /api/music/status", s.requireDevice(s.musicStatus))
	mux.Handle("GET /api/music/discover", s.requireDevice(s.musicDiscover))
	mux.Handle("GET /api/music/search", s.requireDevice(s.musicSearch))
	mux.Handle("GET /api/events", s.requireDevice(s.appEvents))
	mux.Handle("GET /api/music/sources", s.requireDevice(s.musicSources))
	mux.Handle("GET /api/music/downloads", s.requireDevice(s.musicDownloads))
	mux.Handle("POST /api/music/downloads", s.requireDevice(s.musicDownloadRequest))
	mux.Handle("GET /api/music/downloads/{id}", s.requireDevice(s.musicDownload))
	mux.Handle("DELETE /api/music/downloads/{id}", s.requireDevice(s.musicDownloadCancel))

	// Admin page.
	mux.Handle("POST /api/indexer/test", s.requireAdmin(s.indexerTest))
	mux.Handle("GET /api/admin/sources", s.requireAdmin(s.adminSources))
	mux.Handle("GET /api/admin/downloads", s.requireAdmin(s.adminDownloads))
	mux.Handle("POST /api/admin/downloads", s.requireAdmin(s.adminDownloadRequest))
	mux.Handle("POST /api/admin/downloads/clear", s.requireAdmin(s.adminDownloadsClear))
	mux.Handle("POST /api/admin/downloads/{id}/cancel", s.requireAdmin(s.adminDownloadAction))
	mux.Handle("POST /api/admin/downloads/{id}/retry", s.requireAdmin(s.adminDownloadAction))
	mux.Handle("POST /api/admin/downloads/{id}/remove", s.requireAdmin(s.adminDownloadAction))
}

// ---- sources (Prowlarr) ------------------------------------------------------

type cachedSource struct {
	r  indexer.Release
	at time.Time
}

func (s *Server) newProwlarr(ix config.Indexer) *indexer.Prowlarr {
	p := indexer.NewProwlarr(ix.URL, ix.APIKey)
	if s.IndexerHTTP != nil {
		p.HTTP = s.IndexerHTTP
	}
	return p
}

// searchServices returns the enabled search services: the built-in Knaben
// search unless switched off, and Prowlarr when set up.
func (s *Server) searchServices() []indexer.Source { return s.searchServicesIn(s.store.Get()) }

func (s *Server) searchServicesIn(cfg config.Config) []indexer.Source {
	var out []indexer.Source
	if !cfg.Indexer.NoKnaben {
		k := indexer.NewKnaben()
		if s.KnabenURL != "" {
			k.BaseURL = s.KnabenURL
		}
		out = append(out, k)
	}
	if ix := cfg.Indexer; ix.Enabled && ix.URL != "" && ix.APIKey != "" {
		out = append(out, s.newProwlarr(ix))
	}
	return out
}

const noSources = "Ingen søkekilde er slått på. Slå på Knaben eller Prowlarr på admin-siden."

func (s *Server) rememberSources(rs []indexer.Release) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.sources == nil {
		s.sources = map[string]cachedSource{}
	}
	now := time.Now()
	for id, c := range s.sources {
		if now.Sub(c.at) > sourceTTL {
			delete(s.sources, id)
		}
	}
	if len(s.sources) > 5000 {
		s.sources = map[string]cachedSource{}
	}
	for _, r := range rs {
		s.sources[r.ID] = cachedSource{r, now}
	}
}

func (s *Server) source(id string) (indexer.Release, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	c, ok := s.sources[id]
	if !ok || time.Since(c.at) > sourceTTL {
		return indexer.Release{}, false
	}
	return c.r, true
}

// searchSources runs a Prowlarr search and writes the result or an error.
func (s *Server) searchSources(w http.ResponseWriter, r *http.Request) {
	srcs := s.searchServices()
	if len(srcs) == 0 {
		writeJSON(w, http.StatusConflict, map[string]any{"status": "unavailable", "error": noSources})
		return
	}
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if q == "" || len(q) > 200 {
		writeErr(w, http.StatusBadRequest, "Skriv inn et søk.")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 60*time.Second)
	defer cancel()
	rs, err := indexer.SearchAll(ctx, srcs, q, 100)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	if len(rs) > 50 {
		rs = rs[:50]
	}
	s.rememberSources(rs)
	writeJSON(w, http.StatusOK, map[string]any{"items": rs})
}

func (s *Server) musicSources(w http.ResponseWriter, r *http.Request) { s.searchSources(w, r) }
func (s *Server) adminSources(w http.ResponseWriter, r *http.Request) { s.searchSources(w, r) }

func (s *Server) indexerTest(w http.ResponseWriter, r *http.Request) {
	ix := s.store.Get().Indexer
	if ix.URL == "" || ix.APIKey == "" {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "detail": "Fyll inn adresse og API-nøkkel og lagre først."})
		return
	}
	p := s.newProwlarr(ix)
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	ver, n, err := p.Status(ctx)
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "detail": err.Error()})
		return
	}
	detail := fmt.Sprintf("Prowlarr %s svarer, med %d aktive indeksere.", ver, n)
	if n == 0 {
		detail = fmt.Sprintf("Prowlarr %s svarer, men har ingen aktive indeksere. Legg til en i Prowlarr.", ver)
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": n > 0, "detail": detail})
}

// ---- debrid service for downloads ------------------------------------------

// DownloadService picks the debrid service the download queue uses: the
// preferred one if it is still connected, else the first connected and
// enabled service that can download. Credentials are refreshed and saved.
func (s *Server) DownloadService(ctx context.Context, preferred string) (debrid.Downloader, *debrid.Credentials, error) {
	cfg := s.store.Get()
	var pick debrid.Downloader
	for _, p := range s.providers {
		d, ok := p.(debrid.Downloader)
		acc := cfg.Debrid[p.ID()]
		if !ok || !acc.Enabled || acc.Token == "" {
			continue
		}
		if pick == nil || p.ID() == preferred {
			pick = d
		}
	}
	if pick == nil {
		return nil, nil, downloads.ErrNoService
	}
	acc := cfg.Debrid[pick.ID()]
	creds := &debrid.Credentials{Token: acc.Token, RefreshToken: acc.RefreshToken, ClientID: acc.ClientID, ClientSecret: acc.ClientSecret, ExpiresAt: acc.ExpiresAt}
	changed, err := pick.Refresh(ctx, creds)
	if err != nil {
		return nil, nil, err
	}
	if changed {
		s.store.Update(func(c *config.Config) error {
			a := c.Debrid[pick.ID()]
			if a.Token != "" {
				a.Token, a.RefreshToken, a.ExpiresAt = creds.Token, creds.RefreshToken, creds.ExpiresAt
				c.Debrid[pick.ID()] = a
			}
			return nil
		})
	}
	return pick, creds, nil
}

// downloadServiceName is the service new downloads would use, or "".
func (s *Server) downloadServiceName() string { return s.downloadServiceIn(s.store.Get()) }

func (s *Server) downloadServiceIn(cfg config.Config) string {
	for _, p := range s.providers {
		if _, ok := p.(debrid.Downloader); ok && cfg.Debrid[p.ID()].Enabled && cfg.Debrid[p.ID()].Token != "" {
			return p.Name()
		}
	}
	return ""
}

// ResolveDownload finds the magnet for a queued job: from the search hit it
// was made from, or by searching for the album.
func (s *Server) ResolveDownload(ctx context.Context, j downloads.Job) (downloads.Job, error) {
	srcs := s.searchServices()
	if j.Link != "" || j.InfoHash != "" {
		rel := indexer.Release{Title: j.Title, Source: j.Source, DownloadURL: j.Link, InfoHash: j.InfoHash}
		if strings.HasPrefix(j.Link, "magnet:?") {
			rel.MagnetURL, rel.DownloadURL = j.Link, ""
		}
		m, err := indexer.MagnetFor(ctx, srcs, rel)
		if err != nil {
			return j, err
		}
		j.Magnet = m
		return j, nil
	}
	if len(srcs) == 0 {
		return j, errors.New(noSources)
	}
	if j.Album == "" {
		return j, errors.New("vet ikke hva som skal lastes ned")
	}
	var hits []indexer.Release
	for _, q := range []string{indexer.AlbumQuery(j.Artist, j.Album), j.Album} {
		rs, err := indexer.SearchAll(ctx, srcs, q, 100)
		if err != nil {
			return j, err
		}
		if hits = indexer.Matching(rs, j.Artist, j.Album); len(hits) > 0 || q == j.Album {
			break
		}
	}
	if len(hits) == 0 {
		return j, fmt.Errorf("fant ingen kilde for %s", j.Title)
	}
	var lastErr error
	for _, h := range hits[:min(3, len(hits))] {
		m, err := indexer.MagnetFor(ctx, srcs, h)
		if err != nil {
			lastErr = err
			continue
		}
		j.Magnet, j.Title, j.Indexer, j.Source, j.Format, j.Size, j.SourceID = m, h.Title, h.Indexer, h.Source, h.Format, h.Size, h.ID
		j.InfoHash = debrid.MagnetHash(m)
		return j, nil
	}
	return j, lastErr
}

// ---- requests ----------------------------------------------------------------

type downloadRequest struct {
	SourceID  string `json:"source_id"`  // a hit from /sources
	ReleaseID string `json:"release_id"` // a MusicBrainz album from /discover
	Artist    string `json:"artist"`     // or artist + album as text
	Album     string `json:"album"`
	Magnet    string `json:"magnet"` // admin only
}

// errUnavailable is a request AMC cannot carry out with its current setup.
type errUnavailable string

func (e errUnavailable) Error() string { return string(e) }

func (s *Server) newJob(ctx context.Context, in downloadRequest, admin bool) (downloads.Job, error) {
	if s.Downloads == nil {
		return downloads.Job{}, errUnavailable("Nedlasting er ikke tilgjengelig på denne serveren.")
	}
	cfg := s.store.Get()
	if s.downloadServiceIn(cfg) == "" {
		return downloads.Job{}, errUnavailable("Ingen debrid-tjeneste som kan laste ned er koblet til. Koble til Torbox eller Real-Debrid på admin-siden.")
	}
	if cfg.DownloadDir == "" {
		return downloads.Job{}, errUnavailable("Ingen lagringsmappe er valgt på admin-siden.")
	}
	in.Magnet = strings.TrimSpace(in.Magnet)
	switch {
	case in.Magnet != "":
		if !admin {
			return downloads.Job{}, errors.New("Apper kan ikke sende magnetlenker; velg et søketreff.")
		}
		if !strings.HasPrefix(in.Magnet, "magnet:?") || debrid.MagnetHash(in.Magnet) == "" || len(in.Magnet) > 8000 {
			return downloads.Job{}, errors.New("Det er ikke en gyldig magnetlenke.")
		}
		title := in.Magnet
		if dn := magnetName(in.Magnet); dn != "" {
			title = dn
		}
		return downloads.Job{Title: title, Magnet: in.Magnet, InfoHash: debrid.MagnetHash(in.Magnet)}, nil

	case in.SourceID != "":
		if len(s.searchServicesIn(cfg)) == 0 {
			return downloads.Job{}, errUnavailable(noSources)
		}
		rel, ok := s.source(in.SourceID)
		if !ok {
			return downloads.Job{}, errors.New("Søketreffet er utløpt. Søk på nytt.")
		}
		j := downloads.Job{Title: rel.Title, SourceID: rel.ID, Indexer: rel.Indexer, Source: rel.Source, Format: rel.Format, Size: rel.Size, InfoHash: rel.InfoHash}
		switch {
		case strings.HasPrefix(rel.MagnetURL, "magnet:?"):
			j.Magnet = rel.MagnetURL
			j.InfoHash = debrid.MagnetHash(rel.MagnetURL)
		case rel.DownloadURL != "":
			j.Link = rel.DownloadURL
		default:
			j.Link = rel.MagnetURL
		}
		return j, nil

	case in.ReleaseID != "" || in.Album != "":
		if len(s.searchServicesIn(cfg)) == 0 {
			return downloads.Job{}, errUnavailable(noSources)
		}
		j := downloads.Job{ReleaseID: strings.TrimSpace(in.ReleaseID), Artist: link.CleanName(in.Artist), Album: strings.TrimSpace(in.Album)}
		if len(j.Album) > 200 || len(j.ReleaseID) > 64 {
			return downloads.Job{}, errors.New("For lang tekst.")
		}
		if j.ReleaseID != "" && j.Album == "" {
			m := cfg.Metadata
			if !m.MusicBrainz {
				return downloads.Job{}, errors.New("MusicBrainz er slått av; send artist og album i stedet.")
			}
			lctx, cancel := context.WithTimeout(ctx, 20*time.Second)
			al, err := s.musicBrainz(m).LookupAlbum(lctx, j.ReleaseID)
			cancel()
			if errors.Is(err, metadata.ErrNotFound) {
				return downloads.Job{}, errors.New("Ukjent album.")
			}
			if err != nil {
				return downloads.Job{}, err
			}
			j.Artist, j.Album = al.Artist, al.Title
		}
		return j, nil
	}
	return downloads.Job{}, errors.New("Velg et søketreff (source_id) eller et album (release_id).")
}

func magnetName(m string) string {
	_, q, ok := strings.Cut(m, "?")
	if !ok {
		return ""
	}
	for _, kv := range strings.Split(q, "&") {
		if v, ok := strings.CutPrefix(kv, "dn="); ok {
			if s, err := url.QueryUnescape(v); err == nil {
				return link.CleanName(s)
			}
		}
	}
	return ""
}

func writeJobErr(w http.ResponseWriter, err error) {
	var u errUnavailable
	if errors.As(err, &u) {
		writeJSON(w, http.StatusConflict, map[string]any{"status": "unavailable", "error": err.Error()})
		return
	}
	writeErr(w, http.StatusBadRequest, err.Error())
}

// ---- views -------------------------------------------------------------------

type jobView struct {
	ID          string     `json:"id"`
	Title       string     `json:"title"`
	Artist      string     `json:"artist,omitempty"`
	Album       string     `json:"album,omitempty"`
	ReleaseID   string     `json:"release_id,omitempty"`
	Indexer     string     `json:"indexer,omitempty"`
	Source      string     `json:"source,omitempty"`
	Format      string     `json:"format,omitempty"`
	Size        int64      `json:"size,omitempty"`
	Service     string     `json:"service,omitempty"`
	State       string     `json:"state"`
	Status      string     `json:"status,omitempty"`
	Progress    float64    `json:"progress"`
	Error       string     `json:"error,omitempty"`
	Files       int        `json:"files,omitempty"`
	FilesDone   int        `json:"files_done,omitempty"`
	BytesTotal  int64      `json:"bytes_total,omitempty"`
	BytesDone   int64      `json:"bytes_done,omitempty"`
	Folder      string     `json:"folder,omitempty"`
	RequestedBy string     `json:"requested_by"`
	AlbumIDs    []string   `json:"album_ids,omitempty"` // library albums it became, once scanned
	Mine        bool       `json:"mine"`
	CreatedAt   time.Time  `json:"created_at"`
	UpdatedAt   time.Time  `json:"updated_at"`
	FinishedAt  *time.Time `json:"finished_at,omitempty"`
}

func (s *Server) viewJob(j downloads.Job, me string) jobView {
	var ix *library.Index
	if s.Library != nil && j.State == downloads.Done {
		ix = s.Library.Index()
	}
	return s.viewJobIn(j, me, ix, s.store.Get().DownloadDir)
}

// viewJobIn is viewJob with the index and download folder looked up once,
// for lists.
func (s *Server) viewJobIn(j downloads.Job, me string, ix *library.Index, dir string) jobView {
	v := jobView{
		ID: j.ID, Title: j.Title, Artist: j.Artist, Album: j.Album, ReleaseID: j.ReleaseID,
		Indexer: j.Indexer, Source: j.Source, Format: j.Format, Size: j.Size, Service: j.Service,
		State: string(j.State), Status: j.Status, Progress: j.Progress, Error: j.Error,
		Files: j.Files, FilesDone: j.FilesDone, BytesTotal: j.BytesTotal, BytesDone: j.BytesDone, Folder: j.Folder,
		RequestedBy: j.RequestedByName, Mine: me != "" && j.RequestedBy == me,
		CreatedAt: j.CreatedAt, UpdatedAt: j.UpdatedAt, FinishedAt: j.FinishedAt,
	}
	if j.State == downloads.Done && j.Folder != "" && ix != nil && dir != "" {
		for _, al := range ix.AlbumsUnder(filepath.Join(dir, j.Folder)) {
			v.AlbumIDs = append(v.AlbumIDs, al.ID)
		}
	}
	return v
}

func (s *Server) jobList(me string) []jobView {
	out := []jobView{}
	if s.Downloads == nil {
		return out
	}
	var ix *library.Index
	if s.Library != nil {
		ix = s.Library.Index()
	}
	dir := s.store.Get().DownloadDir
	for _, j := range s.Downloads.List() {
		out = append(out, s.viewJobIn(j, me, ix, dir))
	}
	return out
}

func (s *Server) musicCaps() map[string]any {
	cfg := s.store.Get()
	svc := s.downloadServiceIn(cfg)
	names := []string{}
	for _, src := range s.searchServicesIn(cfg) {
		names = append(names, src.Name())
	}
	return map[string]any{
		"search_sources": names,
		"discover":       cfg.Metadata.MusicBrainz,
		"sources":        len(names) > 0,
		"download":       s.Downloads != nil && svc != "" && len(names) > 0 && cfg.DownloadDir != "",
		"service":        svc,
	}
}

// ---- app handlers ------------------------------------------------------------

func (s *Server) musicStatus(w http.ResponseWriter, r *http.Request) {
	caps := s.musicCaps()
	caps["can_download"] = !deviceFrom(r).NoDownloads
	writeJSON(w, http.StatusOK, caps)
}

type discoverAlbum struct {
	metadata.Album
	InLibrary string `json:"in_library,omitempty"` // AMC album id when it is already on the server
}

// markAlbums adds the AMC album id to albums already on the server.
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

// musicDiscover searches MusicBrainz so apps can find albums that are not on
// the server yet. Albums already in the library carry their AMC album id.
func (s *Server) musicDiscover(w http.ResponseWriter, r *http.Request) {
	m := s.store.Get().Metadata
	if !m.MusicBrainz {
		writeJSON(w, http.StatusConflict, map[string]any{"status": "unavailable", "error": "MusicBrainz er slått av."})
		return
	}
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if q == "" || len(q) > 200 {
		writeErr(w, http.StatusBadRequest, "Skriv inn et søk.")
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

// newestSearch makes a device's new search cancel its previous one. Apps
// often search on every key press; without this the abandoned searches
// would queue for MusicBrainz (one lookup a second) and the one the user
// is waiting for would time out. The returned context ends when the
// request ends or a newer search from the same device arrives; superseded
// reports which of the two happened.
func (s *Server) newestSearch(r *http.Request) (ctx context.Context, superseded func() bool, done func()) {
	dev := deviceFrom(r).ID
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

type searchSlot struct {
	cancel     context.CancelFunc
	superseded bool
}

// searchSettle is how long a search waits before asking MusicBrainz, so a
// key press right after it replaces it without costing a lookup.
const searchSettle = 350 * time.Millisecond

type discoverSong struct {
	metadata.Song
	InLibrary string `json:"in_library,omitempty"` // AMC track id when it is already on the server
}

// musicSearch is the one search an app needs: what is on the server, and
// albums and songs from MusicBrainz that can be downloaded. Songs download
// as their whole album (release_id). ?types=albums,songs picks the
// MusicBrainz parts (default both); MusicBrainz allows one lookup a second,
// so each part adds about a second.
func (s *Server) musicSearch(w http.ResponseWriter, r *http.Request) {
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if q == "" || len(q) > 200 {
		writeErr(w, http.StatusBadRequest, "Skriv inn et søk.")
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
		out["library"] = map[string]any{"artists": v.artists(res.Artists), "albums": v.albums(res.Albums), "tracks": v.tracks(res.Tracks)}
	}

	m := s.store.Get().Metadata
	if !m.MusicBrainz {
		out["error"] = "MusicBrainz er slått av; bare biblioteket er søkt i."
		writeJSON(w, http.StatusOK, out)
		return
	}
	sctx, superseded, done := s.newestSearch(r)
	defer done()
	ctx, cancel := context.WithTimeout(sctx, 25*time.Second)
	defer cancel()
	// A superseded search answers at once with the library hits, so it can
	// never arrive after (and overwrite) the newer one.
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

func (s *Server) musicDownloads(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{"items": s.jobList(deviceFrom(r).ID)})
}

func (s *Server) musicDownload(w http.ResponseWriter, r *http.Request) {
	if s.Downloads == nil {
		writeErr(w, http.StatusNotFound, "Ukjent nedlasting.")
		return
	}
	j, ok := s.Downloads.Get(r.PathValue("id"))
	if !ok {
		writeErr(w, http.StatusNotFound, "Ukjent nedlasting.")
		return
	}
	writeJSON(w, http.StatusOK, s.viewJob(j, deviceFrom(r).ID))
}

func (s *Server) musicDownloadRequest(w http.ResponseWriter, r *http.Request) {
	dev := deviceFrom(r)
	var in downloadRequest
	if !readJSON(w, r, &in) {
		return
	}
	if dev.NoDownloads {
		writeJSON(w, http.StatusForbidden, map[string]string{"error": "not_allowed", "detail": "Denne enheten har ikke lov til å laste ned. Admin kan slå det på."})
		return
	}
	j, err := s.newJob(r.Context(), in, false)
	if err != nil {
		writeJobErr(w, err)
		return
	}
	if s.Downloads.ActiveBy(dev.ID) >= maxActivePerDevice {
		writeJSON(w, http.StatusTooManyRequests, map[string]string{"error": "too_many", "detail": fmt.Sprintf("Maks %d nedlastinger samtidig per enhet.", maxActivePerDevice)})
		return
	}
	j.RequestedBy, j.RequestedByName = dev.ID, dev.Name
	job, existing := s.Downloads.Add(j)
	status := http.StatusAccepted
	if existing {
		status = http.StatusOK
	}
	writeJSON(w, status, map[string]any{"download": s.viewJob(job, dev.ID), "existing": existing})
}

func (s *Server) musicDownloadCancel(w http.ResponseWriter, r *http.Request) {
	dev := deviceFrom(r)
	if s.Downloads == nil {
		writeErr(w, http.StatusNotFound, "Ukjent nedlasting.")
		return
	}
	j, ok := s.Downloads.Get(r.PathValue("id"))
	if !ok {
		writeErr(w, http.StatusNotFound, "Ukjent nedlasting.")
		return
	}
	if j.RequestedBy != dev.ID {
		writeJSON(w, http.StatusForbidden, map[string]string{"error": "not_allowed", "detail": "Bare enheten som startet nedlastingen kan avbryte den."})
		return
	}
	if j.State.Active() {
		j, _ = s.Downloads.Cancel(j.ID)
	} else {
		s.Downloads.Remove(j.ID)
	}
	writeJSON(w, http.StatusOK, s.viewJob(j, dev.ID))
}

// ---- admin handlers ----------------------------------------------------------

func (s *Server) adminDownloadsView() map[string]any {
	out := s.musicCaps()
	out["items"] = s.jobList(link.AdminCreator)
	return out
}

func (s *Server) adminDownloads(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.adminDownloadsView())
}

func (s *Server) adminDownloadRequest(w http.ResponseWriter, r *http.Request) {
	var in downloadRequest
	if !readJSON(w, r, &in) {
		return
	}
	j, err := s.newJob(r.Context(), in, true)
	if err != nil {
		writeJobErr(w, err)
		return
	}
	j.RequestedBy, j.RequestedByName = link.AdminCreator, "Admin"
	job, existing := s.Downloads.Add(j)
	out := s.adminDownloadsView()
	out["download"], out["existing"] = s.viewJob(job, link.AdminCreator), existing
	writeJSON(w, http.StatusOK, out)
}

func (s *Server) adminDownloadAction(w http.ResponseWriter, r *http.Request) {
	if s.Downloads == nil {
		writeErr(w, http.StatusNotFound, "Ukjent nedlasting.")
		return
	}
	id := r.PathValue("id")
	ok := false
	switch action := r.URL.Path[strings.LastIndex(r.URL.Path, "/")+1:]; action {
	case "cancel":
		_, ok = s.Downloads.Cancel(id)
	case "retry":
		_, ok = s.Downloads.Retry(id)
	case "remove":
		if _, ok = s.Downloads.Get(id); ok && !s.Downloads.Remove(id) {
			writeErr(w, http.StatusConflict, "Avbryt nedlastingen før du fjerner den.")
			return
		}
	}
	if !ok {
		writeErr(w, http.StatusNotFound, "Ukjent nedlasting.")
		return
	}
	writeJSON(w, http.StatusOK, s.adminDownloadsView())
}

func (s *Server) adminDownloadsClear(w http.ResponseWriter, r *http.Request) {
	if s.Downloads != nil {
		s.Downloads.ClearFinished()
	}
	writeJSON(w, http.StatusOK, s.adminDownloadsView())
}
