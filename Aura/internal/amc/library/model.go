// Package library scans the music folders, reads tags and cover art, and
// answers the queries behind AMC's library API.
package library

import (
	"crypto/sha1"
	"encoding/hex"
	"strings"
	"time"
)

// Track is one audio file.
type Track struct {
	ID          string    `json:"id"`
	Title       string    `json:"title"`
	Artist      string    `json:"artist"`
	AlbumArtist string    `json:"album_artist"`
	Album       string    `json:"album"`
	Genre       string    `json:"genre,omitempty"`
	Year        int       `json:"year,omitempty"`
	TrackNo     int       `json:"track_no,omitempty"`
	DiscNo      int       `json:"disc_no,omitempty"`
	DurationMs  int64     `json:"duration_ms"`
	Format      string    `json:"format"` // flac, mp3, m4a, ogg, opus, wav, aac
	Size        int64     `json:"size"`
	AlbumID     string    `json:"album_id"`
	ArtistID    string    `json:"artist_id"`
	AddedAt     time.Time `json:"added_at"` // file modification time

	// Not sent to apps.
	Path      string    `json:"-"`
	ModTime   time.Time `json:"-"`
	HasArt    bool      `json:"-"` // embedded picture
	coverFile string    // cover.jpg etc. next to the file

	f folded // search keys, set by buildIndex
}

// folded holds an item's names lowercased with accents removed, computed
// once per scan so searches do not fold every name on every query.
type folded struct {
	first  string // the name that ranks a match (title or artist name)
	all    string // every searchable name, joined by spaces
	artist string // tracks and albums: the artist
	extra  string // tracks: the album artist
	sort   string // sortKey of first
}

// Album groups tracks by album artist + album title.
type Album struct {
	ID         string    `json:"id"`
	Title      string    `json:"title"`
	Artist     string    `json:"artist"`
	ArtistID   string    `json:"artist_id"`
	Year       int       `json:"year,omitempty"`
	Genre      string    `json:"genre,omitempty"`
	TrackCount int       `json:"track_count"`
	DurationMs int64     `json:"duration_ms"`
	AddedAt    time.Time `json:"added_at"` // newest track
	HasCover   bool      `json:"has_cover"`

	trackIDs []string
	cover    coverSource
	f        folded
}

// Artist is an album artist (or track artist when no album artist is tagged).
type Artist struct {
	ID         string `json:"id"`
	Name       string `json:"name"`
	AlbumCount int    `json:"album_count"`
	TrackCount int    `json:"track_count"`

	albumIDs []string
	f        folded
}

// coverSource says where an album's picture comes from.
type coverSource struct {
	embeddedIn string // path of a track with an embedded picture
	file       string // path of cover.jpg/folder.jpg/...
}

func (c coverSource) ok() bool { return c.embeddedIn != "" || c.file != "" }

// makeID is a short stable id derived from kind and key.
func makeID(kind, key string) string {
	h := sha1.Sum([]byte(kind + ":" + strings.ToLower(key)))
	return hex.EncodeToString(h[:8])
}

// sortKey orders names case-insensitively and ignores a leading "The ".
func sortKey(s string) string {
	s = strings.ToLower(strings.TrimSpace(s))
	return strings.TrimPrefix(s, "the ")
}

const (
	UnknownArtist = "Ukjent artist"
	UnknownAlbum  = "Ukjent album"
)
