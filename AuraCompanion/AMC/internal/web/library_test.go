package web

import (
	"bytes"
	"context"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"image"
	"image/color"
	"image/png"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/library"
)

// tinyFlac is a FLAC header with tags and an optional PNG cover (no audio).
func tinyFlac(tags map[string]string, cover []byte, seconds int) []byte {
	var b bytes.Buffer
	b.WriteString("fLaC")
	block := func(typ byte, last bool, data []byte) {
		if last {
			typ |= 0x80
		}
		b.WriteByte(typ)
		b.Write([]byte{byte(len(data) >> 16), byte(len(data) >> 8), byte(len(data))})
		b.Write(data)
	}
	si := make([]byte, 34)
	binary.BigEndian.PutUint64(si[10:], uint64(44100)<<44|uint64(1)<<41|uint64(15)<<36|uint64(44100*seconds))
	block(0, false, si)
	var vc bytes.Buffer
	le := func(n int) { binary.Write(&vc, binary.LittleEndian, uint32(n)) }
	le(0)
	le(len(tags))
	for k, v := range tags {
		le(len(k) + 1 + len(v))
		vc.WriteString(k + "=" + v)
	}
	block(4, cover == nil, vc.Bytes())
	if cover != nil {
		var p bytes.Buffer
		be := func(n int) { binary.Write(&p, binary.BigEndian, uint32(n)) }
		be(3)
		be(9)
		p.WriteString("image/png")
		for i := 0; i < 5; i++ {
			be(0)
		}
		be(len(cover))
		p.Write(cover)
		block(6, true, p.Bytes())
	}
	return b.Bytes()
}

// pairDevice pairs a phone through the API and returns its token.
func (h *harness) pairDevice(id string) string {
	h.t.Helper()
	_, out := h.do("POST", "/api/devices/code", map[string]string{})
	code := out["code"].(map[string]any)["code"].(string)
	_, out = h.app("POST", "/api/link/claim", "", map[string]string{"code": code, "device_id": id, "name": id, "type": "PHONE"})
	return out["token"].(string)
}

func newLibraryHarness(t *testing.T) (*harness, string) {
	h := newHarness(t)
	h.setupAdmin()
	h.srv.Link().EnsureIdentity()

	music := t.TempDir()
	img := image.NewRGBA(image.Rect(0, 0, 600, 600))
	for i := range img.Pix {
		img.Pix[i] = 0x80
	}
	img.Set(0, 0, color.Black)
	var cover bytes.Buffer
	png.Encode(&cover, img)
	for i, title := range []string{"Donda Chant", "Hurricane", "Moon"} {
		p := filepath.Join(music, "Kanye West", "Donda", fmt.Sprintf("%02d %s.flac", i+1, title))
		os.MkdirAll(filepath.Dir(p), 0o755)
		os.WriteFile(p, tinyFlac(map[string]string{
			"TITLE": title, "ARTIST": "Kanye West", "ALBUMARTIST": "Kanye West", "ALBUM": "Donda", "DATE": "2021", "TRACKNUMBER": fmt.Sprint(i + 1),
		}, cover.Bytes(), 60*(i+1)), 0o644)
	}
	p := filepath.Join(music, "Björk", "Homogenic", "01 Jóga.flac")
	os.MkdirAll(filepath.Dir(p), 0o755)
	os.WriteFile(p, tinyFlac(map[string]string{"TITLE": "Jóga", "ARTIST": "Björk", "ALBUM": "Homogenic"}, nil, 300), 0o644)

	h.srv.store.Update(func(c *config.Config) error { c.MusicDir = music; return nil })
	h.srv.Library = library.New(func() []string { return []string{h.srv.store.Get().MusicDir} }, t.TempDir())
	if err := h.srv.Library.Scan(context.Background()); err != nil {
		t.Fatal(err)
	}
	return h, music
}

func (h *harness) raw(method, path, token string, header map[string]string) *http.Response {
	h.t.Helper()
	req, _ := http.NewRequest(method, h.ts.URL+path, nil)
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	for k, v := range header {
		req.Header.Set(k, v)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		h.t.Fatal(err)
	}
	return resp
}

func TestLibraryAPI(t *testing.T) {
	h, _ := newLibraryHarness(t)
	tok := h.pairDevice("phone-1")

	if code, _ := h.app("GET", "/api/library/albums", "", nil); code != 401 {
		t.Fatalf("no token: %d", code)
	}

	_, st := h.app("GET", "/api/library", tok, nil)
	if st["tracks"] != 4.0 || st["albums"] != 2.0 || st["artists"] != 2.0 || st["version"] == "" {
		t.Fatalf("stats %v", st)
	}

	_, arts := h.app("GET", "/api/library/artists", tok, nil)
	items := arts["items"].([]any)
	if arts["total"] != 2.0 || items[0].(map[string]any)["name"] != "Björk" {
		t.Fatalf("artists %v", arts)
	}
	kanye := items[1].(map[string]any)
	if kanye["image_url"] == nil || kanye["album_count"] != 1.0 {
		t.Fatalf("kanye %v", kanye)
	}

	_, al := h.app("GET", "/api/library/albums?limit=1&offset=1", tok, nil)
	if al["total"] != 2.0 || len(al["items"].([]any)) != 1 || al["limit"] != 1.0 {
		t.Fatalf("paged albums %v", al)
	}
	if code, _ := h.app("GET", "/api/library/albums?sort=bogus", tok, nil); code != 400 {
		t.Fatalf("bad sort: %d", code)
	}

	_, artist := h.app("GET", "/api/library/artists/"+kanye["id"].(string), tok, nil)
	donda := artist["albums"].([]any)[0].(map[string]any)
	if donda["title"] != "Donda" || donda["year"] != 2021.0 || donda["track_count"] != 3.0 || donda["duration_ms"] != 360000.0 {
		t.Fatalf("donda %v", donda)
	}

	_, album := h.app("GET", "/api/library/albums/"+donda["id"].(string), tok, nil)
	tracks := album["tracks"].([]any)
	first := tracks[0].(map[string]any)
	if len(tracks) != 3 || first["title"] != "Donda Chant" || first["track_no"] != 1.0 || first["format"] != "flac" {
		t.Fatalf("album tracks %v", tracks)
	}
	if b, _ := json.Marshal(album); strings.Contains(string(b), "Kanye West/Donda") || strings.Contains(string(b), `"path"`) {
		t.Fatal("file path leaked")
	}

	_, search := h.app("GET", "/api/library/search?q=bjork", tok, nil)
	if len(search["artists"].([]any)) != 1 || len(search["tracks"].([]any)) != 1 {
		t.Fatalf("search %v", search)
	}
	if code, _ := h.app("GET", "/api/library/search", tok, nil); code != 400 {
		t.Fatalf("empty search: %d", code)
	}
	if code, _ := h.app("GET", "/api/library/albums/nope", tok, nil); code != 404 {
		t.Fatalf("unknown album: %d", code)
	}

	// Streaming with the signed URL (no header), including a Range request.
	streamURL := first["stream_url"].(string)
	resp := h.raw("GET", streamURL, "", map[string]string{"Range": "bytes=0-3"})
	body, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if resp.StatusCode != 206 || string(body) != "fLaC" || resp.Header.Get("Content-Type") != "audio/flac" {
		t.Fatalf("range stream: %d %q %s", resp.StatusCode, body, resp.Header.Get("Content-Type"))
	}
	// And with the token instead.
	u, _ := url.Parse(streamURL)
	if resp := h.raw("GET", u.Path, tok, nil); resp.StatusCode != 200 {
		t.Fatalf("token stream: %d", resp.StatusCode)
	}
	// A tampered signature or another track's signature fails.
	q := u.Query()
	q.Set("s", "x"+q.Get("s")[1:])
	if resp := h.raw("GET", u.Path+"?"+q.Encode(), "", nil); resp.StatusCode != 401 {
		t.Fatalf("tampered sig: %d", resp.StatusCode)
	}
	other := tracks[1].(map[string]any)["id"].(string)
	if resp := h.raw("GET", "/api/library/stream/"+other+"?"+u.RawQuery, "", nil); resp.StatusCode != 401 {
		t.Fatalf("sig reused for other track: %d", resp.StatusCode)
	}

	// Cover, resized.
	coverURL := donda["cover_url"].(string)
	resp = h.raw("GET", coverURL+"&size=128", "", nil)
	img, _, err := image.DecodeConfig(resp.Body)
	resp.Body.Close()
	if resp.StatusCode != 200 || err != nil || img.Width != 128 {
		t.Fatalf("cover: %d %v %+v", resp.StatusCode, err, img)
	}
	if resp := h.raw("GET", coverURL+"&size=99", "", nil); resp.StatusCode != 400 {
		t.Fatalf("bad size: %d", resp.StatusCode)
	}

	// ETag: same response gives 304.
	resp = h.raw("GET", "/api/library/albums", tok, nil)
	etag := resp.Header.Get("ETag")
	resp.Body.Close()
	if resp := h.raw("GET", "/api/library/albums", tok, map[string]string{"If-None-Match": etag}); etag == "" || resp.StatusCode != 304 {
		t.Fatalf("etag %q: %d", etag, resp.StatusCode)
	}

	// Removing the device revokes its signed URLs.
	h.do("POST", "/api/devices/phone-1/remove", map[string]string{})
	if resp := h.raw("GET", streamURL, "", nil); resp.StatusCode != 401 {
		t.Fatalf("revoked device signed url: %d", resp.StatusCode)
	}
}

func TestStreamRefusesFilesOutsideLibrary(t *testing.T) {
	h, music := newLibraryHarness(t)
	tok := h.pairDevice("phone-1")
	_, tr := h.app("GET", "/api/library/tracks?limit=1", tok, nil)
	id := tr["items"].([]any)[0].(map[string]any)["id"].(string)

	// The admin points the library elsewhere: old tracks may no longer be streamed.
	h.srv.store.Update(func(c *config.Config) error { c.MusicDir = t.TempDir(); return nil })
	if resp := h.raw("GET", "/api/library/stream/"+id, tok, nil); resp.StatusCode != 404 {
		t.Fatalf("stream outside library: %d", resp.StatusCode)
	}
	_ = music
}

func TestAdminLibraryStatus(t *testing.T) {
	h, music := newLibraryHarness(t)
	_, st := h.do("GET", "/api/admin/library", nil)
	if st["tracks"] != 4.0 || st["dirs"].([]any)[0] != music {
		t.Fatalf("status %v", st)
	}
	if code, _ := h.do("POST", "/api/admin/library/scan", map[string]string{}); code != 200 {
		t.Fatalf("scan: %d", code)
	}
	if code, _ := h.app("GET", "/api/admin/library", "amc_x", nil); code != 401 {
		t.Fatalf("device on admin endpoint: %d", code)
	}
}

func TestDeviceDiscoveryAndUnavailableDownload(t *testing.T) {
	h, _ := newLibraryHarness(t)
	tok := h.pairDevice("tv-1")
	mb := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		io.WriteString(w, `{"release-groups":[{"id":"rg-1","title":"Dangerous","first-release-date":"2025-01-02","primary-type":"Album","artist-credit":[{"name":"Sleep Token","joinphrase":""}]}]}`)
	}))
	defer mb.Close()
	h.srv.MusicBrainzURL = mb.URL
	h.srv.store.Update(func(c *config.Config) error { c.Metadata.MusicBrainz = true; return nil })

	if code, _ := h.app("GET", "/api/music/discover?q=dangerous", "", nil); code != 401 {
		t.Fatalf("discover without token: %d", code)
	}
	code, out := h.app("GET", "/api/music/discover?q=dangerous", tok, nil)
	if code != 200 || len(out["albums"].([]any)) != 1 || out["albums"].([]any)[0].(map[string]any)["title"] != "Dangerous" {
		t.Fatalf("discover: %d %v", code, out)
	}

	code, out = h.app("POST", "/api/music/downloads", tok, map[string]string{"release_id": "rg-1"})
	if code != 409 || out["status"] != "unavailable" {
		t.Fatalf("unavailable download: %d %v", code, out)
	}
	if code, out = h.app("GET", "/api/music/downloads", tok, nil); code != 200 || len(out["items"].([]any)) != 0 {
		t.Fatalf("downloads: %d %v", code, out)
	}
}

// The library page in the browser reads the library with the admin login,
// and its <img>/<audio> tags fetch covers and audio with the same cookie.
func TestLibraryPageAsAdmin(t *testing.T) {
	h, _ := newLibraryHarness(t) // logged in as admin

	resp, err := h.client.Get(h.ts.URL + "/library")
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if resp.StatusCode != 200 || !strings.Contains(string(body), "AuraMusic") || resp.Header.Get("Content-Security-Policy") == "" {
		t.Fatalf("library page: %d %s", resp.StatusCode, resp.Header)
	}

	code, out := h.do("GET", "/api/library/albums?sort=recent", nil)
	items, _ := out["items"].([]any)
	if code != 200 || len(items) != 2 {
		t.Fatalf("albums as admin: %d %v", code, out)
	}
	var withCover map[string]any
	for _, it := range items {
		if a := it.(map[string]any); a["has_cover"] == true {
			withCover = a
		}
	}
	if withCover == nil {
		t.Fatal("no album with a cover")
	}
	code, album := h.do("GET", "/api/library/albums/"+withCover["id"].(string), nil)
	tracks, _ := album["tracks"].([]any)
	if code != 200 || len(tracks) == 0 {
		t.Fatalf("album as admin: %d %v", code, album)
	}
	// Cover and audio with the cookie alone (no signature check needed).
	for _, path := range []string{
		"/api/library/cover/" + withCover["id"].(string) + "?size=256",
		"/api/library/stream/" + tracks[0].(map[string]any)["id"].(string),
	} {
		resp, err := h.client.Get(h.ts.URL + path)
		if err != nil {
			t.Fatal(err)
		}
		resp.Body.Close()
		if resp.StatusCode != 200 {
			t.Fatalf("%s as admin: %d", path, resp.StatusCode)
		}
	}

	// Without the login nothing is readable.
	for _, path := range []string{"/api/library/albums", "/api/library/cover/" + withCover["id"].(string)} {
		resp, err := http.Get(h.ts.URL + path)
		if err != nil {
			t.Fatal(err)
		}
		resp.Body.Close()
		if resp.StatusCode != 401 {
			t.Fatalf("%s without login: %d", path, resp.StatusCode)
		}
	}
}
