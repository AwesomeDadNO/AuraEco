package web

import (
	"bytes"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"image"
	"image/color"
	"image/jpeg"
	"image/png"
	"math/rand"
	"net/http"
	"strconv"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/guard"
)

// withEXIF puts an EXIF block naming a camera (Make) into a JPEG, in the given byte order.
func withEXIF(t *testing.T, jpg []byte, bigEndian bool) []byte {
	t.Helper()
	var bo binary.AppendByteOrder = binary.LittleEndian
	tiff := []byte("II*\x00")
	if bigEndian {
		bo, tiff = binary.BigEndian, []byte("MM\x00*")
	}
	tiff = bo.AppendUint32(tiff, 8)
	tiff = bo.AppendUint16(tiff, 1)        // one entry
	tiff = bo.AppendUint16(tiff, 0x010F)   // Make
	tiff = bo.AppendUint16(tiff, 2)        // ASCII
	tiff = bo.AppendUint32(tiff, 6)        // "Canon\0"
	tiff = bo.AppendUint32(tiff, 8+2+12+4) // value after the IFD
	tiff = bo.AppendUint32(tiff, 0)        // no next IFD
	tiff = append(tiff, "Canon\x00"...)
	seg := append([]byte("Exif\x00\x00"), tiff...)
	app1 := []byte{0xFF, 0xE1, 0, 0}
	binary.BigEndian.PutUint16(app1[2:], uint16(len(seg)+2))
	out := append([]byte{}, jpg[:2]...)
	out = append(out, app1...)
	out = append(out, seg...)
	return append(out, jpg[2:]...)
}

func encodeJPEG(t *testing.T, img image.Image, q int) []byte {
	t.Helper()
	var b bytes.Buffer
	if err := jpeg.Encode(&b, img, &jpeg.Options{Quality: q}); err != nil {
		t.Fatal(err)
	}
	return b.Bytes()
}

func encodePNG(t *testing.T, img image.Image) []byte {
	t.Helper()
	var b bytes.Buffer
	if err := png.Encode(&b, img); err != nil {
		t.Fatal(err)
	}
	return b.Bytes()
}

// scenery is a colourful picture (a camera photo or a picture on the web).
func scenery(w, h int, seed int64) *image.RGBA {
	r := rand.New(rand.NewSource(seed))
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	cx, cy := r.Intn(w), r.Intn(h)
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			d := (x-cx)*(x-cx) + (y-cy)*(y-cy)
			img.Set(x, y, color.RGBA{uint8(x * 255 / w), uint8(120 + d%90), uint8(255 - y*255/h), 255})
		}
	}
	return img
}

// textPage is white with rows of dark "words": a chat screenshot or a sheet of paper.
func textPage(w, h int, bg color.RGBA, noise int) *image.RGBA {
	r := rand.New(rand.NewSource(7))
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			c := bg
			if noise > 0 {
				n := r.Intn(2*noise+1) - noise
				c = color.RGBA{uint8(int(c.R) + n), uint8(int(c.G) + n), uint8(int(c.B) + n), 255}
			}
			line, col := y%(h/30), x%(w/12)
			if line < h/90 && col < w/14 && (x/(w/12)+y/(h/30))%5 != 0 && x > w/12 && x < w-w/12 {
				c = color.RGBA{30, 30, 35, 255}
			}
			img.Set(x, y, c)
		}
	}
	return img
}

func TestClassifyPhoto(t *testing.T) {
	cases := []struct {
		name, file, typ string
		data            []byte
		kind            string
		text, keep      bool
	}{
		{"camera photo", "IMG_0001.JPG", "image/jpeg", withEXIF(t, encodeJPEG(t, scenery(1200, 900, 1), 85), false), kindPhoto, false, false},
		{"camera photo, big-endian EXIF", "IMG_0002.JPG", "image/jpeg", withEXIF(t, encodeJPEG(t, scenery(900, 1200, 2), 85), true), kindPhoto, false, false},
		{"chat screenshot", "IMG_0003.PNG", "image/png", encodePNG(t, textPage(1080, 2340, color.RGBA{255, 255, 255, 255}, 0)), kindScreenshot, true, true},
		{"screenshot of a picture", "IMG_0004.PNG", "image/png", encodePNG(t, scenery(1080, 2340, 3)), kindScreenshot, false, false},
		{"screenshot by name", "Screenshot_20261203-101500.jpg", "image/jpeg", encodeJPEG(t, scenery(800, 600, 4), 85), kindScreenshot, false, false},
		{"Norwegian screenshot name", "Skjermbilde 2026-12-03 kl. 10.15.00.png", "image/png", encodePNG(t, textPage(1400, 900, color.RGBA{250, 250, 250, 255}, 0)), kindScreenshot, true, true},
		{"photographed sheet of paper", "IMG_0005.JPG", "image/jpeg", withEXIF(t, encodeJPEG(t, textPage(1200, 1600, color.RGBA{236, 234, 230, 255}, 3), 85), false), kindDocument, false, true},
		{"scan by name", "Scan 3. des. 2026.jpeg", "image/jpeg", encodeJPEG(t, scenery(600, 800, 5), 85), kindDocument, false, true},
		{"video", "VID_0001.mp4", "video/mp4", []byte("not decoded"), kindVideo, false, false},
	}
	for _, c := range cases {
		m := photoMeta{ID: c.file, Name: c.file, Type: c.typ, Size: int64(len(c.data))}
		thumb, _ := makeThumbnail(c.data)
		got := classifyPhoto(m, c.data, thumb)
		if got.Kind != c.kind || got.Text != c.text || got.Keep != c.keep || got.Sort != photoSortVersion {
			t.Errorf("%s: got kind=%s text=%v keep=%v, want %s %v %v", c.name, got.Kind, got.Text, got.Keep, c.kind, c.text, c.keep)
		}
		if c.kind != kindVideo && got.Hash == "" {
			t.Errorf("%s: no hash", c.name)
		}
	}
	if cameraMade(encodeJPEG(t, scenery(50, 50, 6), 80)) {
		t.Error("a JPEG without EXIF named a camera")
	}
}

func TestSimilarGroups(t *testing.T) {
	a := scenery(1200, 900, 11)
	burst := image.NewRGBA(a.Bounds())
	copy(burst.Pix, a.Pix)
	for i := 0; i < len(burst.Pix); i += 97 { // a little different, like the next shot in a burst
		burst.Pix[i] ^= 0x07
	}
	other := textPage(1200, 900, color.RGBA{255, 255, 255, 255}, 0)
	mk := func(id string, img image.Image, q int, taken int64) photoMeta {
		data := encodeJPEG(t, img, q)
		thumb, _ := makeThumbnail(data)
		m := classifyPhoto(photoMeta{ID: id, Type: "image/jpeg", Size: int64(len(data)), TakenAt: taken}, data, thumb)
		return m
	}
	hour := int64(time.Hour / time.Millisecond)
	idx := map[string]photoMeta{
		"a1": mk("a1", a, 95, 10*hour),
		"a2": mk("a2", burst, 60, 10*hour+2000),
		"a3": mk("a3", a, 40, 10*hour+5000),
		"b":  mk("b", other, 90, 10*hour+3000),
		"a4": mk("a4", a, 80, 30*hour), // the same picture a day later: the same hash still groups it
	}
	groups := similarGroups(idx)
	if len(groups) != 1 {
		t.Fatalf("groups: %+v", groups)
	}
	g := groups[0]
	if len(g) != 4 || g[0].ID != "a1" {
		ids := []string{}
		for _, m := range g {
			ids = append(ids, m.ID+"("+strconv.FormatInt(m.Size, 10)+")")
		}
		t.Fatalf("group: %v (the largest first)", ids)
	}
	if s := similarOf(idx); s["a3"] != "a1" || s["b"] != "" {
		t.Errorf("similarOf: %v", s)
	}
}

func TestPhotosSortedAPI(t *testing.T) {
	s, h, _, phone := connectServer(t)
	g, err := guard.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	s.guard = g
	up := func(name, typ string, data []byte) string {
		sum := sha256.Sum256(data)
		id := hex.EncodeToString(sum[:])
		if w := photoRequest(h, "POST", "/api/v1/photos", phone, data, "Content-Type", typ, "X-Aura-Photo-Id", id, "X-Aura-Name", name); w.Code != http.StatusCreated {
			t.Fatalf("upload %s: %d %s", name, w.Code, w.Body)
		}
		return id
	}
	pic := scenery(1000, 800, 21)
	up("IMG_1.JPG", "image/jpeg", withEXIF(t, encodeJPEG(t, pic, 92), false))
	up("IMG_2.JPG", "image/jpeg", withEXIF(t, encodeJPEG(t, pic, 70), false))
	chat := up("IMG_3.PNG", "image/png", encodePNG(t, textPage(1080, 2340, color.RGBA{255, 255, 255, 255}, 0)))

	w := photoRequest(h, "GET", "/api/v1/photos/sorted", phone, nil)
	if w.Code != http.StatusOK {
		t.Fatalf("sorted: %d %s", w.Code, w.Body)
	}
	var out struct {
		Counts   map[string]int
		Unsorted int
		Similar  []struct {
			IDs  []string
			Keep string
		}
	}
	_ = json.Unmarshal(w.Body.Bytes(), &out)
	if out.Counts["photo"] != 2 || out.Counts["screenshot"] != 1 || out.Counts["screenshot_text"] != 1 || out.Unsorted != 0 || len(out.Similar) != 1 || len(out.Similar[0].IDs) != 2 {
		t.Fatalf("sorted: %s", w.Body)
	}
	w = photoRequest(h, "GET", "/api/v1/photos?kind=screenshot", phone, nil)
	var list struct{ Photos []photoRow }
	_ = json.Unmarshal(w.Body.Bytes(), &list)
	if len(list.Photos) != 1 || list.Photos[0].ID != chat || !list.Photos[0].Keep {
		t.Fatalf("screenshots: %s", w.Body)
	}
	w = photoRequest(h, "GET", "/api/v1/photos", phone, nil)
	_ = json.Unmarshal(w.Body.Bytes(), &list)
	similar := 0
	for _, p := range list.Photos {
		if p.Similar != "" {
			similar++
		}
	}
	if similar != 2 {
		t.Fatalf("similar marks: %s", w.Body)
	}
	if w := photoRequest(h, "GET", "/api/v1/photos?kind=selfie", phone, nil); w.Code != http.StatusBadRequest {
		t.Fatalf("unknown kind: %d", w.Code)
	}

	// Photos kept before sorting existed are sorted in the background on the next look.
	s.photos.mu.Lock()
	for p, idx := range s.photos.index {
		for id, m := range idx {
			m.Kind, m.Sort = "", 0
			idx[id] = m
		}
		_ = s.savePhotoIndex(p, idx)
	}
	s.photos.mu.Unlock()
	photoRequest(h, "GET", "/api/v1/photos", phone, nil)
	deadline := time.Now().Add(5 * time.Second)
	for {
		w = photoRequest(h, "GET", "/api/v1/photos/sorted", phone, nil)
		_ = json.Unmarshal(w.Body.Bytes(), &out)
		if out.Unsorted == 0 && out.Counts["screenshot"] == 1 {
			break
		}
		if time.Now().After(deadline) {
			t.Fatalf("not sorted again: %s", w.Body)
		}
		time.Sleep(50 * time.Millisecond)
	}
}
