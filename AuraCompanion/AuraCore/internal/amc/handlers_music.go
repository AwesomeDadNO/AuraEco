package amc

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"path/filepath"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/debrid"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/downloads"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/indexer"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/library"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/metadata"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

const (
	maxActivePerDevice = 5
	sourceTTL          = 6 * time.Hour
	searchSettle       = 350 * time.Millisecond
	noSources          = "Ingen søkekilde er slått på. Slå på Knaben eller Prowlarr i innstillingene."
)

type cachedSource struct {
	r  indexer.Release
	at time.Time
}

type searchSlot struct {
	cancel     context.CancelFunc
	superseded bool
}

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

func (s *Service) newProwlarr(ix config.IndexerConfig) *indexer.Prowlarr {
	return indexer.NewProwlarr(ix.URL, ix.APIKey)
}

func (s *Service) searchServices() []indexer.Source {
	cfg := s.store.Get()
	var out []indexer.Source
	if !cfg.AMC.Indexer.NoKnaben {
		out = append(out, indexer.NewKnaben())
	}
	if ix := cfg.AMC.Indexer; ix.Enabled && ix.URL != "" && ix.APIKey != "" {
		out = append(out, s.newProwlarr(ix))
	}
	if ix := cfg.AMC.Indexer; ix.SoulseekEnabled {
		if ix.SlskdURL != "" {
			out = append(out, indexer.NewSlskd(ix.SlskdURL, ix.SlskdAPIKey))
		} else {
			out = append(out, indexer.NewSoulseekNative())
		}
	}
	if ix := cfg.AMC.Indexer; ix.YouTubeEnabled {
		out = append(out, indexer.NewYtDlp(ix.YtDlpPath, ix.AudioFormat, ix.CobaltURL))
	}
	return out
}

func (s *Service) rememberSources(rs []indexer.Release) {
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

func (s *Service) source(id string) (indexer.Release, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	c, ok := s.sources[id]
	if !ok || time.Since(c.at) > sourceTTL {
		return indexer.Release{}, false
	}
	return c.r, true
}

func (s *Service) DownloadService(ctx context.Context, preferred string) (debrid.Downloader, *debrid.Credentials, error) {
	cfg := s.store.Get()
	var pick debrid.Downloader
	for _, p := range s.providers {
		acc := cfg.Debrid[p.ID()]
		if !acc.Enabled || acc.Token == "" {
			continue
		}
		if pick == nil || p.ID() == preferred {
			pick = p
		}
	}
	if pick == nil {
		return nil, nil, downloads.ErrNoService
	}
	acc := cfg.Debrid[pick.ID()]
	creds := &debrid.Credentials{
		Token:        acc.Token,
		RefreshToken: acc.RefreshToken,
		ClientID:     acc.ClientID,
		ClientSecret: acc.ClientSecret,
		ExpiresAt:    acc.ExpiresAt,
	}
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

func (s *Service) downloadServiceName() string {
	cfg := s.store.Get()
	for _, p := range s.providers {
		if cfg.Debrid[p.ID()].Enabled && cfg.Debrid[p.ID()].Token != "" {
			return p.Name()
		}
	}
	return ""
}

func (s *Service) ResolveDownload(ctx context.Context, j downloads.Job) (downloads.Job, error) {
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
	for _, h := range hits[:minInt(3, len(hits))] {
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

type downloadRequest struct {
	SourceID  string `json:"source_id"`
	ReleaseID string `json:"release_id"`
	Artist    string `json:"artist"`
	Album     string `json:"album"`
	Magnet    string `json:"magnet"`
}

type errUnavailable string

func (e errUnavailable) Error() string { return string(e) }

func (s *Service) newJob(ctx context.Context, in downloadRequest, admin bool) (downloads.Job, error) {
	if s.Downloads == nil {
		return downloads.Job{}, errUnavailable("Nedlasting er ikke tilgjengelig.")
	}
	cfg := s.store.Get()
	if s.downloadServiceName() == "" {
		return downloads.Job{}, errUnavailable("Ingen Debrid-tjeneste er tilkoblet. Koble til Torbox eller Real-Debrid i AuraCore.")
	}
	if cfg.EffectiveDownloadDir() == "" {
		return downloads.Job{}, errUnavailable("Ingen nedlastingsmappe er konfigurert.")
	}
	in.Magnet = strings.TrimSpace(in.Magnet)
	switch {
	case in.Magnet != "":
		if !admin {
			return downloads.Job{}, errors.New("Apper kan ikke sende rå magnetlenker; velg et søketreff.")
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
		if len(s.searchServices()) == 0 {
			return downloads.Job{}, errUnavailable(noSources)
		}
		rel, ok := s.source(in.SourceID)
		if !ok {
			return downloads.Job{}, errors.New("Søketreffet er utløpt. Søk på nytt.")
		}
		j := downloads.Job{
			Title:    rel.Title,
			SourceID: rel.ID,
			Indexer:  rel.Indexer,
			Source:   rel.Source,
			Format:   rel.Format,
			Size:     rel.Size,
			InfoHash: rel.InfoHash,
		}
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
		if len(s.searchServices()) == 0 {
			return downloads.Job{}, errUnavailable(noSources)
		}
		j := downloads.Job{
			ReleaseID: strings.TrimSpace(in.ReleaseID),
			Artist:    strings.TrimSpace(in.Artist),
			Album:     strings.TrimSpace(in.Album),
		}
		if len(j.Album) > 200 || len(j.ReleaseID) > 64 {
			return downloads.Job{}, errors.New("For lang tekst.")
		}
		if j.ReleaseID != "" && j.Album == "" {
			m := cfg.AMC.Metadata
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
				return strings.TrimSpace(s)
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
	AlbumIDs    []string   `json:"album_ids,omitempty"`
	Mine        bool       `json:"mine"`
	CreatedAt   time.Time  `json:"created_at"`
	UpdatedAt   time.Time  `json:"updated_at"`
	FinishedAt  *time.Time `json:"finished_at,omitempty"`
}

func (s *Service) viewJob(j downloads.Job, me string) jobView {
	var ix *library.Index
	if s.Library != nil && j.State == downloads.Done {
		ix = s.Library.Index()
	}
	return s.viewJobIn(j, me, ix, s.store.Get().EffectiveDownloadDir())
}

func (s *Service) viewJobIn(j downloads.Job, me string, ix *library.Index, dir string) jobView {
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

func (s *Service) jobList(me string) []jobView {
	out := []jobView{}
	if s.Downloads == nil {
		return out
	}
	var ix *library.Index
	if s.Library != nil {
		ix = s.Library.Index()
	}
	dir := s.store.Get().EffectiveDownloadDir()
	for _, j := range s.Downloads.List() {
		out = append(out, s.viewJobIn(j, me, ix, dir))
	}
	return out
}

func (s *Service) musicCaps() map[string]any {
	cfg := s.store.Get()
	svc := s.downloadServiceName()
	names := []string{}
	for _, src := range s.searchServices() {
		names = append(names, src.Name())
	}
	return map[string]any{
		"search_sources": names,
		"discover":       cfg.AMC.Metadata.MusicBrainz,
		"sources":        len(names) > 0,
		"download":       s.Downloads != nil && svc != "" && len(names) > 0 && cfg.EffectiveDownloadDir() != "",
		"service":        svc,
	}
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
		} else if strings.HasPrefix(pattern, "POST /api/") {
			mux.Handle(strings.Replace(pattern, "POST /api/", "POST /api/v1/", 1), handler)
		} else if strings.HasPrefix(pattern, "DELETE /api/") {
			mux.Handle(strings.Replace(pattern, "DELETE /api/", "DELETE /api/v1/", 1), handler)
		}
	}

	register("GET /api/music/status", reqReader(s.musicStatus))
	register("GET /api/music/discover", reqReader(s.musicDiscover))
	register("GET /api/music/search", reqReader(s.musicSearch))
	register("GET /api/events", reqReader(s.appEvents))
	register("GET /api/music/sources", reqReader(s.musicSources))
	register("GET /api/music/downloads", reqReader(s.musicDownloads))
	register("POST /api/music/downloads", reqReader(s.musicDownloadRequest))
	register("GET /api/music/downloads/{id}", reqReader(s.musicDownload))
	register("DELETE /api/music/downloads/{id}", reqReader(s.musicDownloadCancel))

	register("POST /api/indexer/test", requireAdmin(s.indexerTest))
	register("POST /api/soulseek/test", requireAdmin(s.soulseekTest))
	register("POST /api/youtube/test", requireAdmin(s.youtubeTest))
	register("GET /api/metadata/search", requireAdmin(s.metadataSearch))
	register("GET /api/admin/sources", requireAdmin(s.adminSources))
	register("GET /api/admin/downloads", requireAdmin(s.adminDownloads))
	register("POST /api/admin/downloads", requireAdmin(s.adminDownloadRequest))
	register("POST /api/admin/downloads/clear", requireAdmin(s.adminDownloadsClear))
	register("POST /api/admin/downloads/{id}/cancel", requireAdmin(s.adminDownloadAction))
	register("POST /api/admin/downloads/{id}/retry", requireAdmin(s.adminDownloadAction))
	register("POST /api/admin/downloads/{id}/remove", requireAdmin(s.adminDownloadAction))
}

func (s *Service) musicStatus(w http.ResponseWriter, r *http.Request) {
	dev := s.deviceFrom(r)
	caps := s.musicCaps()
	caps["can_download"] = dev.CanDownload || (s.adminLogged != nil && s.adminLogged(r))
	writeJSON(w, http.StatusOK, caps)
}

func (s *Service) musicDiscover(w http.ResponseWriter, r *http.Request) {
	m := s.store.Get().AMC.Metadata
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

func (s *Service) musicSearch(w http.ResponseWriter, r *http.Request) {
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
		out["library"] = map[string]any{
			"artists": v.artists(res.Artists),
			"albums":  v.albums(res.Albums),
			"tracks":  v.tracks(res.Tracks),
		}
	}

	m := s.store.Get().AMC.Metadata
	if !m.MusicBrainz {
		out["error"] = "MusicBrainz er slått av; bare biblioteket er søkt i."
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

func (s *Service) musicSources(w http.ResponseWriter, r *http.Request) {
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

func (s *Service) adminSources(w http.ResponseWriter, r *http.Request) {
	s.musicSources(w, r)
}

func (s *Service) indexerTest(w http.ResponseWriter, r *http.Request) {
	ix := s.store.Get().AMC.Indexer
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

func (s *Service) soulseekTest(w http.ResponseWriter, r *http.Request) {
	ix := s.store.Get().AMC.Indexer
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	if ix.SlskdURL != "" {
		slsk := indexer.NewSlskd(ix.SlskdURL, ix.SlskdAPIKey)
		ver, err := slsk.Status(ctx)
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]any{"ok": false, "detail": fmt.Sprintf("Slskd feil: %v", err)})
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "detail": fmt.Sprintf("Slskd %s er tilkoblet og klar.", ver)})
		return
	}
	native := indexer.NewSoulseekNative()
	status, err := native.Status(ctx)
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "detail": fmt.Sprintf("Innebygd Soulseek feil: %v", err)})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "detail": status})
}

func (s *Service) youtubeTest(w http.ResponseWriter, r *http.Request) {
	ix := s.store.Get().AMC.Indexer
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	yt := indexer.NewYtDlp(ix.YtDlpPath, ix.AudioFormat, ix.CobaltURL)
	status, err := yt.Status(ctx)
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "detail": fmt.Sprintf("YouTube feil: %v", err)})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "detail": status})
}

func (s *Service) metadataSearch(w http.ResponseWriter, r *http.Request) {
	m := s.store.Get().AMC.Metadata
	if !m.MusicBrainz {
		writeErr(w, http.StatusConflict, "MusicBrainz er slått av.")
		return
	}
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if q == "" || len(q) > 200 {
		writeErr(w, http.StatusBadRequest, "Skriv inn et søk.")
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

func (s *Service) musicDownloads(w http.ResponseWriter, r *http.Request) {
	dev := s.deviceFrom(r)
	writeJSON(w, http.StatusOK, map[string]any{"items": s.jobList(dev.ID)})
}

func (s *Service) musicDownload(w http.ResponseWriter, r *http.Request) {
	dev := s.deviceFrom(r)
	if s.Downloads == nil {
		writeErr(w, http.StatusNotFound, "Ukjent nedlasting.")
		return
	}
	j, ok := s.Downloads.Get(r.PathValue("id"))
	if !ok {
		writeErr(w, http.StatusNotFound, "Ukjent nedlasting.")
		return
	}
	writeJSON(w, http.StatusOK, s.viewJob(j, dev.ID))
}

func (s *Service) musicDownloadRequest(w http.ResponseWriter, r *http.Request) {
	dev := s.deviceFrom(r)
	var in downloadRequest
	if !readJSON(w, r, &in) {
		return
	}
	if !dev.CanDownload {
		writeJSON(w, http.StatusForbidden, map[string]string{
			"error":  "not_allowed",
			"detail": "Denne enheten har ikke lov til å laste ned. Admin kan slå det på.",
		})
		return
	}
	j, err := s.newJob(r.Context(), in, false)
	if err != nil {
		writeJobErr(w, err)
		return
	}
	if s.Downloads.ActiveBy(dev.ID) >= maxActivePerDevice {
		writeJSON(w, http.StatusTooManyRequests, map[string]string{
			"error":  "too_many",
			"detail": fmt.Sprintf("Maks %d nedlastinger samtidig per enhet.", maxActivePerDevice),
		})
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

func (s *Service) musicDownloadCancel(w http.ResponseWriter, r *http.Request) {
	dev := s.deviceFrom(r)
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
		writeJSON(w, http.StatusForbidden, map[string]string{
			"error":  "not_allowed",
			"detail": "Bare enheten som startet nedlastingen kan avbryte den.",
		})
		return
	}
	if j.State.Active() {
		j, _ = s.Downloads.Cancel(j.ID)
	} else {
		s.Downloads.Remove(j.ID)
	}
	writeJSON(w, http.StatusOK, s.viewJob(j, dev.ID))
}

func (s *Service) adminDownloads(w http.ResponseWriter, r *http.Request) {
	out := s.musicCaps()
	out["items"] = s.jobList("admin")
	writeJSON(w, http.StatusOK, out)
}

func (s *Service) adminDownloadRequest(w http.ResponseWriter, r *http.Request) {
	var in downloadRequest
	if !readJSON(w, r, &in) {
		return
	}
	j, err := s.newJob(r.Context(), in, true)
	if err != nil {
		writeJobErr(w, err)
		return
	}
	j.RequestedBy, j.RequestedByName = "admin", "Admin"
	job, existing := s.Downloads.Add(j)
	out := s.musicCaps()
	out["items"] = s.jobList("admin")
	out["download"], out["existing"] = s.viewJob(job, "admin"), existing
	writeJSON(w, http.StatusOK, out)
}

func (s *Service) adminDownloadAction(w http.ResponseWriter, r *http.Request) {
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
	out := s.musicCaps()
	out["items"] = s.jobList("admin")
	writeJSON(w, http.StatusOK, out)
}

func (s *Service) adminDownloadsClear(w http.ResponseWriter, r *http.Request) {
	if s.Downloads != nil {
		s.Downloads.ClearFinished()
	}
	out := s.musicCaps()
	out["items"] = s.jobList("admin")
	writeJSON(w, http.StatusOK, out)
}

func readJSON(w http.ResponseWriter, r *http.Request, v any) bool {
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<16)).Decode(v); err != nil {
		writeErr(w, http.StatusBadRequest, "Ugyldig JSON.")
		return false
	}
	return true
}
