package library

import (
	"bytes"
	"encoding/binary"
	"io"
	"os"
)

// probeDuration reads the length of an audio file in milliseconds from its
// headers, without decoding audio. 0 means unknown.
func probeDuration(f *os.File, format string, size int64) int64 {
	defer f.Seek(0, io.SeekStart)
	f.Seek(0, io.SeekStart)
	switch format {
	case "flac":
		return flacDuration(f)
	case "m4a":
		return mp4Duration(f, size)
	case "mp3":
		return mp3Duration(f, size)
	case "ogg", "opus":
		return oggDuration(f, size)
	case "wav":
		return wavDuration(f)
	}
	return 0
}

// skipID3v2 returns the offset after a leading ID3v2 tag (0 if none).
func skipID3v2(r io.ReadSeeker) int64 {
	h := make([]byte, 10)
	r.Seek(0, io.SeekStart)
	if _, err := io.ReadFull(r, h); err != nil || string(h[:3]) != "ID3" {
		return 0
	}
	size := int64(h[6]&0x7f)<<21 | int64(h[7]&0x7f)<<14 | int64(h[8]&0x7f)<<7 | int64(h[9]&0x7f)
	off := 10 + size
	if h[5]&0x10 != 0 { // footer present
		off += 10
	}
	return off
}

func flacDuration(f *os.File) int64 {
	start := skipID3v2(f)
	f.Seek(start, io.SeekStart)
	b := make([]byte, 4+4+34)
	if _, err := io.ReadFull(f, b); err != nil || string(b[:4]) != "fLaC" || b[4]&0x7f != 0 {
		return 0
	}
	si := b[8:]
	rate := uint64(si[10])<<12 | uint64(si[11])<<4 | uint64(si[12])>>4
	total := uint64(si[13]&0x0f)<<32 | uint64(si[14])<<24 | uint64(si[15])<<16 | uint64(si[16])<<8 | uint64(si[17])
	if rate == 0 {
		return 0
	}
	return int64(total * 1000 / rate)
}

// mp4Duration reads moov/mvhd.
func mp4Duration(f *os.File, size int64) int64 {
	var find func(start, end int64, path []string) (int64, int64, bool)
	find = func(start, end int64, path []string) (int64, int64, bool) {
		pos := start
		for i := 0; pos+8 <= end && i < 1000; i++ {
			h := make([]byte, 16)
			f.Seek(pos, io.SeekStart)
			if _, err := io.ReadFull(f, h[:8]); err != nil {
				return 0, 0, false
			}
			n := int64(binary.BigEndian.Uint32(h[:4]))
			typ := string(h[4:8])
			hdr := int64(8)
			if n == 1 {
				if _, err := io.ReadFull(f, h[8:16]); err != nil {
					return 0, 0, false
				}
				n, hdr = int64(binary.BigEndian.Uint64(h[8:16])), 16
			} else if n == 0 {
				n = end - pos
			}
			if n < hdr {
				return 0, 0, false
			}
			if typ == path[0] {
				if len(path) == 1 {
					return pos + hdr, pos + n, true
				}
				return find(pos+hdr, pos+n, path[1:])
			}
			pos += n
		}
		return 0, 0, false
	}
	s, e, ok := find(0, size, []string{"moov", "mvhd"})
	if !ok || e-s < 20 {
		return 0
	}
	b := make([]byte, 32)
	f.Seek(s, io.SeekStart)
	n, _ := io.ReadFull(f, b)
	b = b[:n]
	var scale, dur uint64
	if len(b) >= 20 && b[0] == 0 {
		scale, dur = uint64(binary.BigEndian.Uint32(b[12:16])), uint64(binary.BigEndian.Uint32(b[16:20]))
	} else if len(b) >= 32 && b[0] == 1 {
		scale, dur = uint64(binary.BigEndian.Uint32(b[20:24])), binary.BigEndian.Uint64(b[24:32])
	}
	if scale == 0 {
		return 0
	}
	return int64(dur * 1000 / scale)
}

var (
	mp3Bitrates1 = [16]int{0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0}
	mp3Bitrates2 = [16]int{0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0}
	mp3Rates     = [3]int{44100, 48000, 32000}
)

// mp3Duration uses the Xing/Info or VBRI frame count when present, else
// assumes constant bitrate. Layer III only.
func mp3Duration(f *os.File, size int64) int64 {
	start := skipID3v2(f)
	buf := make([]byte, 64*1024)
	f.Seek(start, io.SeekStart)
	n, _ := io.ReadFull(f, buf)
	buf = buf[:n]
	for i := 0; i+4 <= len(buf); i++ {
		b0, b1, b2, b3 := buf[i], buf[i+1], buf[i+2], buf[i+3]
		if b0 != 0xff || b1&0xe0 != 0xe0 {
			continue
		}
		version := (b1 >> 3) & 3 // 3 = MPEG1, 2 = MPEG2, 0 = MPEG2.5
		layer := (b1 >> 1) & 3   // 1 = Layer III
		bi, ri := b2>>4, (b2>>2)&3
		if version == 1 || layer != 1 || bi == 0 || bi == 15 || ri == 3 {
			continue
		}
		rate := mp3Rates[ri]
		bitrate := mp3Bitrates1[bi]
		samples := 1152
		side := 32
		mono := (b3 >> 6) == 3
		if version != 3 {
			rate /= 2
			if version == 0 {
				rate /= 2
			}
			bitrate = mp3Bitrates2[bi]
			samples = 576
			side = 17
			if mono {
				side = 9
			}
		} else if mono {
			side = 17
		}
		frame := buf[i:]
		if x := 4 + side; len(frame) >= x+12 && (string(frame[x:x+4]) == "Xing" || string(frame[x:x+4]) == "Info") {
			if binary.BigEndian.Uint32(frame[x+4:x+8])&1 != 0 {
				frames := int64(binary.BigEndian.Uint32(frame[x+8 : x+12]))
				return frames * int64(samples) * 1000 / int64(rate)
			}
		}
		if len(frame) >= 36+18 && string(frame[36:40]) == "VBRI" {
			frames := int64(binary.BigEndian.Uint32(frame[36+14 : 36+18]))
			return frames * int64(samples) * 1000 / int64(rate)
		}
		audio := size - start - int64(i)
		tail := make([]byte, 3)
		if f.Seek(size-128, io.SeekStart); size > 128 {
			if io.ReadFull(f, tail); string(tail) == "TAG" {
				audio -= 128
			}
		}
		return audio * 8 / int64(bitrate)
	}
	return 0
}

// oggDuration: last page's granule position divided by the sample rate.
func oggDuration(f *os.File, size int64) int64 {
	head := make([]byte, 128)
	f.Seek(0, io.SeekStart)
	n, _ := io.ReadFull(f, head)
	head = head[:n]
	if len(head) < 28 || string(head[:4]) != "OggS" {
		return 0
	}
	pkt := head[27+int(head[26]):]
	var rate, preskip int64
	switch {
	case len(pkt) >= 16 && string(pkt[:7]) == "\x01vorbis":
		rate = int64(binary.LittleEndian.Uint32(pkt[12:16]))
	case len(pkt) >= 12 && string(pkt[:8]) == "OpusHead":
		rate, preskip = 48000, int64(binary.LittleEndian.Uint16(pkt[10:12]))
	default:
		return 0
	}
	tailLen := min(size, 64*1024)
	tail := make([]byte, tailLen)
	f.Seek(size-tailLen, io.SeekStart)
	io.ReadFull(f, tail)
	i := bytes.LastIndex(tail, []byte("OggS"))
	if i < 0 || i+14 > len(tail) || rate == 0 {
		return 0
	}
	granule := int64(binary.LittleEndian.Uint64(tail[i+6 : i+14]))
	if granule <= preskip {
		return 0
	}
	return (granule - preskip) * 1000 / rate
}

func wavDuration(f *os.File) int64 {
	h := make([]byte, 12)
	if _, err := io.ReadFull(f, h); err != nil || string(h[:4]) != "RIFF" || string(h[8:12]) != "WAVE" {
		return 0
	}
	var byteRate uint32
	for i := 0; i < 64; i++ {
		ch := make([]byte, 8)
		if _, err := io.ReadFull(f, ch); err != nil {
			return 0
		}
		n := int64(binary.LittleEndian.Uint32(ch[4:8]))
		switch string(ch[:4]) {
		case "fmt ":
			b := make([]byte, 16)
			if _, err := io.ReadFull(f, b); err != nil {
				return 0
			}
			byteRate = binary.LittleEndian.Uint32(b[8:12])
			f.Seek(n-16+n%2, io.SeekCurrent)
		case "data":
			if byteRate == 0 {
				return 0
			}
			return n * 1000 / int64(byteRate)
		default:
			f.Seek(n+n%2, io.SeekCurrent)
		}
	}
	return 0
}
