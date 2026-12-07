package library

import (
	"bytes"
	"context"
	"errors"
	"image"
	"image/draw"
	"image/jpeg"
	_ "image/png" // register PNG decoding
	"os"
	"path/filepath"
	"strconv"
	"strings"

	"github.com/dhowden/tag"
)

// CoverSizes are the sizes apps may ask for (longest side in pixels).
// 0 means the original picture.
var CoverSizes = map[int]bool{0: true, 128: true, 256: true, 512: true, 1024: true}

var ErrNoCover = errors.New("library: no cover")

// Cover returns a JPEG (or the original bytes when size is 0) for an album,
// cached on disk per size. The cache file name carries the picture's
// modification time, so a replaced cover.jpg or retagged file shows up.
// Requests for the same cover at the same time share one resize.
func (l *Library) Cover(al *Album, size int) ([]byte, string, error) {
	if !al.cover.ok() {
		return nil, "", ErrNoCover
	}
	if size == 0 {
		return readCover(al.cover)
	}
	key := l.coverCachePath(al, size)
	if key == "" {
		key = al.ID + "-" + strconv.Itoa(size)
	} else if b, err := os.ReadFile(key); err == nil {
		return b, "image/jpeg", nil
	}

	l.coverMu.Lock()
	if c := l.coverCalls[key]; c != nil {
		l.coverMu.Unlock()
		<-c.done
		return c.img, "image/jpeg", c.err
	}
	if l.coverCalls == nil {
		l.coverCalls = map[string]*coverCall{}
	}
	c := &coverCall{done: make(chan struct{})}
	l.coverCalls[key] = c
	l.coverMu.Unlock()

	c.img, c.err = l.resizeCover(al, size)
	close(c.done)
	l.coverMu.Lock()
	delete(l.coverCalls, key)
	l.coverMu.Unlock()
	return c.img, "image/jpeg", c.err
}

type coverCall struct {
	done chan struct{}
	img  []byte
	err  error
}

// coverCachePath is where a resized cover is kept ("" = no cache).
func (l *Library) coverCachePath(al *Album, size int) string {
	if l.coverDir == "" {
		return ""
	}
	src := al.cover.embeddedIn
	if src == "" {
		src = al.cover.file
	}
	var stamp int64
	if info, err := os.Stat(src); err == nil {
		stamp = info.ModTime().Unix()
	}
	return filepath.Join(l.coverDir, al.ID+"-"+strconv.Itoa(size)+"-"+strconv.FormatInt(stamp, 36)+".jpg")
}

func (l *Library) resizeCover(al *Album, size int) ([]byte, error) {
	raw, _, err := readCover(al.cover)
	if err != nil {
		return nil, err
	}
	img, _, err := image.Decode(bytes.NewReader(raw))
	if err != nil {
		return nil, err
	}
	var out bytes.Buffer
	if err := jpeg.Encode(&out, downscale(img, size), &jpeg.Options{Quality: 85}); err != nil {
		return nil, err
	}
	if path := l.coverCachePath(al, size); path != "" && os.MkdirAll(l.coverDir, 0o700) == nil {
		tmp := path + ".tmp"
		if os.WriteFile(tmp, out.Bytes(), 0o600) == nil {
			os.Rename(tmp, path)
		}
	}
	return out.Bytes(), nil
}

// WarmCoverSize is the size apps get when they do not ask for one.
const WarmCoverSize = 512

// warmCovers resizes covers that are not cached yet, one at a time, so an
// app's album grid loads from the cache instead of waiting for resizes. It
// also deletes cached covers of albums that are gone or changed.
func (l *Library) warmCovers(ctx context.Context, ix *Index) {
	if l.coverDir == "" {
		return
	}
	keep := map[string]bool{}
	for _, al := range ix.albumList {
		if ctx.Err() != nil {
			return
		}
		if !al.cover.ok() {
			continue
		}
		path := l.coverCachePath(al, WarmCoverSize)
		keep[filepath.Base(path)] = true
		if _, err := os.Stat(path); err != nil {
			l.Cover(al, WarmCoverSize)
		}
	}
	if l.Index() != ix { // a newer scan finished meanwhile; let it clean up
		return
	}
	entries, err := os.ReadDir(l.coverDir)
	if err != nil {
		return
	}
	for _, e := range entries {
		name := e.Name()
		id, _, _ := strings.Cut(name, "-")
		al := ix.albums[id]
		if keep[name] {
			continue
		}
		// Other sizes of a current album stay unless their picture changed.
		if al != nil && al.cover.ok() {
			if _, rest, ok := strings.Cut(name, "-"); ok {
				if sz, _, ok := strings.Cut(rest, "-"); ok {
					if n, err := strconv.Atoi(sz); err == nil && filepath.Base(l.coverCachePath(al, n)) == name {
						continue
					}
				}
			}
		}
		os.Remove(filepath.Join(l.coverDir, name))
	}
}

// readCover prefers the embedded picture, then the cover file.
func readCover(c coverSource) ([]byte, string, error) {
	if c.embeddedIn != "" {
		if f, err := os.Open(c.embeddedIn); err == nil {
			m, err := tag.ReadFrom(f)
			f.Close()
			if err == nil && m.Picture() != nil && len(m.Picture().Data) > 0 {
				p := m.Picture()
				mime := p.MIMEType
				if mime == "" {
					mime = "image/jpeg"
				}
				return p.Data, mime, nil
			}
		}
	}
	if c.file != "" {
		b, err := os.ReadFile(c.file)
		if err != nil {
			return nil, "", err
		}
		mime := "image/jpeg"
		if filepath.Ext(c.file) == ".png" {
			mime = "image/png"
		}
		return b, mime, nil
	}
	return nil, "", ErrNoCover
}

// downscale shrinks img so its longest side is max, averaging the source
// pixels under each target pixel. Images already small enough are returned
// as is. It works on raw RGBA bytes: going through img.At per pixel is about
// ten times slower for a typical 1500 px JPEG.
func downscale(img image.Image, max int) image.Image {
	b := img.Bounds()
	w, h := b.Dx(), b.Dy()
	if w <= max && h <= max {
		return img
	}
	nw, nh := max, h*max/w
	if h > w {
		nw, nh = w*max/h, max
	}
	nw, nh = maxInt(nw, 1), maxInt(nh, 1)

	src, ok := img.(*image.RGBA)
	if !ok {
		src = image.NewRGBA(image.Rect(0, 0, w, h))
		draw.Draw(src, src.Rect, img, b.Min, draw.Src) // fast path for JPEG's YCbCr
	}
	dst := image.NewRGBA(image.Rect(0, 0, nw, nh))
	for y := 0; y < nh; y++ {
		y0, y1 := y*h/nh, maxInt((y+1)*h/nh, y*h/nh+1)
		for x := 0; x < nw; x++ {
			x0, x1 := x*w/nw, maxInt((x+1)*w/nw, x*w/nw+1)
			var r, g, bl, a, n uint32
			for sy := y0; sy < y1; sy++ {
				row := src.Pix[sy*src.Stride:] // x, y are relative to src.Rect.Min
				for sx := x0; sx < x1; sx++ {
					p := row[sx*4:]
					r, g, bl, a, n = r+uint32(p[0]), g+uint32(p[1]), bl+uint32(p[2]), a+uint32(p[3]), n+1
				}
			}
			d := dst.Pix[y*dst.Stride+x*4:]
			d[0], d[1], d[2], d[3] = uint8(r/n), uint8(g/n), uint8(bl/n), uint8(a/n)
		}
	}
	return dst
}

func maxInt(a, b int) int {
	if a > b {
		return a
	}
	return b
}
