// mkicon draws the AMC app icon: orange equalizer bars on a dark rounded
// square, the AuraOS colours. It writes a PNG (for the macOS .app, via
// iconutil) and an .ico (Windows). Used by scripts/release.sh.
//
//	go run ./scripts/mkicon -png icon.png -ico icon.ico
package main

import (
	"bytes"
	"encoding/binary"
	"flag"
	"image"
	"image/color"
	"image/png"
	"log"
	"math"
	"os"
)

var (
	night  = color.RGBA{0x08, 0x0E, 0x12, 0xFF}
	orange = color.RGBA{0xFF, 0x82, 0x2B, 0xFF}
	amber  = color.RGBA{0xFF, 0xB3, 0x43, 0xFF}
)

func main() {
	pngPath := flag.String("png", "", "write a 1024 px PNG here")
	icoPath := flag.String("ico", "", "write a Windows .ico here")
	flag.Parse()
	if *pngPath != "" {
		write(*pngPath, encode(draw(1024)))
	}
	if *icoPath != "" {
		write(*icoPath, ico(encode(draw(256))))
	}
}

func draw(size int) *image.RGBA {
	img := image.NewRGBA(image.Rect(0, 0, size, size))
	s := float64(size)
	margin, radius := s*0.08, s*0.2
	// Rounded square, slightly lighter at the top.
	for y := 0; y < size; y++ {
		for x := 0; x < size; x++ {
			a := cover(float64(x)+.5, float64(y)+.5, margin, margin, s-margin, s-margin, radius)
			if a <= 0 {
				continue
			}
			t := float64(y) / s
			c := mix(color.RGBA{0x1A, 0x26, 0x2D, 0xFF}, night, t)
			img.SetRGBA(x, y, blend(img.RGBAAt(x, y), c, a))
		}
	}
	// Five equalizer bars, orange to amber.
	heights := []float64{0.30, 0.52, 0.70, 0.46, 0.60}
	barW, gap := s*0.085, s*0.045
	total := float64(len(heights))*barW + float64(len(heights)-1)*gap
	x0, base := (s-total)/2, s*0.76
	for i, h := range heights {
		left := x0 + float64(i)*(barW+gap)
		top := base - h*s*0.62
		c := mix(orange, amber, float64(i)/float64(len(heights)-1))
		for y := int(top) - 1; y <= int(base)+1; y++ {
			for x := int(left) - 1; x <= int(left+barW)+1; x++ {
				if a := cover(float64(x)+.5, float64(y)+.5, left, top, left+barW, base, barW/2); a > 0 {
					img.SetRGBA(x, y, blend(img.RGBAAt(x, y), c, a))
				}
			}
		}
	}
	return img
}

// cover is how much of the pixel at (px, py) lies inside a rounded rectangle
// (a cheap one-pixel anti-alias).
func cover(px, py, x0, y0, x1, y1, r float64) float64 {
	cx := math.Max(x0+r, math.Min(px, x1-r))
	cy := math.Max(y0+r, math.Min(py, y1-r))
	d := math.Hypot(px-cx, py-cy) - r
	if px < x0-1 || px > x1+1 || py < y0-1 || py > y1+1 {
		return 0
	}
	return math.Max(0, math.Min(1, .5-d))
}

func mix(a, b color.RGBA, t float64) color.RGBA {
	f := func(x, y uint8) uint8 { return uint8(float64(x)*(1-t) + float64(y)*t) }
	return color.RGBA{f(a.R, b.R), f(a.G, b.G), f(a.B, b.B), 0xFF}
}

func blend(dst, src color.RGBA, a float64) color.RGBA {
	f := func(d, s uint8) uint8 { return uint8(float64(d)*(1-a) + float64(s)*a) }
	return color.RGBA{f(dst.R, src.R), f(dst.G, src.G), f(dst.B, src.B), uint8(math.Max(float64(dst.A), a*255))}
}

func encode(img image.Image) []byte {
	var b bytes.Buffer
	if err := png.Encode(&b, img); err != nil {
		log.Fatal(err)
	}
	return b.Bytes()
}

// ico wraps one 256 px PNG in an .ico container (supported since Windows Vista).
func ico(pngData []byte) []byte {
	var b bytes.Buffer
	binary.Write(&b, binary.LittleEndian, []uint16{0, 1, 1})                      // reserved, type icon, 1 image
	b.Write([]byte{0, 0, 0, 0})                                                   // 256x256, no palette, reserved
	binary.Write(&b, binary.LittleEndian, []uint16{1, 32})                        // planes, bits per pixel
	binary.Write(&b, binary.LittleEndian, []uint32{uint32(len(pngData)), 6 + 16}) // size, offset
	b.Write(pngData)
	return b.Bytes()
}

func write(path string, data []byte) {
	if err := os.WriteFile(path, data, 0o644); err != nil {
		log.Fatal(err)
	}
}
