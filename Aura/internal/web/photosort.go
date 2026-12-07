package web

// Sorting photos: AuraCore tells photos from the camera, screenshots (with text, like a conversation or a
// receipt, or of a picture, which is seldom worth keeping), documents (a photographed or scanned sheet of
// paper) and videos apart, and finds pictures that are nearly the same (a burst, the same picture saved twice).
// It looks only at the picture itself, its name and what the camera wrote into it, on AuraCore, so nothing
// leaves the house. The rules are simple and can be wrong; the apps let people move a photo themselves.

import (
	"bytes"
	"encoding/binary"
	"fmt"
	"image"
	"math"
	"math/bits"
	"net/http"
	"regexp"
	"sort"
	"strconv"
	"strings"
)

// photoSortVersion is bumped when the rules change, so photos are looked at again.
const photoSortVersion = 1

// Kinds of photo.
const (
	kindPhoto      = "photo"
	kindScreenshot = "screenshot"
	kindDocument   = "document"
	kindVideo      = "video"
)

var screenshotName = regexp.MustCompile(`(?i)screen ?shot|screen_?capture|skjermbilde|skjermdump|bildschirmfoto|capture d.?(é|e)cran|captura de pantalla|captura de ecr|schermafbeelding|sk(æ|a)rmbillede|sk(ä|a)rmbild|zrzut ekranu|снимок экрана|скриншот|знімок екрана|スクリーンショット`)
var documentName = regexp.MustCompile(`(?i)\bscan|scanned|skann|kvittering|receipt|invoice|faktura|document|dokument|beleg|quittung|reçu|recibo`)

// photoStats are what the sorting rules look at, from the thumbnail.
type photoStats struct {
	flat   float64 // share of the picture in its two most common colours (large plain areas)
	sat    float64 // average colour saturation, 0–1
	bright float64 // share of near-white pixels
	dark   float64 // share of dark pixels (text, lines)
	hash   uint64  // difference hash: nearly the same picture, nearly the same hash
}

func statsOf(img image.Image) photoStats {
	b := img.Bounds()
	w, h := b.Dx(), b.Dy()
	if w == 0 || h == 0 {
		return photoStats{}
	}
	var st photoStats
	bins := map[uint16]int{}
	n := 0
	step := max(1, max(w, h)/200)
	for y := b.Min.Y; y < b.Max.Y; y += step {
		for x := b.Min.X; x < b.Max.X; x += step {
			r16, g16, b16, _ := img.At(x, y).RGBA()
			r, g, bl := float64(r16>>8), float64(g16>>8), float64(b16>>8)
			mx, mn := math.Max(r, math.Max(g, bl)), math.Min(r, math.Min(g, bl))
			if mx > 0 {
				st.sat += (mx - mn) / mx
			}
			lum := 0.299*r + 0.587*g + 0.114*bl
			if lum > 200 {
				st.bright++
			}
			if lum < 90 {
				st.dark++
			}
			bins[uint16(r16>>12)<<8|uint16(g16>>12)<<4|uint16(b16>>12)]++
			n++
		}
	}
	counts := make([]int, 0, len(bins))
	for _, c := range bins {
		counts = append(counts, c)
	}
	sort.Sort(sort.Reverse(sort.IntSlice(counts)))
	top := counts[0]
	if len(counts) > 1 {
		top += counts[1]
	}
	fn := float64(n)
	st.flat, st.sat, st.bright, st.dark = float64(top)/fn, st.sat/fn, st.bright/fn, st.dark/fn
	st.hash = dHash(img)
	return st
}

// dHash shrinks the picture to 9×8 grey squares and notes, for each row, whether each square is brighter than
// the next. Copies, resized or recompressed versions and burst shots come out with nearly the same 64 bits.
func dHash(img image.Image) uint64 {
	b := img.Bounds()
	w, h := b.Dx(), b.Dy()
	var grid [8][9]float64
	for gy := 0; gy < 8; gy++ {
		y0, y1 := b.Min.Y+gy*h/8, b.Min.Y+max((gy+1)*h/8, gy*h/8+1)
		for gx := 0; gx < 9; gx++ {
			x0, x1 := b.Min.X+gx*w/9, b.Min.X+max((gx+1)*w/9, gx*w/9+1)
			var sum, cnt float64
			sy, sx := max(1, (y1-y0)/6), max(1, (x1-x0)/6)
			for y := y0; y < y1; y += sy {
				for x := x0; x < x1; x += sx {
					r, g, bl, _ := img.At(x, y).RGBA()
					sum += 0.299*float64(r) + 0.587*float64(g) + 0.114*float64(bl)
					cnt++
				}
			}
			grid[gy][gx] = sum / max(cnt, 1)
		}
	}
	var hsh uint64
	for y := 0; y < 8; y++ {
		for x := 0; x < 8; x++ {
			hsh <<= 1
			if grid[y][x] > grid[y][x+1] {
				hsh |= 1
			}
		}
	}
	return hsh
}

// cameraMade says whether a JPEG names the camera that took it (EXIF Make or Model). Screenshots and pictures
// saved from the web do not.
func cameraMade(data []byte) bool {
	if len(data) < 4 || data[0] != 0xFF || data[1] != 0xD8 {
		return false
	}
	i := 2
	for i+4 <= len(data) && data[i] == 0xFF {
		marker := data[i+1]
		size := int(binary.BigEndian.Uint16(data[i+2:]))
		if marker == 0xDA || size < 2 || i+2+size > len(data) {
			return false
		}
		seg := data[i+4 : i+2+size]
		if marker == 0xE1 && len(seg) > 14 && string(seg[:6]) == "Exif\x00\x00" {
			return exifHasCamera(seg[6:])
		}
		i += 2 + size
	}
	return false
}

func exifHasCamera(t []byte) bool {
	if len(t) < 8 {
		return false
	}
	var bo binary.ByteOrder
	switch string(t[:2]) {
	case "II":
		bo = binary.LittleEndian
	case "MM":
		bo = binary.BigEndian
	default:
		return false
	}
	off := int(bo.Uint32(t[4:]))
	if off < 8 || off+2 > len(t) {
		return false
	}
	n := int(bo.Uint16(t[off:]))
	for k := 0; k < n && off+2+12*(k+1) <= len(t); k++ {
		e := t[off+2+12*k:]
		tag, count := bo.Uint16(e), bo.Uint32(e[4:])
		if (tag == 0x010F || tag == 0x0110) && count > 1 {
			return true
		}
	}
	return false
}

// classifyPhoto sorts one photo from the file (may be nil when it is not needed) and its thumbnail.
func classifyPhoto(m photoMeta, data, thumb []byte) photoMeta {
	m.Kind, m.Text, m.Keep, m.Hash = kindPhoto, false, false, ""
	m.Sort = photoSortVersion
	if strings.HasPrefix(m.Type, "video/") {
		m.Kind = kindVideo
		return m
	}
	var img image.Image
	if len(thumb) > 0 {
		img, _, _ = image.Decode(bytes.NewReader(thumb))
	}
	var w, h int
	if data != nil {
		if cfg, _, err := image.DecodeConfig(bytes.NewReader(data)); err == nil {
			w, h = cfg.Width, cfg.Height
		}
	}
	if img == nil && data != nil && w*h > 0 && w*h <= 40_000_000 {
		img, _, _ = image.Decode(bytes.NewReader(data))
	}
	if w == 0 && img != nil {
		w, h = img.Bounds().Dx(), img.Bounds().Dy()
	}
	camera := m.Type == "image/jpeg" && cameraMade(data)
	head := data
	if len(head) > 256<<10 {
		head = head[:256<<10]
	}
	tall := float64(max(w, h)) >= 1.6*float64(max(1, min(w, h)))
	screenshot := screenshotName.MatchString(m.Name) ||
		(m.Type == "image/png" && bytes.Contains(head, []byte(">Screenshot<"))) || // iPhone screenshots say so
		(m.Type == "image/png" && !camera && tall && min(w, h) >= 640)
	var st photoStats
	if img != nil {
		st = statsOf(img)
		m.Hash = strconv.FormatUint(st.hash, 16)
	}
	switch {
	case screenshot:
		m.Kind = kindScreenshot
		m.Text = img != nil && st.flat >= 0.4
		m.Keep = m.Text
	case documentName.MatchString(m.Name) ||
		img != nil && st.sat < 0.13 && st.bright > 0.5 && st.dark > 0.01 && st.dark < 0.35 && st.flat >= 0.25:
		m.Kind = kindDocument
		m.Keep = true
	}
	return m
}

// similarGroups finds photos that are nearly the same: the same hash (give or take a few bits), taken within
// two hours of each other, or exactly the same picture whenever. Each group is listed best first (the largest
// file, which usually has the most detail); groups are keyed by their first photo.
func similarGroups(idx map[string]photoMeta) [][]photoMeta {
	type item struct {
		m photoMeta
		h uint64
	}
	var list []item
	for _, m := range idx {
		if m.Hash == "" || m.Kind == kindVideo {
			continue
		}
		h, err := strconv.ParseUint(m.Hash, 16, 64)
		if err != nil {
			continue
		}
		list = append(list, item{m, h})
	}
	sort.Slice(list, func(i, j int) bool {
		if list[i].m.TakenAt != list[j].m.TakenAt {
			return list[i].m.TakenAt < list[j].m.TakenAt
		}
		return list[i].m.ID < list[j].m.ID
	})
	parent := make([]int, len(list))
	for i := range parent {
		parent[i] = i
	}
	var find func(int) int
	find = func(i int) int {
		for parent[i] != i {
			parent[i] = parent[parent[i]]
			i = parent[i]
		}
		return i
	}
	union := func(a, b int) { parent[find(a)] = find(b) }
	const window = 2 * 60 * 60 * 1000
	same := map[uint64]int{}
	for i := range list {
		if j, ok := same[list[i].h]; ok {
			union(i, j)
		} else {
			same[list[i].h] = i
		}
		for j := i + 1; j < len(list) && list[j].m.TakenAt-list[i].m.TakenAt <= window; j++ {
			if bits.OnesCount64(list[i].h^list[j].h) <= 6 && list[i].m.Kind == list[j].m.Kind {
				union(i, j)
			}
		}
	}
	groups := map[int][]photoMeta{}
	for i := range list {
		r := find(i)
		groups[r] = append(groups[r], list[i].m)
	}
	var out [][]photoMeta
	for _, g := range groups {
		if len(g) < 2 {
			continue
		}
		sort.Slice(g, func(i, j int) bool {
			if g[i].Size != g[j].Size {
				return g[i].Size > g[j].Size
			}
			return g[i].ID < g[j].ID
		})
		out = append(out, g)
	}
	sort.Slice(out, func(i, j int) bool { return out[i][0].TakenAt > out[j][0].TakenAt })
	return out
}

// sortPending looks at the profile's photos that have not been sorted (by these rules) yet, in the background.
func (s *Server) sortPending(profile string) {
	s.photos.mu.Lock()
	if s.photos.sorting == nil {
		s.photos.sorting = map[string]bool{}
	}
	if s.photos.sorting[profile] {
		s.photos.mu.Unlock()
		return
	}
	var ids []string
	for id, m := range s.photoIndex(profile) {
		if m.Sort < photoSortVersion {
			ids = append(ids, id)
		}
	}
	if len(ids) == 0 {
		s.photos.mu.Unlock()
		return
	}
	s.photos.sorting[profile] = true
	s.photos.mu.Unlock()
	go func() {
		defer func() {
			s.photos.mu.Lock()
			delete(s.photos.sorting, profile)
			s.photos.mu.Unlock()
		}()
		for n, id := range ids {
			s.sortOne(profile, id, n%50 == 49 || n == len(ids)-1)
		}
	}()
}

// sortOne sorts one stored photo and keeps the result (saving the index when save is set).
func (s *Server) sortOne(profile, id string, save bool) {
	s.photos.mu.Lock()
	m, ok := s.photoIndex(profile)[id]
	s.photos.mu.Unlock()
	if !ok {
		return
	}
	var data, thumb []byte
	if m.Thumb {
		thumb, _ = s.openPhotoPart(profile, id, "thumb", ".thumb")
	}
	if !strings.HasPrefix(m.Type, "video/") {
		data, _ = s.openPhotoPart(profile, id, "file", "")
	}
	sorted := classifyPhoto(m, data, thumb)
	s.photos.mu.Lock()
	defer s.photos.mu.Unlock()
	idx := s.photoIndex(profile)
	if cur, ok := idx[id]; ok {
		cur.Kind, cur.Text, cur.Keep, cur.Hash, cur.Sort = sorted.Kind, sorted.Text, sorted.Keep, sorted.Hash, sorted.Sort
		idx[id] = cur
	}
	if save {
		_ = s.savePhotoIndex(profile, idx)
	}
}

// GET /api/v1/photos/sorted: how the profile's photos are sorted, and the groups of nearly the same pictures.
func (s *Server) photosSorted(w http.ResponseWriter, r *http.Request) {
	profile, ok := s.photoProfile(w, r)
	if !ok {
		return
	}
	s.sortPending(profile)
	counts := map[string]int{kindPhoto: 0, kindScreenshot: 0, "screenshot_text": 0, kindDocument: 0, kindVideo: 0, "keep": 0}
	s.photos.mu.Lock()
	idx := s.photoIndex(profile)
	unsorted := 0
	copyIdx := make(map[string]photoMeta, len(idx))
	for id, m := range idx {
		copyIdx[id] = m
		if m.Sort < photoSortVersion {
			unsorted++
			continue
		}
		counts[m.Kind]++
		if m.Kind == kindScreenshot && m.Text {
			counts["screenshot_text"]++
		}
		if m.Keep {
			counts["keep"]++
		}
	}
	s.photos.mu.Unlock()
	type group struct {
		IDs   []string `json:"ids"`
		Keep  string   `json:"keep"`  // the one to keep (the largest)
		Bytes int64    `json:"bytes"` // what removing the others would free
	}
	groups := []group{}
	var spare int64
	for _, g := range similarGroups(copyIdx) {
		gr := group{Keep: g[0].ID}
		for i, m := range g {
			gr.IDs = append(gr.IDs, m.ID)
			if i > 0 {
				gr.Bytes += m.Size
			}
		}
		spare += gr.Bytes
		groups = append(groups, gr)
	}
	writeJSON(w, http.StatusOK, map[string]any{"counts": counts, "unsorted": unsorted, "similar": groups, "similar_bytes": spare})
}

// similarOf maps each photo in a group of nearly the same pictures to the group's key (its best photo).
func similarOf(idx map[string]photoMeta) map[string]string {
	out := map[string]string{}
	for _, g := range similarGroups(idx) {
		for _, m := range g {
			out[m.ID] = g[0].ID
		}
	}
	return out
}

func describeKinds() string {
	return fmt.Sprintf("%s, %s, %s or %s", kindPhoto, kindScreenshot, kindDocument, kindVideo)
}
