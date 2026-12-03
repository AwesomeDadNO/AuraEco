package web

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"image"
	"image/color"
	_ "image/gif"
	"image/jpeg"
	_ "image/png"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/signurl"
)

// Photo backup: each profile's photos and videos from its phones and tablets, kept on AuraCore and shown on
// the TV. Every file, its thumbnail and the profile's index are encrypted by AuraGuard, bound to the profile and
// the photo, so a file copied into another profile's folder cannot be opened there.

const (
	maxPhoto      = 64 << 20
	maxPhotoThumb = 1 << 20
	thumbEdge     = 360
)

var photoTypes = map[string]bool{
	"image/jpeg": true, "image/png": true, "image/heic": true, "image/heif": true, "image/webp": true,
	"image/gif": true, "video/mp4": true, "video/quicktime": true,
}

// A photo's id is the hex SHA-256 of its bytes (or a prefix of it), so the same picture sent twice, from two
// phones, is kept once.
var photoIDPattern = regexp.MustCompile(`^[a-f0-9]{16,64}$`)

type photoMeta struct {
	ID      string `json:"id"`
	Name    string `json:"name,omitempty"`
	Type    string `json:"type"`
	Size    int64  `json:"size"`
	TakenAt int64  `json:"taken_at"`
	AddedAt int64  `json:"added_at"`
	Thumb   bool   `json:"thumb"`
	// Sorting (photosort.go): photo, screenshot, document or video; Text is a screenshot with text in it; Keep
	// marks what is likely worth keeping (documents, screenshots with text); Hash finds nearly the same pictures.
	Kind string `json:"kind,omitempty"`
	Text bool   `json:"text,omitempty"`
	Keep bool   `json:"keep,omitempty"`
	Hash string `json:"hash,omitempty"`
	Sort int    `json:"sort,omitempty"`
}

// photoStore keeps each profile's index in memory once read.
type photoStore struct {
	mu      sync.Mutex
	index   map[string]map[string]photoMeta
	sorting map[string]bool // profiles whose photos are being sorted
}

func (s *Server) photosDir(profile string) string {
	sum := sha256.Sum256([]byte(profile))
	return filepath.Join(filepath.Dir(s.store.Path()), "photos", hex.EncodeToString(sum[:12]))
}

// photoProfile is the profile the caller's pairing belongs to (photos are AuraSync data, so they follow it).
func (s *Server) photoProfile(w http.ResponseWriter, r *http.Request) (string, bool) {
	if s.AuraSync == nil || s.guardVault() == nil {
		writeErr(w, http.StatusServiceUnavailable, "Photo backup needs AuraSync.")
		return "", false
	}
	profile, ok := s.AuraSync.ProfileOf(r)
	if !ok {
		writeErr(w, http.StatusUnauthorized, "Pair this device with AuraCore first.")
		return "", false
	}
	return profile, true
}

// photoIndex returns the profile's index; the caller holds s.photos.mu.
func (s *Server) photoIndex(profile string) map[string]photoMeta {
	if s.photos.index == nil {
		s.photos.index = map[string]map[string]photoMeta{}
	}
	if idx, ok := s.photos.index[profile]; ok {
		return idx
	}
	idx := map[string]photoMeta{}
	if data, err := os.ReadFile(filepath.Join(s.photosDir(profile), "index")); err == nil {
		if plain, err := s.guardVault().OpenBytes(data, "photo-index:"+profile); err == nil {
			_ = json.Unmarshal(plain, &idx)
		}
	}
	s.photos.index[profile] = idx
	return idx
}

func (s *Server) savePhotoIndex(profile string, idx map[string]photoMeta) error {
	b, err := json.Marshal(idx)
	if err != nil {
		return err
	}
	return writeFileAtomic(filepath.Join(s.photosDir(profile), "index"), s.guardVault().SealBytes(b, "photo-index:"+profile))
}

func writeFileAtomic(path string, data []byte) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, data, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, path)
}

func photoPurpose(profile, id, part string) string { return "photo-" + part + ":" + profile + "/" + id }

// GET /api/v1/photos?since=<added_at ms>&limit=[&kind=photo|screenshot|document|video][&keep=1]: the profile's
// photos, newest taken first.
func (s *Server) photosList(w http.ResponseWriter, r *http.Request) {
	profile, ok := s.photoProfile(w, r)
	if !ok {
		return
	}
	since, _ := strconv.ParseInt(r.URL.Query().Get("since"), 10, 64)
	kind, keepOnly := r.URL.Query().Get("kind"), r.URL.Query().Get("keep") == "1"
	if kind != "" && kind != kindPhoto && kind != kindScreenshot && kind != kindDocument && kind != kindVideo {
		writeErr(w, http.StatusBadRequest, "kind is "+describeKinds()+".")
		return
	}
	s.sortPending(profile)
	limit, _ := strconv.Atoi(r.URL.Query().Get("limit"))
	if limit <= 0 || limit > 1000 {
		limit = 500
	}
	s.photos.mu.Lock()
	idx := s.photoIndex(profile)
	var total int64
	list := make([]photoMeta, 0, len(idx))
	for _, m := range idx {
		total += m.Size
		if m.AddedAt > since && (kind == "" || m.Kind == kind) && (!keepOnly || m.Keep) {
			list = append(list, m)
		}
	}
	count := len(idx)
	similar := similarOf(idx)
	s.photos.mu.Unlock()
	sort.Slice(list, func(i, j int) bool {
		if list[i].TakenAt != list[j].TakenAt {
			return list[i].TakenAt > list[j].TakenAt
		}
		return list[i].ID < list[j].ID
	})
	more := len(list) > limit
	if more {
		list = list[:limit]
	}
	// Signed links (like films and posters): players and image loaders open them without the device token.
	sign := s.photoSigner(r)
	rows := make([]photoRow, len(list))
	for i, m := range list {
		rows[i].photoMeta = m
		rows[i].Similar = similar[m.ID]
		if sign != nil && photoProfilePattern.MatchString(profile) {
			link := "/api/v1/photo-links/" + profile + "/" + m.ID
			rows[i].URL = sign.URL(link)
			if m.Thumb {
				rows[i].ThumbURL = sign.URL(link + "/thumb")
			}
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"photos": rows, "count": count, "bytes": total, "more": more})
}

// POST /api/v1/photos: one photo or video as the body. Headers: Content-Type, X-Aura-Photo-Id (hex SHA-256 of
// the bytes), and optionally X-Aura-Taken-At (ms) and X-Aura-Name.
func (s *Server) photoUpload(w http.ResponseWriter, r *http.Request) {
	profile, ok := s.photoProfile(w, r)
	if !ok {
		return
	}
	typ := strings.ToLower(strings.TrimSpace(strings.SplitN(r.Header.Get("Content-Type"), ";", 2)[0]))
	if !photoTypes[typ] {
		writeErr(w, http.StatusUnsupportedMediaType, "Only photos and videos (JPEG, PNG, HEIC, WebP, GIF, MP4, MOV) are kept.")
		return
	}
	id := strings.ToLower(strings.TrimSpace(r.Header.Get("X-Aura-Photo-Id")))
	if !photoIDPattern.MatchString(id) {
		writeErr(w, http.StatusBadRequest, "X-Aura-Photo-Id must be the photo's SHA-256 in hex.")
		return
	}
	s.photos.mu.Lock()
	_, have := s.photoIndex(profile)[id]
	s.photos.mu.Unlock()
	if have {
		_, _ = io.Copy(io.Discard, io.LimitReader(r.Body, maxPhoto))
		writeJSON(w, http.StatusOK, map[string]any{"id": id, "existing": true})
		return
	}
	data, err := io.ReadAll(io.LimitReader(r.Body, maxPhoto+1))
	if err != nil || len(data) == 0 {
		writeErr(w, http.StatusBadRequest, "The photo did not arrive.")
		return
	}
	if len(data) > maxPhoto {
		writeErr(w, http.StatusRequestEntityTooLarge, "Photos and videos up to 64 MB are kept.")
		return
	}
	sum := sha256.Sum256(data)
	if !strings.HasPrefix(hex.EncodeToString(sum[:]), id) {
		writeErr(w, http.StatusBadRequest, "The photo does not match its id; it was damaged on the way.")
		return
	}
	taken, _ := strconv.ParseInt(r.Header.Get("X-Aura-Taken-At"), 10, 64)
	now := time.Now().UnixMilli()
	if taken <= 0 || taken > now+86_400_000 {
		taken = now
	}
	name := strings.TrimSpace(filepath.Base(r.Header.Get("X-Aura-Name")))
	if len(name) > 200 || name == "." || name == "/" {
		name = ""
	}
	v, dir := s.guardVault(), s.photosDir(profile)
	if err := writeFileAtomic(filepath.Join(dir, id), v.SealBytes(data, photoPurpose(profile, id, "file"))); err != nil {
		writeErr(w, http.StatusInternalServerError, "The photo could not be saved: "+err.Error())
		return
	}
	meta := photoMeta{ID: id, Name: name, Type: typ, Size: int64(len(data)), TakenAt: taken, AddedAt: now}
	thumb, ok := makeThumbnail(data)
	if ok {
		if writeFileAtomic(filepath.Join(dir, id+".thumb"), v.SealBytes(thumb, photoPurpose(profile, id, "thumb"))) == nil {
			meta.Thumb = true
		}
	}
	meta = classifyPhoto(meta, data, thumb)
	s.photos.mu.Lock()
	idx := s.photoIndex(profile)
	if prev, ok := idx[id]; ok { // sent twice at once: keep the first
		meta = prev
	} else {
		idx[id] = meta
		err = s.savePhotoIndex(profile, idx)
	}
	s.photos.mu.Unlock()
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "The photo list could not be saved: "+err.Error())
		return
	}
	writeJSON(w, http.StatusCreated, meta)
}

func (s *Server) photoMetaFor(w http.ResponseWriter, r *http.Request) (string, photoMeta, bool) {
	profile, ok := s.photoProfile(w, r)
	if !ok {
		return "", photoMeta{}, false
	}
	id := strings.ToLower(r.PathValue("id"))
	s.photos.mu.Lock()
	m, have := s.photoIndex(profile)[id]
	s.photos.mu.Unlock()
	if !photoIDPattern.MatchString(id) || !have {
		http.NotFound(w, r)
		return "", photoMeta{}, false
	}
	return profile, m, true
}

type photoRow struct {
	photoMeta
	URL      string `json:"url,omitempty"`
	ThumbURL string `json:"thumb_url,omitempty"`
	Similar  string `json:"similar,omitempty"` // the best photo of its group of nearly the same pictures
}

var photoProfilePattern = regexp.MustCompile(`^[A-Za-z0-9_.-]{1,64}$`)

func (s *Server) photoSigner(r *http.Request) *signurl.Signer {
	if token := auth.BearerToken(r); token != "" {
		if dev, ok := s.devices.AuthenticateToken(token); ok {
			return signurl.For(s.store, dev.ID)
		}
		return nil
	}
	if _, ok := s.loggedIn(r); ok {
		return signurl.For(s.store, "admin")
	}
	return nil
}

// GET /api/v1/photo-links/{profile}/{id}[/thumb]: a signed link from photosList.
func (s *Server) photoLink(thumb bool) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if _, ok := signurl.Verify(s.store, r); !ok || s.guardVault() == nil {
			writeErr(w, http.StatusUnauthorized, "This photo link has expired.")
			return
		}
		profile, id := r.PathValue("profile"), strings.ToLower(r.PathValue("id"))
		s.photos.mu.Lock()
		m, have := s.photoIndex(profile)[id]
		s.photos.mu.Unlock()
		if !photoProfilePattern.MatchString(profile) || !photoIDPattern.MatchString(id) || !have {
			http.NotFound(w, r)
			return
		}
		if thumb {
			s.servePhotoThumb(w, r, profile, m)
		} else {
			s.servePhotoFile(w, r, profile, m)
		}
	}
}

// GET /api/v1/photos/{id}: the photo itself (ranges work, so videos can be scrubbed).
func (s *Server) photoFile(w http.ResponseWriter, r *http.Request) {
	if profile, m, ok := s.photoMetaFor(w, r); ok {
		s.servePhotoFile(w, r, profile, m)
	}
}

func (s *Server) servePhotoFile(w http.ResponseWriter, r *http.Request, profile string, m photoMeta) {
	data, err := s.openPhotoPart(profile, m.ID, "file", "")
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	w.Header().Set("Content-Type", m.Type)
	w.Header().Set("Cache-Control", "private, max-age=86400")
	http.ServeContent(w, r, "", time.UnixMilli(m.AddedAt), bytes.NewReader(data))
}

// GET /api/v1/photos/{id}/thumb: a small JPEG for grids.
func (s *Server) photoThumb(w http.ResponseWriter, r *http.Request) {
	if profile, m, ok := s.photoMetaFor(w, r); ok {
		s.servePhotoThumb(w, r, profile, m)
	}
}

func (s *Server) servePhotoThumb(w http.ResponseWriter, r *http.Request, profile string, m photoMeta) {
	if !m.Thumb {
		http.NotFound(w, r)
		return
	}
	data, err := s.openPhotoPart(profile, m.ID, "thumb", ".thumb")
	if err != nil {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Content-Type", "image/jpeg")
	w.Header().Set("Cache-Control", "private, max-age=86400")
	_, _ = w.Write(data)
}

// PUT /api/v1/photos/{id}/thumb: the phone's own thumbnail (HEIC and videos, which AuraCore cannot read).
func (s *Server) photoPutThumb(w http.ResponseWriter, r *http.Request) {
	profile, m, ok := s.photoMetaFor(w, r)
	if !ok {
		return
	}
	data, err := io.ReadAll(io.LimitReader(r.Body, maxPhotoThumb+1))
	if err != nil || len(data) == 0 || len(data) > maxPhotoThumb {
		writeErr(w, http.StatusBadRequest, "A thumbnail is a JPEG up to 1 MB.")
		return
	}
	if _, format, err := image.DecodeConfig(bytes.NewReader(data)); err != nil || format != "jpeg" {
		writeErr(w, http.StatusBadRequest, "A thumbnail is a JPEG up to 1 MB.")
		return
	}
	if err := writeFileAtomic(filepath.Join(s.photosDir(profile), m.ID+".thumb"),
		s.guardVault().SealBytes(data, photoPurpose(profile, m.ID, "thumb"))); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	s.photos.mu.Lock()
	idx := s.photoIndex(profile)
	if cur, ok := idx[m.ID]; ok && !cur.Thumb {
		cur.Thumb = true
		idx[m.ID] = cur
		err = s.savePhotoIndex(profile, idx)
	}
	s.photos.mu.Unlock()
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	// The phone's thumbnail is what AuraCore sorts HEIC photos by: look again now it is here.
	go s.sortOne(profile, m.ID, true)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// DELETE /api/v1/photos/{id}
func (s *Server) photoDelete(w http.ResponseWriter, r *http.Request) {
	profile, m, ok := s.photoMetaFor(w, r)
	if !ok {
		return
	}
	s.photos.mu.Lock()
	idx := s.photoIndex(profile)
	delete(idx, m.ID)
	err := s.savePhotoIndex(profile, idx)
	s.photos.mu.Unlock()
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	dir := s.photosDir(profile)
	_ = os.Remove(filepath.Join(dir, m.ID))
	_ = os.Remove(filepath.Join(dir, m.ID+".thumb"))
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "id": m.ID})
}

func (s *Server) openPhotoPart(profile, id, part, suffix string) ([]byte, error) {
	sealed, err := os.ReadFile(filepath.Join(s.photosDir(profile), id+suffix))
	if err != nil {
		return nil, errors.New("the photo is missing on disk")
	}
	return s.guardVault().OpenBytes(sealed, photoPurpose(profile, id, part))
}

// makeThumbnail scales a JPEG, PNG or GIF down to at most thumbEdge pixels on its long side. Formats Go cannot
// read (HEIC, WebP, videos) get the phone's thumbnail instead.
func makeThumbnail(data []byte) ([]byte, bool) {
	cfg, _, err := image.DecodeConfig(bytes.NewReader(data))
	if err != nil || cfg.Width <= 0 || cfg.Height <= 0 || cfg.Width*cfg.Height > 80_000_000 {
		return nil, false
	}
	src, _, err := image.Decode(bytes.NewReader(data))
	if err != nil {
		return nil, false
	}
	b := src.Bounds()
	sw, sh := b.Dx(), b.Dy()
	scale := float64(thumbEdge) / float64(max(sw, sh))
	if scale > 1 {
		scale = 1
	}
	dw, dh := max(1, int(float64(sw)*scale)), max(1, int(float64(sh)*scale))
	dst := image.NewRGBA(image.Rect(0, 0, dw, dh))
	// Box filter: each target pixel is the average of the source pixels it covers.
	for y := 0; y < dh; y++ {
		y0, y1 := b.Min.Y+y*sh/dh, b.Min.Y+max((y+1)*sh/dh, y*sh/dh+1)
		for x := 0; x < dw; x++ {
			x0, x1 := b.Min.X+x*sw/dw, b.Min.X+max((x+1)*sw/dw, x*sw/dw+1)
			var r, g, bl, n uint64
			stepY, stepX := max(1, (y1-y0)/4), max(1, (x1-x0)/4) // at most 4×4 samples per pixel
			for sy := y0; sy < y1; sy += stepY {
				for sx := x0; sx < x1; sx += stepX {
					cr, cg, cb, _ := src.At(sx, sy).RGBA()
					r, g, bl, n = r+uint64(cr), g+uint64(cg), bl+uint64(cb), n+1
				}
			}
			dst.SetRGBA(x, y, color.RGBA{uint8(r / n >> 8), uint8(g / n >> 8), uint8(bl / n >> 8), 255})
		}
	}
	var out bytes.Buffer
	if jpeg.Encode(&out, dst, &jpeg.Options{Quality: 78}) != nil {
		return nil, false
	}
	return out.Bytes(), true
}
