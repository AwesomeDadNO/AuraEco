package media

import (
	"bytes"
	"regexp"
	"strings"
	"unicode/utf8"
)

// cp1252 is what bytes 0x80–0x9F mean in Windows-1252; the rest of the upper half is Latin-1.
var cp1252 = [32]rune{
	'€', 0x81, '‚', 'ƒ', '„', '…', '†', '‡', 'ˆ', '‰', 'Š', '‹', 'Œ', 0x8d, 'Ž', 0x8f,
	0x90, '‘', '’', '“', '”', '•', '–', '—', '˜', '™', 'š', '›', 'œ', 0x9d, 'ž', 'Ÿ',
}

// toUTF8 decodes subtitle text: UTF-8 (with or without a byte order mark), UTF-16 with a byte order mark,
// or else Windows-1252, which most older Norwegian and other European .srt files are saved in.
func toUTF8(b []byte) string {
	switch {
	case bytes.HasPrefix(b, []byte{0xEF, 0xBB, 0xBF}):
		return string(b[3:])
	case bytes.HasPrefix(b, []byte{0xFF, 0xFE}), bytes.HasPrefix(b, []byte{0xFE, 0xFF}):
		le := b[0] == 0xFF
		var sb strings.Builder
		for i := 2; i+1 < len(b); i += 2 {
			u := rune(b[i])<<8 | rune(b[i+1])
			if le {
				u = rune(b[i+1])<<8 | rune(b[i])
			}
			if u >= 0xD800 && u < 0xDC00 && i+3 < len(b) {
				lo := rune(b[i+2])<<8 | rune(b[i+3])
				if le {
					lo = rune(b[i+3])<<8 | rune(b[i+2])
				}
				u = 0x10000 + (u-0xD800)<<10 + (lo - 0xDC00)
				i += 2
			}
			sb.WriteRune(u)
		}
		return sb.String()
	case utf8.Valid(b):
		return string(b)
	}
	var sb strings.Builder
	sb.Grow(len(b) + len(b)/8)
	for _, c := range b {
		switch {
		case c < 0x80:
			sb.WriteByte(c)
		case c < 0xA0:
			sb.WriteRune(cp1252[c-0x80])
		default:
			sb.WriteRune(rune(c))
		}
	}
	return sb.String()
}

var reSRTTime = regexp.MustCompile(`(\d{1,2}:\d{2}:\d{2}),(\d{3})`)

// ToVTT turns an .srt (or .vtt) subtitle file into WebVTT, which browsers and most players read.
// ok is false for formats it does not convert (ASS/SSA, VobSub); those are served as they are.
func ToVTT(b []byte, format string) (out []byte, ok bool) {
	text := strings.ReplaceAll(strings.ReplaceAll(toUTF8(b), "\r\n", "\n"), "\r", "\n")
	switch format {
	case "vtt":
		if !strings.HasPrefix(strings.TrimSpace(text), "WEBVTT") {
			text = "WEBVTT\n\n" + text
		}
		return []byte(text), true
	case "srt":
		var sb strings.Builder
		sb.WriteString("WEBVTT\n\n")
		for _, line := range strings.Split(text, "\n") {
			if strings.Contains(line, "-->") {
				line = reSRTTime.ReplaceAllString(line, "$1.$2")
			}
			sb.WriteString(line)
			sb.WriteByte('\n')
		}
		return []byte(sb.String()), true
	}
	return nil, false
}

// Text returns a subtitle file as UTF-8 in its own format.
func Text(b []byte) []byte { return []byte(toUTF8(b)) }
