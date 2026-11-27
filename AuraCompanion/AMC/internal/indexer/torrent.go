package indexer

import (
	"crypto/sha1"
	"encoding/hex"
	"errors"
	"strconv"
)

var errBadTorrent = errors.New("filen er ikke en gyldig .torrent")

// TorrentInfo reads a .torrent file and returns its v1 info hash and
// trackers, which is all a magnet link needs.
func TorrentInfo(b []byte) (hash string, trackers []string, err error) {
	if len(b) == 0 || b[0] != 'd' {
		return "", nil, errBadTorrent
	}
	i := 1
	for i < len(b) && b[i] != 'e' {
		key, next, err := bstring(b, i)
		if err != nil {
			return "", nil, err
		}
		end, err := bskip(b, next, 0)
		if err != nil {
			return "", nil, err
		}
		switch key {
		case "info":
			if b[next] != 'd' {
				return "", nil, errBadTorrent
			}
			h := sha1.Sum(b[next:end])
			hash = hex.EncodeToString(h[:])
		case "announce":
			if s, _, err := bstring(b, next); err == nil {
				trackers = appendNew(trackers, s)
			}
		case "announce-list":
			trackers = appendNew(trackers, bstrings(b[next:end])...)
		}
		i = end
	}
	if i >= len(b) || hash == "" {
		return "", nil, errBadTorrent
	}
	if len(trackers) > 10 {
		trackers = trackers[:10]
	}
	return hash, trackers, nil
}

// bstring decodes a byte string at b[i:] ("4:spam") and returns it and the
// index after it.
func bstring(b []byte, i int) (string, int, error) {
	j := i
	for j < len(b) && b[j] >= '0' && b[j] <= '9' {
		j++
	}
	if j == i || j >= len(b) || b[j] != ':' {
		return "", 0, errBadTorrent
	}
	n, err := strconv.Atoi(string(b[i:j]))
	if err != nil || n < 0 || j+1+n > len(b) {
		return "", 0, errBadTorrent
	}
	return string(b[j+1 : j+1+n]), j + 1 + n, nil
}

// bskip returns the index just after the value starting at b[i].
func bskip(b []byte, i, depth int) (int, error) {
	if i >= len(b) || depth > 64 {
		return 0, errBadTorrent
	}
	switch c := b[i]; {
	case c == 'i':
		for j := i + 1; j < len(b); j++ {
			if b[j] == 'e' {
				return j + 1, nil
			}
		}
		return 0, errBadTorrent
	case c == 'l' || c == 'd':
		j := i + 1
		for j < len(b) && b[j] != 'e' {
			var err error
			if j, err = bskip(b, j, depth+1); err != nil {
				return 0, err
			}
		}
		if j >= len(b) {
			return 0, errBadTorrent
		}
		return j + 1, nil
	case c >= '0' && c <= '9':
		_, j, err := bstring(b, i)
		return j, err
	}
	return 0, errBadTorrent
}

// bstrings collects every string inside a (nested) list.
func bstrings(b []byte) []string {
	var out []string
	for i := 0; i < len(b); {
		switch c := b[i]; {
		case c >= '0' && c <= '9':
			s, j, err := bstring(b, i)
			if err != nil {
				return out
			}
			out = append(out, s)
			i = j
		default:
			i++
		}
	}
	return out
}

func appendNew(list []string, items ...string) []string {
	for _, s := range items {
		dup := s == ""
		for _, t := range list {
			dup = dup || t == s
		}
		if !dup {
			list = append(list, s)
		}
	}
	return list
}
