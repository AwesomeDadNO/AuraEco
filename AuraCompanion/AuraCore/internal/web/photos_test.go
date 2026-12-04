package web

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"image"
	"image/color"
	"image/jpeg"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/guard"
)

func testJPEG(t *testing.T, w, h int) []byte {
	t.Helper()
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			img.Set(x, y, color.RGBA{uint8(x), uint8(y), 200, 255})
		}
	}
	var b bytes.Buffer
	if err := jpeg.Encode(&b, img, nil); err != nil {
		t.Fatal(err)
	}
	return b.Bytes()
}

func photoRequest(h http.Handler, method, path, token string, body []byte, headers ...string) *httptest.ResponseRecorder {
	r := httptest.NewRequest(method, path, bytes.NewReader(body))
	r.RemoteAddr, r.Host = "192.168.1.20:5000", "192.168.1.2:8989"
	if token != "" {
		r.Header.Set("Authorization", "Bearer "+token)
	}
	for i := 0; i+1 < len(headers); i += 2 {
		r.Header.Set(headers[i], headers[i+1])
	}
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	return w
}

func TestPhotoBackup(t *testing.T) {
	s, h, tv, phone := connectServer(t)
	g, err := guard.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	s.guard = g
	photo := testJPEG(t, 800, 600)
	sum := sha256.Sum256(photo)
	id := hex.EncodeToString(sum[:])

	if w := photoRequest(h, "POST", "/api/v1/photos", "", photo, "Content-Type", "image/jpeg", "X-Aura-Photo-Id", id); w.Code != http.StatusUnauthorized {
		t.Fatalf("upload without pairing: %d", w.Code)
	}
	if w := photoRequest(h, "POST", "/api/v1/photos", phone, photo, "Content-Type", "application/zip", "X-Aura-Photo-Id", id); w.Code != http.StatusUnsupportedMediaType {
		t.Fatalf("a zip file: %d", w.Code)
	}
	if w := photoRequest(h, "POST", "/api/v1/photos", phone, photo, "Content-Type", "image/jpeg", "X-Aura-Photo-Id", strings.Repeat("0", 64)); w.Code != http.StatusBadRequest {
		t.Fatalf("wrong id: %d", w.Code)
	}
	w := photoRequest(h, "POST", "/api/v1/photos", phone, photo, "Content-Type", "image/jpeg", "X-Aura-Photo-Id", id,
		"X-Aura-Taken-At", "1700000000000", "X-Aura-Name", "../IMG_0001.jpg")
	if w.Code != http.StatusCreated {
		t.Fatalf("upload: %d %s", w.Code, w.Body)
	}
	var meta photoMeta
	_ = json.Unmarshal(w.Body.Bytes(), &meta)
	if meta.ID != id || !meta.Thumb || meta.Name != "IMG_0001.jpg" || meta.TakenAt != 1700000000000 {
		t.Fatalf("meta: %+v", meta)
	}
	if w := photoRequest(h, "POST", "/api/v1/photos", phone, photo, "Content-Type", "image/jpeg", "X-Aura-Photo-Id", id); w.Code != http.StatusOK ||
		!strings.Contains(w.Body.String(), `"existing":true`) {
		t.Fatalf("second upload: %d %s", w.Code, w.Body)
	}

	// On disk it is encrypted: neither the photo nor its name can be read there.
	dir := s.photosDir("p_admin")
	raw, err := os.ReadFile(filepath.Join(dir, id))
	if err != nil || bytes.Contains(raw, photo[:64]) {
		t.Fatalf("stored file is not encrypted (%v)", err)
	}
	if idx, _ := os.ReadFile(filepath.Join(dir, "index")); bytes.Contains(idx, []byte("IMG_0001")) {
		t.Fatal("the index is not encrypted")
	}

	// The TV, in the same profile, lists and shows it.
	s.photos.index = nil // read back from disk
	listW := photoRequest(h, "GET", "/api/v1/photos", tv, nil)
	if listW.Code != http.StatusOK || !strings.Contains(listW.Body.String(), id) {
		t.Fatalf("GET /api/v1/photos: %d %s", listW.Code, listW.Body.String())
	}
	if w := photoRequest(h, "GET", "/api/v1/photos/"+id, tv, nil); w.Code != http.StatusOK || !bytes.Equal(w.Body.Bytes(), photo) {
		t.Fatalf("photo: %d", w.Code)
	}
	w = photoRequest(h, "GET", "/api/v1/photos/"+id+"/thumb", tv, nil)
	cfg, err := jpeg.DecodeConfig(bytes.NewReader(w.Body.Bytes()))
	if w.Code != http.StatusOK || err != nil || cfg.Width != thumbEdge || cfg.Height != 270 {
		t.Fatalf("thumb: %d %v %+v", w.Code, err, cfg)
	}
	if w := photoRequest(h, "GET", "/api/v1/photos/"+id, tv, nil, "Range", "bytes=0-9"); w.Code != http.StatusPartialContent || w.Body.Len() != 10 {
		t.Fatalf("range: %d %d", w.Code, w.Body.Len())
	}

	// A HEIC photo gets the phone's own thumbnail.
	heic := []byte("....ftypheic not really, but the bytes are what count")
	hsum := sha256.Sum256(heic)
	hid := hex.EncodeToString(hsum[:16])
	if w := photoRequest(h, "POST", "/api/v1/photos", phone, heic, "Content-Type", "image/heic", "X-Aura-Photo-Id", hid); w.Code != http.StatusCreated ||
		strings.Contains(w.Body.String(), `"thumb":true`) {
		t.Fatalf("heic: %d %s", w.Code, w.Body)
	}
	if w := photoRequest(h, "PUT", "/api/v1/photos/"+hid+"/thumb", phone, testJPEG(t, 100, 80)); w.Code != http.StatusOK {
		t.Fatalf("phone thumb: %d %s", w.Code, w.Body)
	}

	// The thumbnail starts an asynchronous re-sort. Let it finish writing before TempDir cleanup.
	deadline := time.Now().Add(2 * time.Second)
	for {
		s.photos.mu.Lock()
		sorted := s.photoIndex("p_admin")[hid].Hash != ""
		s.photos.mu.Unlock()
		if sorted {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("the HEIC thumbnail was not sorted")
		}
		time.Sleep(10 * time.Millisecond)
	}

	// The list carries signed links that work without the token (the TV's player and image loader use them).
	var listed struct {
		Photos []photoRow `json:"photos"`
	}
	_ = json.Unmarshal(listW.Body.Bytes(), &listed)
	if len(listed.Photos) == 0 || listed.Photos[0].URL == "" || listed.Photos[0].ThumbURL == "" {
		t.Fatalf("signed links: %+v", listed)
	}
	if w := photoRequest(h, "GET", listed.Photos[0].URL, "", nil); w.Code != http.StatusOK || !bytes.Equal(w.Body.Bytes(), photo) {
		t.Fatalf("signed photo link: %d", w.Code)
	}
	if w := photoRequest(h, "GET", strings.Replace(listed.Photos[0].URL, "/p_admin/", "/p_other/", 1), "", nil); w.Code != http.StatusUnauthorized {
		t.Fatalf("link moved to another profile: %d", w.Code)
	}

	if w := photoRequest(h, "DELETE", "/api/v1/photos/"+id, phone, nil); w.Code != http.StatusOK {
		t.Fatalf("DELETE /api/v1/photos/%s: %d %s", id, w.Code, w.Body.String())
	}
	if w := photoRequest(h, "GET", "/api/v1/photos/"+id, tv, nil); w.Code != http.StatusNotFound {
		t.Fatalf("removed photo: %d", w.Code)
	}
	if _, err := os.Stat(filepath.Join(dir, id)); !os.IsNotExist(err) {
		t.Fatal("removed photo is still on disk")
	}
}

func TestConnectDevicesList(t *testing.T) {
	_, h, _, phone := connectServer(t)
	w := photoRequest(h, "GET", "/api/v1/link/devices", phone, nil)
	got := w.Body.String()
	if w.Code != http.StatusOK || !strings.Contains(got, `"tv-1"`) || strings.Contains(got, `"phone-1"`) || !strings.Contains(got, `"port":47131`) {
		t.Fatalf("GET /api/v1/link/devices: %d %s", w.Code, got)
	}
}
