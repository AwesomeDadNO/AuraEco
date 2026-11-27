package web

import (
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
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

	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/library"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/link"
)

// libraryRoutes registers the app-facing library API and the admin's scan
// controls. See docs/library-api.md.
func (s *Server) libraryRoutes(mux *http.ServeMux) {
	// Apps read the library with their device token; the library page in the
	// browser reads it with the admin login.
	mux.Handle("GET /api/library", s.requireReader(s.libStats))
	mux.Handle("GET /api/library/artists", s.requireReader(s.libArtists))
	mux.Handle("GET /api/library/artists/{id}", s.requireReader(s.libArtist))
	mux.Handle("GET /api/library/albums", s.requireReader(s.libAlbums))
	mux.Handle("GET /api/library/albums/{id}", s.requireReader(s.libAlbum))
	mux.Handle("GET /api/library/tracks", s.requireReader(s.libTracks))
	mux.Handle("GET /api/library/tracks/{id}", s.requireReader(s.libTrack))
	mux.Handle("GET /api/library/search", s.requireReader(s.libSearch))
	mux.Handle("GET /api/library/cover/{id}", s.requireDeviceOrSigned(s.libCover))
	mux.Handle("GET /api/library/stream/{id}", s.requireDeviceOrSigned(s.libStream))

	mux.Handle("GET /api/admin/library", s.requireAdmin(s.adminLibrary))
	mux.Handle("POST /api/admin/library/scan", s.requireAdmin(s.adminScan))
	s.musicRoutes(mux)
}

func (s *Server) index(w http.ResponseWriter) *library.Index {
	if s.noLibrary(w) {
		return nil
	}
	return s.Library.Index()
}

// ---- signed URLs ------------------------------------------------------------

// Stream and cover URLs carry a signature so players and image loaders that
// cannot send an Authorization header can still fetch them. The signature is
// bound to the device (removing the device revokes its URLs) and expires
// after a day; the expiry is rounded to the hour so URLs stay cacheable.
const signedTTL = 24 * time.Hour

// signer signs many URLs for one device: a list response signs two per
// item, so the key and expiry are set up once per request.
type signer struct {
	mac  hash.Hash
	dev  string
	exp  int64
	tail string // "?d=…&e=…&s=" before the signature
}

func newSigner(secret, deviceID string, exp int64) *signer {
	e := strconv.FormatInt(exp, 10)
	return &signer{mac: hmac.New(sha256.New, []byte(secret)), dev: deviceID, exp: exp,
		tail: "?d=" + url.QueryEscape(deviceID) + "&e=" + e + "&s="}
}

func (g *signer) sum(path string) string {
	g.mac.Reset()
	fmt.Fprintf(g.mac, "%s\n%s\n%d", path, g.dev, g.exp)
	var b [32]byte
	return base64.RawURLEncoding.EncodeToString(g.mac.Sum(b[:0])[:18])
}

func (g *signer) url(path string) string { return path + g.tail + g.sum(path) }

func signedExpiry() int64 { return time.Now().Add(signedTTL).Truncate(time.Hour).Add(time.Hour).Unix() }

func (s *Server) signedURL(path, deviceID string) string {
	return newSigner(s.store.Get().URLSecret, deviceID, signedExpiry()).url(path)
}

func (s *Server) verifySigned(r *http.Request) (config.Device, bool) {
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

// adminDevice stands in for the device when the admin browses the library.
var adminDevice = config.Device{ID: link.AdminCreator, Name: "Admin"}

// requireReader lets a paired app (bearer token) or the logged-in admin
// (cookie, for the library page) read the library.
func (s *Server) requireReader(h http.HandlerFunc) http.Handler {
	byToken := s.requireDevice(h)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if bearer(r) == "" {
			if _, ok := s.loggedIn(r); ok {
				h(w, r.WithContext(context.WithValue(r.Context(), ctxKey{}, adminDevice)))
				return
			}
		}
		byToken.ServeHTTP(w, r)
	})
}

func (s *Server) requireDeviceOrSigned(h http.HandlerFunc) http.Handler {
	byToken := s.requireDevice(h)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if bearer(r) == "" {
			// The library page's <img> and <audio> send the admin cookie.
			if _, ok := s.loggedIn(r); ok {
				h(w, r.WithContext(context.WithValue(r.Context(), ctxKey{}, adminDevice)))
				return
			}
			if dev, ok := s.verifySigned(r); ok {
				h(w, r.WithContext(context.WithValue(r.Context(), ctxKey{}, dev)))
				return
			}
		}
		byToken.ServeHTTP(w, r)
	})
}

// ---- JSON shapes ------------------------------------------------------------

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
	ImageURL string `json:"image_url,omitempty"` // cover of the artist's newest album
}

type views struct {
	ix   *library.Index
	sign *signer
}

func (s *Server) views(r *http.Request, ix *library.Index) views {
	return views{ix: ix, sign: newSigner(s.store.Get().URLSecret, deviceFrom(r).ID, signedExpiry())}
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

func (v views) album(a *library.Album) albumJSON { return albumJSON{Album: a, CoverURL: v.coverURL(a)} }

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

// ---- handlers ---------------------------------------------------------------

func paging(r *http.Request) (offset, limit int) {
	offset, _ = strconv.Atoi(r.URL.Query().Get("offset"))
	limit, err := strconv.Atoi(r.URL.Query().Get("limit"))
	if err != nil || limit <= 0 {
		limit = 100
	}
	return max(offset, 0), min(limit, 500)
}

// writeLib writes a library response with an ETag, so apps can cache lists
// and get 304 until the library (or the hour of the signed URLs) changes.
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

// noLibrary writes a 503 and returns true when there is no library.
func (s *Server) noLibrary(w http.ResponseWriter) bool {
	if s.Library == nil {
		writeErr(w, http.StatusServiceUnavailable, "Library is not available.")
		return true
	}
	return false
}

func (s *Server) libStats(w http.ResponseWriter, r *http.Request) {
	if s.noLibrary(w) {
		return
	}
	st := s.Library.Status()
	writeJSON(w, http.StatusOK, map[string]any{
		"version": st.Version, "artists": st.Artists, "albums": st.Albums, "tracks": st.Tracks,
		"scanned_at": st.ScannedAt, "scanning": st.Scanning,
	})
}

func (s *Server) libArtists(w http.ResponseWriter, r *http.Request) {
	if ix := s.index(w); ix != nil {
		writeLib(w, r, ix, page(ix, r, ix.Artists(), s.views(r, ix).artists))
	}
}

func (s *Server) libArtist(w http.ResponseWriter, r *http.Request) {
	ix := s.index(w)
	if ix == nil {
		return
	}
	a := ix.Artist(r.PathValue("id"))
	if a == nil {
		writeErr(w, http.StatusNotFound, "No such artist.")
		return
	}
	v := s.views(r, ix)
	writeLib(w, r, ix, map[string]any{"artist": v.artist(a), "albums": v.albums(ix.ArtistAlbums(a))})
}

func (s *Server) libAlbums(w http.ResponseWriter, r *http.Request) {
	ix := s.index(w)
	if ix == nil {
		return
	}
	sortBy := r.URL.Query().Get("sort")
	if sortBy != "" && sortBy != "name" && sortBy != "recent" && sortBy != "year" {
		writeErr(w, http.StatusBadRequest, "sort must be name, recent or year.")
		return
	}
	writeLib(w, r, ix, page(ix, r, ix.Albums(sortBy), s.views(r, ix).albums))
}

func (s *Server) libAlbum(w http.ResponseWriter, r *http.Request) {
	ix := s.index(w)
	if ix == nil {
		return
	}
	a := ix.Album(r.PathValue("id"))
	if a == nil {
		writeErr(w, http.StatusNotFound, "No such album.")
		return
	}
	v := s.views(r, ix)
	writeLib(w, r, ix, map[string]any{"album": v.album(a), "tracks": v.tracks(ix.AlbumTracks(a))})
}

func (s *Server) libTracks(w http.ResponseWriter, r *http.Request) {
	if ix := s.index(w); ix != nil {
		writeLib(w, r, ix, page(ix, r, ix.Tracks(), s.views(r, ix).tracks))
	}
}

func (s *Server) libTrack(w http.ResponseWriter, r *http.Request) {
	ix := s.index(w)
	if ix == nil {
		return
	}
	t := ix.Track(r.PathValue("id"))
	if t == nil {
		writeErr(w, http.StatusNotFound, "No such track.")
		return
	}
	writeLib(w, r, ix, s.views(r, ix).track(t))
}

func (s *Server) libSearch(w http.ResponseWriter, r *http.Request) {
	ix := s.index(w)
	if ix == nil {
		return
	}
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if q == "" || len(q) > 200 {
		writeErr(w, http.StatusBadRequest, "q is required (max 200 characters).")
		return
	}
	limit, err := strconv.Atoi(r.URL.Query().Get("limit"))
	if err != nil || limit <= 0 {
		limit = 20
	}
	res := ix.Find(q, min(limit, 100))
	v := s.views(r, ix)
	writeJSON(w, http.StatusOK, map[string]any{
		"artists": v.artists(res.Artists), "albums": v.albums(res.Albums), "tracks": v.tracks(res.Tracks),
	})
}

func (s *Server) libCover(w http.ResponseWriter, r *http.Request) {
	ix := s.index(w)
	if ix == nil {
		return
	}
	a := ix.Album(r.PathValue("id"))
	if a == nil {
		writeErr(w, http.StatusNotFound, "No such album.")
		return
	}
	size := 512
	if v := r.URL.Query().Get("size"); v != "" {
		n, err := strconv.Atoi(v)
		if err != nil || !library.CoverSizes[n] {
			writeErr(w, http.StatusBadRequest, "size must be 0, 128, 256, 512 or 1024.")
			return
		}
		size = n
	}
	img, mime, err := s.Library.Cover(a, size)
	if errors.Is(err, library.ErrNoCover) {
		writeErr(w, http.StatusNotFound, "This album has no cover.")
		return
	}
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "Could not read the cover.")
		return
	}
	w.Header().Set("Content-Type", mime)
	w.Header().Set("Cache-Control", "private, max-age=86400")
	w.Write(img)
}

// libStream serves the original file with HTTP Range support (seeking).
func (s *Server) libStream(w http.ResponseWriter, r *http.Request) {
	ix := s.index(w)
	if ix == nil {
		return
	}
	f, t, err := ix.Open(r.PathValue("id"))
	if err != nil {
		if os.IsNotExist(err) {
			writeErr(w, http.StatusNotFound, "No such track.")
		} else {
			writeErr(w, http.StatusInternalServerError, "Could not open the file.")
		}
		return
	}
	defer f.Close()
	if !s.Library.Contains(t.Path) {
		writeErr(w, http.StatusNotFound, "No such track.")
		return
	}
	w.Header().Set("Content-Type", library.MimeTypes[t.Format])
	w.Header().Set("Cache-Control", "private, max-age=86400")
	http.ServeContent(w, r, filepath.Base(t.Path), t.ModTime, f)
}

// ---- admin ------------------------------------------------------------------

func (s *Server) adminLibrary(w http.ResponseWriter, r *http.Request) {
	if s.noLibrary(w) {
		return
	}
	writeJSON(w, http.StatusOK, s.Library.Status())
}

func (s *Server) adminScan(w http.ResponseWriter, r *http.Request) {
	if s.noLibrary(w) {
		return
	}
	s.Library.RequestScan()
	writeJSON(w, http.StatusOK, s.Library.Status())
}
