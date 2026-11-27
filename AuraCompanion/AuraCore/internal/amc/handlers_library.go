package amc

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"hash"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/library"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

const signedTTL = 24 * time.Hour

type signer struct {
	mac  hash.Hash
	dev  string
	exp  int64
	tail string
}

func newSigner(secret, deviceID string, exp int64) *signer {
	e := strconv.FormatInt(exp, 10)
	return &signer{
		mac:  hmac.New(sha256.New, []byte(secret)),
		dev:  deviceID,
		exp:  exp,
		tail: "?d=" + url.QueryEscape(deviceID) + "&e=" + e + "&s=",
	}
}

func (g *signer) sum(path string) string {
	g.mac.Reset()
	fmt.Fprintf(g.mac, "%s\n%s\n%d", path, g.dev, g.exp)
	var b [32]byte
	return base64.RawURLEncoding.EncodeToString(g.mac.Sum(b[:0])[:18])
}

func (g *signer) url(path string) string { return path + g.tail + g.sum(path) }

func signedExpiry() int64 {
	return time.Now().Add(signedTTL).Truncate(time.Hour).Add(time.Hour).Unix()
}

func (s *Service) verifySigned(r *http.Request) (config.Device, bool) {
	q := r.URL.Query()
	d, sig := q.Get("d"), q.Get("s")
	exp, err := strconv.ParseInt(q.Get("e"), 10, 64)
	if d == "" || sig == "" || err != nil || time.Now().Unix() > exp {
		return config.Device{}, false
	}
	cfg := s.store.Get()
	if cfg.URLSecret == "" || !hmac.Equal([]byte(sig), []byte(newSigner(cfg.URLSecret, d, exp).sum(r.URL.Path))) {
		return config.Device{}, false
	}
	dev, ok := cfg.Devices[d]
	return dev, ok
}

type trackJSON struct {
	*library.Track
	StreamURL string `json:"stream_url"`
	CoverURL  string `json:"cover_url,omitempty"`
}

type albumJSON struct {
	*library.Album
	CoverURL string `json:"cover_url,omitempty"`
}

type artistJSON struct {
	*library.Artist
	ImageURL string `json:"image_url,omitempty"`
}

type views struct {
	ix   *library.Index
	sign *signer
}

func (s *Service) views(r *http.Request, ix *library.Index) views {
	dev := s.deviceFrom(r)
	return views{ix: ix, sign: newSigner(s.store.Get().URLSecret, dev.ID, signedExpiry())}
}

func (v views) coverURL(al *library.Album) string {
	if al == nil || !al.HasCover {
		return ""
	}
	return v.sign.url("/api/library/cover/" + al.ID)
}

func (v views) track(t *library.Track) trackJSON {
	return trackJSON{Track: t, StreamURL: v.sign.url("/api/library/stream/" + t.ID), CoverURL: v.coverURL(v.ix.Album(t.AlbumID))}
}

func (v views) tracks(ts []*library.Track) []trackJSON {
	out := make([]trackJSON, len(ts))
	for i, t := range ts {
		out[i] = v.track(t)
	}
	return out
}

func (v views) album(a *library.Album) albumJSON {
	return albumJSON{Album: a, CoverURL: v.coverURL(a)}
}

func (v views) albums(as []*library.Album) []albumJSON {
	out := make([]albumJSON, len(as))
	for i, a := range as {
		out[i] = v.album(a)
	}
	return out
}

func (v views) artist(a *library.Artist) artistJSON {
	out := artistJSON{Artist: a}
	albums := v.ix.ArtistAlbums(a)
	for i := len(albums) - 1; i >= 0; i-- {
		if albums[i].HasCover {
			out.ImageURL = v.coverURL(albums[i])
			break
		}
	}
	return out
}

func (v views) artists(as []*library.Artist) []artistJSON {
	out := make([]artistJSON, len(as))
	for i, a := range as {
		out[i] = v.artist(a)
	}
	return out
}

func paging(r *http.Request) (offset, limit int) {
	offset, _ = strconv.Atoi(r.URL.Query().Get("offset"))
	limit, err := strconv.Atoi(r.URL.Query().Get("limit"))
	if err != nil || limit <= 0 {
		limit = 100
	}
	return maxInt(offset, 0), minInt(limit, 500)
}

func maxInt(a, b int) int {
	if a > b {
		return a
	}
	return b
}

func minInt(a, b int) int {
	if a < b {
		return a
	}
	return b
}

func writeLib(w http.ResponseWriter, r *http.Request, ix *library.Index, v any) {
	etag := `"` + ix.Version + "-" + strconv.FormatInt(time.Now().Truncate(time.Hour).Unix(), 36) + `"`
	w.Header().Set("ETag", etag)
	if r.Header.Get("If-None-Match") == etag {
		w.WriteHeader(http.StatusNotModified)
		return
	}
	writeJSON(w, http.StatusOK, v)
}

type pageJSON[T any] struct {
	Items   []T    `json:"items"`
	Total   int    `json:"total"`
	Offset  int    `json:"offset"`
	Limit   int    `json:"limit"`
	Version string `json:"version"`
}

func page[T, J any](ix *library.Index, r *http.Request, all []T, conv func([]T) []J) pageJSON[J] {
	off, lim := paging(r)
	return pageJSON[J]{Items: conv(library.Page(all, off, lim)), Total: len(all), Offset: off, Limit: lim, Version: ix.Version}
}

func (s *Service) index(w http.ResponseWriter) *library.Index {
	if s.noLibrary(w) {
		return nil
	}
	return s.Library.Index()
}

func (s *Service) noLibrary(w http.ResponseWriter) bool {
	if s.Library == nil {
		writeErr(w, http.StatusServiceUnavailable, "Musikkbiblioteket er ikke tilgjengelig.")
		return true
	}
	return false
}

func (s *Service) registerLibraryRoutes(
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

	reqDeviceOrSigned := func(h http.HandlerFunc) http.Handler {
		byToken := requireDevice(h)
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if authHdr := r.Header.Get("Authorization"); authHdr == "" {
				if s.adminLogged != nil && s.adminLogged(r) {
					h(w, r)
					return
				}
				if _, ok := s.verifySigned(r); ok {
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
		}
	}

	register("GET /api/library", reqReader(s.libStats))
	register("GET /api/library/artists", reqReader(s.libArtists))
	register("GET /api/library/artists/{id}", reqReader(s.libArtist))
	register("GET /api/library/albums", reqReader(s.libAlbums))
	register("GET /api/library/albums/{id}", reqReader(s.libAlbum))
	register("GET /api/library/tracks", reqReader(s.libTracks))
	register("GET /api/library/tracks/{id}", reqReader(s.libTrack))
	register("GET /api/library/search", reqReader(s.libSearch))
	register("GET /api/library/cover/{id}", reqDeviceOrSigned(s.libCover))
	register("GET /api/library/stream/{id}", reqDeviceOrSigned(s.libStream))

	register("GET /api/admin/library", requireAdmin(s.adminLibrary))
	register("POST /api/admin/library/scan", requireAdmin(s.adminScan))
}

func (s *Service) libStats(w http.ResponseWriter, r *http.Request) {
	if s.noLibrary(w) {
		return
	}
	st := s.Library.Status()
	writeJSON(w, http.StatusOK, map[string]any{
		"version":    st.Version,
		"artists":    st.Artists,
		"albums":     st.Albums,
		"tracks":     st.Tracks,
		"scanned_at": st.ScannedAt,
		"scanning":   st.Scanning,
	})
}

func (s *Service) libArtists(w http.ResponseWriter, r *http.Request) {
	if ix := s.index(w); ix != nil {
		writeLib(w, r, ix, page(ix, r, ix.Artists(), s.views(r, ix).artists))
	}
}

func (s *Service) libArtist(w http.ResponseWriter, r *http.Request) {
	ix := s.index(w)
	if ix == nil {
		return
	}
	a := ix.Artist(r.PathValue("id"))
	if a == nil {
		writeErr(w, http.StatusNotFound, "Ingen slik artist.")
		return
	}
	v := s.views(r, ix)
	writeLib(w, r, ix, map[string]any{"artist": v.artist(a), "albums": v.albums(ix.ArtistAlbums(a))})
}

func (s *Service) libAlbums(w http.ResponseWriter, r *http.Request) {
	ix := s.index(w)
	if ix == nil {
		return
	}
	sortBy := r.URL.Query().Get("sort")
	if sortBy != "" && sortBy != "name" && sortBy != "recent" && sortBy != "year" {
		writeErr(w, http.StatusBadRequest, "sort må være name, recent eller year.")
		return
	}
	writeLib(w, r, ix, page(ix, r, ix.Albums(sortBy), s.views(r, ix).albums))
}

func (s *Service) libAlbum(w http.ResponseWriter, r *http.Request) {
	ix := s.index(w)
	if ix == nil {
		return
	}
	a := ix.Album(r.PathValue("id"))
	if a == nil {
		writeErr(w, http.StatusNotFound, "Ingen slikt album.")
		return
	}
	v := s.views(r, ix)
	writeLib(w, r, ix, map[string]any{"album": v.album(a), "tracks": v.tracks(ix.AlbumTracks(a))})
}

func (s *Service) libTracks(w http.ResponseWriter, r *http.Request) {
	if ix := s.index(w); ix != nil {
		writeLib(w, r, ix, page(ix, r, ix.Tracks(), s.views(r, ix).tracks))
	}
}

func (s *Service) libTrack(w http.ResponseWriter, r *http.Request) {
	ix := s.index(w)
	if ix == nil {
		return
	}
	t := ix.Track(r.PathValue("id"))
	if t == nil {
		writeErr(w, http.StatusNotFound, "Ingen slikt spor.")
		return
	}
	writeLib(w, r, ix, s.views(r, ix).track(t))
}

func (s *Service) libSearch(w http.ResponseWriter, r *http.Request) {
	ix := s.index(w)
	if ix == nil {
		return
	}
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if q == "" || len(q) > 200 {
		writeErr(w, http.StatusBadRequest, "q er påkrevd (maks 200 tegn).")
		return
	}
	limit, err := strconv.Atoi(r.URL.Query().Get("limit"))
	if err != nil || limit <= 0 {
		limit = 20
	}
	res := ix.Find(q, minInt(limit, 100))
	v := s.views(r, ix)
	writeJSON(w, http.StatusOK, map[string]any{
		"artists": v.artists(res.Artists),
		"albums":  v.albums(res.Albums),
		"tracks":  v.tracks(res.Tracks),
	})
}

func (s *Service) libCover(w http.ResponseWriter, r *http.Request) {
	ix := s.index(w)
	if ix == nil {
		return
	}
	a := ix.Album(r.PathValue("id"))
	if a == nil {
		writeErr(w, http.StatusNotFound, "Ingen slikt album.")
		return
	}
	size := 512
	if v := r.URL.Query().Get("size"); v != "" {
		n, err := strconv.Atoi(v)
		if err != nil || !library.CoverSizes[n] {
			writeErr(w, http.StatusBadRequest, "size må være 0, 128, 256, 512 eller 1024.")
			return
		}
		size = n
	}
	img, mime, err := s.Library.Cover(a, size)
	if errors.Is(err, library.ErrNoCover) {
		writeErr(w, http.StatusNotFound, "Dette albumet har ikke omslag.")
		return
	}
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Kunne ikke lese omslaget.")
		return
	}
	w.Header().Set("Content-Type", mime)
	w.Header().Set("Cache-Control", "private, max-age=86400")
	w.Write(img)
}

func (s *Service) libStream(w http.ResponseWriter, r *http.Request) {
	ix := s.index(w)
	if ix == nil {
		return
	}
	f, t, err := ix.Open(r.PathValue("id"))
	if err != nil {
		if os.IsNotExist(err) {
			writeErr(w, http.StatusNotFound, "Ingen slikt spor.")
		} else {
			writeErr(w, http.StatusInternalServerError, "Kunne ikke åpne filen.")
		}
		return
	}
	defer f.Close()
	if !s.Library.Contains(t.Path) {
		writeErr(w, http.StatusNotFound, "Ingen slikt spor.")
		return
	}
	w.Header().Set("Content-Type", library.MimeTypes[t.Format])
	w.Header().Set("Cache-Control", "private, max-age=86400")
	http.ServeContent(w, r, filepath.Base(t.Path), t.ModTime, f)
}

func (s *Service) adminLibrary(w http.ResponseWriter, r *http.Request) {
	if s.noLibrary(w) {
		return
	}
	writeJSON(w, http.StatusOK, s.Library.Status())
}

func (s *Service) adminScan(w http.ResponseWriter, r *http.Request) {
	if s.noLibrary(w) {
		return
	}
	s.Library.RequestScan()
	writeJSON(w, http.StatusOK, s.Library.Status())
}

func writeErr(w http.ResponseWriter, status int, msg string) {
	writeJSON(w, status, map[string]string{"error": msg})
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}
