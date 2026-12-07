package media

// Reading length, picture size and audio and subtitle tracks from Matroska (.mkv/.webm) and MP4/MOV headers,
// without ffmpeg. Only the headers are read; a file with an unusual layout simply gets no details.

import (
	"bufio"
	"encoding/binary"
	"errors"
	"io"
	"math"
	"os"
	"strings"
)

// Probe is what the file's headers say.
type Probe struct {
	DurationMs int64       `json:"duration_ms,omitempty"`
	Width      int         `json:"width,omitempty"`
	Height     int         `json:"height,omitempty"`
	VideoCodec string      `json:"video_codec,omitempty"`
	Audio      []TrackInfo `json:"audio,omitempty"`
	Subtitles  []TrackInfo `json:"subtitles,omitempty"` // embedded subtitle tracks
}

// TrackInfo is one embedded audio or subtitle track.
type TrackInfo struct {
	Lang    string `json:"lang,omitempty"`
	Codec   string `json:"codec,omitempty"`
	Name    string `json:"name,omitempty"`
	Default bool   `json:"default,omitempty"`
	Forced  bool   `json:"forced,omitempty"`
}

// ProbeFile reads the headers of a video file; unknown formats give an empty Probe.
func ProbeFile(p string) Probe {
	f, err := os.Open(p)
	if err != nil {
		return Probe{}
	}
	defer f.Close()
	var magic [8]byte
	if _, err := io.ReadFull(f, magic[:]); err != nil {
		return Probe{}
	}
	if _, err := f.Seek(0, io.SeekStart); err != nil {
		return Probe{}
	}
	switch {
	case binary.BigEndian.Uint32(magic[:4]) == 0x1A45DFA3:
		return probeMKV(f)
	case string(magic[4:8]) == "ftyp" || string(magic[4:8]) == "moov" || string(magic[4:8]) == "wide" || string(magic[4:8]) == "mdat" || string(magic[4:8]) == "free":
		st, err := f.Stat()
		if err != nil {
			return Probe{}
		}
		return probeMP4(f, st.Size())
	}
	return Probe{}
}

// ---- Matroska ----------------------------------------------------------------

type ebml struct {
	r   *bufio.Reader
	f   *os.File
	pos int64
}

func (e *ebml) byte() (byte, error) {
	b, err := e.r.ReadByte()
	if err == nil {
		e.pos++
	}
	return b, err
}

// vint reads a variable-length integer; keepMarker is true for element IDs.
func (e *ebml) vint(keepMarker bool) (uint64, int, error) {
	first, err := e.byte()
	if err != nil {
		return 0, 0, err
	}
	n := 1
	for mask := byte(0x80); n <= 8 && first&mask == 0; mask >>= 1 {
		n++
	}
	if n > 8 {
		return 0, 0, errors.New("bad vint")
	}
	v := uint64(first)
	if !keepMarker {
		v &= uint64(0xff >> n)
	}
	allOnes := v == uint64(0xff>>n)
	for i := 1; i < n; i++ {
		b, err := e.byte()
		if err != nil {
			return 0, 0, err
		}
		v = v<<8 | uint64(b)
		allOnes = allOnes && b == 0xff
	}
	if !keepMarker && allOnes {
		return math.MaxUint64, n, nil // unknown size
	}
	return v, n, nil
}

func (e *ebml) skip(n uint64) error {
	if n > 1<<40 {
		return errors.New("bad size")
	}
	if n <= uint64(e.r.Buffered()) {
		_, err := e.r.Discard(int(n))
		e.pos += int64(n)
		return err
	}
	e.pos += int64(n)
	if _, err := e.f.Seek(e.pos, io.SeekStart); err != nil {
		return err
	}
	e.r.Reset(e.f)
	return nil
}

func (e *ebml) data(n uint64) ([]byte, error) {
	if n > 1<<20 {
		return nil, errors.New("element too large")
	}
	b := make([]byte, n)
	_, err := io.ReadFull(e.r, b)
	e.pos += int64(n)
	return b, err
}

func beUint(b []byte) uint64 {
	var v uint64
	for _, c := range b {
		v = v<<8 | uint64(c)
	}
	return v
}

func probeMKV(f *os.File) Probe {
	e := &ebml{r: bufio.NewReaderSize(f, 64<<10), f: f}
	var p Probe
	scale := uint64(1000000)
	var duration float64
	// Walk: EBML header, then Segment's children until the first Cluster.
	for i := 0; i < 4096; i++ {
		id, _, err := e.vint(true)
		if err != nil {
			break
		}
		size, _, err := e.vint(false)
		if err != nil {
			break
		}
		switch id {
		case 0x18538067: // Segment: descend
			continue
		case 0x1549A966: // Info
			end := e.pos + int64(size)
			for e.pos < end {
				cid, _, err := e.vint(true)
				if err != nil {
					return p
				}
				cs, _, err := e.vint(false)
				if err != nil {
					return p
				}
				switch cid {
				case 0x2AD7B1:
					b, _ := e.data(cs)
					scale = beUint(b)
				case 0x4489:
					b, _ := e.data(cs)
					if len(b) == 4 {
						duration = float64(math.Float32frombits(binary.BigEndian.Uint32(b)))
					} else if len(b) == 8 {
						duration = math.Float64frombits(binary.BigEndian.Uint64(b))
					}
				default:
					if e.skip(cs) != nil {
						return p
					}
				}
			}
		case 0x1654AE6B: // Tracks
			end := e.pos + int64(size)
			for e.pos < end {
				cid, _, err := e.vint(true)
				if err != nil {
					return p
				}
				cs, _, err := e.vint(false)
				if err != nil {
					return p
				}
				if cid != 0xAE {
					if e.skip(cs) != nil {
						return p
					}
					continue
				}
				b, err := e.data(cs)
				if err != nil {
					return p
				}
				mkvTrack(b, &p)
			}
		case 0x1F43B675: // Cluster: the headers are done
			i = 1 << 20
		default:
			if size == math.MaxUint64 || e.skip(size) != nil {
				i = 1 << 20
			}
		}
		if i >= 1<<20 {
			break
		}
	}
	if duration > 0 {
		p.DurationMs = int64(duration * float64(scale) / 1e6)
	}
	return p
}

// mkvTrack reads one TrackEntry.
func mkvTrack(b []byte, p *Probe) {
	var typ uint64
	t := TrackInfo{Lang: "eng", Default: true}
	var codec string
	var w, h uint64
	walk := func(b []byte, fn func(id uint64, v []byte)) {
		for len(b) > 0 {
			id, n := rawVint(b, true)
			if n == 0 {
				return
			}
			b = b[n:]
			size, m := rawVint(b, false)
			if m == 0 || size > uint64(len(b)-m) {
				return
			}
			fn(id, b[m:m+int(size)])
			b = b[m+int(size):]
		}
	}
	walk(b, func(id uint64, v []byte) {
		switch id {
		case 0x83:
			typ = beUint(v)
		case 0x86:
			codec = string(v)
		case 0x22B59C:
			t.Lang = string(v)
		case 0x22B59D: // LanguageIETF (BCP 47) wins over the old code
			t.Lang = string(v)
		case 0x536E:
			t.Name = string(v)
		case 0x88:
			t.Default = beUint(v) != 0
		case 0x55AA:
			t.Forced = beUint(v) != 0
		case 0xE0:
			walk(v, func(id uint64, v []byte) {
				switch id {
				case 0xB0:
					w = beUint(v)
				case 0xBA:
					h = beUint(v)
				}
			})
		}
	})
	t.Codec = codecName(codec)
	switch typ {
	case 1:
		if int(w) > p.Width {
			p.Width, p.Height, p.VideoCodec = int(w), int(h), t.Codec
		}
	case 2:
		p.Audio = append(p.Audio, t)
	case 17:
		p.Subtitles = append(p.Subtitles, t)
	}
}

func rawVint(b []byte, keepMarker bool) (uint64, int) {
	if len(b) == 0 {
		return 0, 0
	}
	n := 1
	for mask := byte(0x80); n <= 8 && b[0]&mask == 0; mask >>= 1 {
		n++
	}
	if n > 8 || n > len(b) {
		return 0, 0
	}
	v := uint64(b[0])
	if !keepMarker {
		v &= uint64(0xff >> n)
	}
	for i := 1; i < n; i++ {
		v = v<<8 | uint64(b[i])
	}
	return v, n
}

func codecName(id string) string {
	id = strings.TrimPrefix(strings.TrimPrefix(strings.TrimPrefix(id, "V_"), "A_"), "S_")
	switch {
	case strings.HasPrefix(id, "MPEG4/ISO/AVC"):
		return "h264"
	case strings.HasPrefix(id, "MPEGH/ISO/HEVC"):
		return "hevc"
	case id == "TEXT/UTF8":
		return "srt"
	case id == "TEXT/ASS", id == "TEXT/SSA":
		return "ass"
	case id == "HDMV/PGS":
		return "pgs"
	case id == "VOBSUB":
		return "vobsub"
	case strings.HasPrefix(id, "AAC"):
		return "aac"
	case id == "EAC3":
		return "eac3"
	}
	return strings.ToLower(strings.SplitN(id, "/", 2)[0])
}

// ---- MP4 / MOV ---------------------------------------------------------------

func probeMP4(f *os.File, size int64) Probe {
	var p Probe
	var walk func(off, end int64, depth int)
	walk = func(off, end int64, depth int) {
		for off+8 <= end && depth < 6 {
			var hdr [16]byte
			if _, err := f.ReadAt(hdr[:8], off); err != nil {
				return
			}
			bsize := int64(binary.BigEndian.Uint32(hdr[:4]))
			typ := string(hdr[4:8])
			head := int64(8)
			switch bsize {
			case 1:
				if _, err := f.ReadAt(hdr[8:16], off+8); err != nil {
					return
				}
				bsize, head = int64(binary.BigEndian.Uint64(hdr[8:16])), 16
			case 0:
				bsize = end - off
			}
			if bsize < head || off+bsize > end {
				return
			}
			switch typ {
			case "moov", "trak", "mdia":
				walk(off+head, off+bsize, depth+1)
			case "mvhd":
				b := make([]byte, min(bsize-head, 32))
				if _, err := f.ReadAt(b, off+head); err == nil && len(b) >= 20 {
					var scale, dur uint64
					if b[0] == 1 && len(b) >= 32 {
						scale, dur = uint64(binary.BigEndian.Uint32(b[20:24])), binary.BigEndian.Uint64(b[24:32])
					} else {
						scale, dur = uint64(binary.BigEndian.Uint32(b[12:16])), uint64(binary.BigEndian.Uint32(b[16:20]))
					}
					if scale > 0 {
						p.DurationMs = int64(dur * 1000 / scale)
					}
				}
			case "tkhd":
				b := make([]byte, min(bsize-head, 96))
				if _, err := f.ReadAt(b, off+head); err == nil {
					at := 76
					if b[0] == 1 {
						at = 88
					}
					if len(b) >= at+8 {
						w, h := int(binary.BigEndian.Uint32(b[at:at+4])>>16), int(binary.BigEndian.Uint32(b[at+4:at+8])>>16)
						if w > p.Width {
							p.Width, p.Height = w, h
						}
					}
				}
			}
			off += bsize
		}
	}
	walk(0, size, 0)
	return p
}

// Resolution names the picture size the way people say it.
func (p Probe) Resolution() string {
	switch w, h := p.Width, p.Height; {
	case w == 0:
		return ""
	case w >= 3200 || h >= 2000:
		return "2160p"
	case w >= 1800 || h >= 1000:
		return "1080p"
	case w >= 1200 || h >= 700:
		return "720p"
	case h >= 560:
		return "576p"
	default:
		return "480p"
	}
}
