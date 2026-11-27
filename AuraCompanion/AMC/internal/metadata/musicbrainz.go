// Package metadata looks up album information from MusicBrainz and cover
// art from the Cover Art Archive. Both are free and need no account.
package metadata

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"sync"
	"time"
)

// Album is one MusicBrainz release group (an album/EP/single across editions).
type Album struct {
	ID       string `json:"id"`
	Title    string `json:"title"`
	Artist   string `json:"artist"`
	Year     string `json:"year"`
	Type     string `json:"type"` // Album, EP, Single, ...
	CoverURL string `json:"cover_url,omitempty"`
}

// MusicBrainz is a rate-limited client (MusicBrainz allows 1 request/second).
type MusicBrainz struct {
	BaseURL      string // default https://musicbrainz.org/ws/2
	CoverBaseURL string // default https://coverartarchive.org; empty disables covers
	Contact      string // e-mail or URL; MusicBrainz asks clients to include one
	HTTP         *http.Client

	slot  chan struct{} // held while waiting for the next request slot
	mu    sync.Mutex
	last  time.Time
	cache map[string]cached
}

type cached struct {
	at   time.Time
	body []byte
}

const cacheTTL = 10 * time.Minute

func NewMusicBrainz(contact string, covers bool) *MusicBrainz {
	m := &MusicBrainz{
		BaseURL: "https://musicbrainz.org/ws/2",
		Contact: contact,
		HTTP:    &http.Client{Timeout: 20 * time.Second},
	}
	if covers {
		m.CoverBaseURL = "https://coverartarchive.org"
	}
	return m
}

func (m *MusicBrainz) userAgent() string {
	ua := "AuraMusicCompanion/0.1"
	if c := strings.TrimSpace(m.Contact); c != "" {
		ua += " ( " + c + " )"
	}
	return ua
}

// wait blocks until a request is allowed under the 1 req/s limit. A caller
// that gives up while waiting does not use up a slot, so abandoned searches
// (an app typing letter by letter) do not delay the next one.
func (m *MusicBrainz) wait(ctx context.Context) error {
	m.mu.Lock()
	if m.slot == nil {
		m.slot = make(chan struct{}, 1)
	}
	slot := m.slot
	m.mu.Unlock()

	select {
	case slot <- struct{}{}:
	case <-ctx.Done():
		return ctx.Err()
	}
	defer func() { <-slot }()

	m.mu.Lock()
	next := m.last.Add(1100 * time.Millisecond)
	m.mu.Unlock()
	if d := time.Until(next); d > 0 {
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(d):
		}
	}
	m.mu.Lock()
	m.last = time.Now()
	m.mu.Unlock()
	return nil
}

// get performs one rate-limited GET and returns status and body.
func (m *MusicBrainz) get(ctx context.Context, u string) (int, []byte, error) {
	if err := m.wait(ctx); err != nil {
		return 0, nil, err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return 0, nil, err
	}
	req.Header.Set("User-Agent", m.userAgent())
	req.Header.Set("Accept", "application/json")
	resp, err := m.HTTP.Do(req)
	if err != nil {
		return 0, nil, fmt.Errorf("MusicBrainz: %w", err)
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		return 0, nil, fmt.Errorf("MusicBrainz: %w", err)
	}
	return resp.StatusCode, body, nil
}

// SearchAlbums finds release groups matching a free-text query such as
// "Kanye West Donda".
func (m *MusicBrainz) SearchAlbums(ctx context.Context, query string, limit int) ([]Album, error) {
	query = strings.TrimSpace(query)
	if query == "" {
		return nil, nil
	}
	if limit <= 0 || limit > 25 {
		limit = 10
	}
	q := url.Values{"query": {query}, "fmt": {"json"}, "limit": {fmt.Sprint(limit)}}
	body, err := m.fetch(ctx, m.BaseURL+"/release-group/?"+q.Encode())
	if err != nil {
		return nil, err
	}

	var r struct {
		ReleaseGroups []releaseGroup `json:"release-groups"`
	}
	if err := json.Unmarshal(body, &r); err != nil {
		return nil, fmt.Errorf("MusicBrainz: unexpected response: %w", err)
	}
	out := make([]Album, 0, len(r.ReleaseGroups))
	for _, g := range r.ReleaseGroups {
		out = append(out, m.album(g))
	}
	return out, nil
}

// LookupAlbum fetches one release group by its MusicBrainz id.
func (m *MusicBrainz) LookupAlbum(ctx context.Context, id string) (*Album, error) {
	if !mbidRe.MatchString(id) {
		return nil, ErrNotFound
	}
	body, err := m.fetch(ctx, m.BaseURL+"/release-group/"+id+"?"+url.Values{"inc": {"artist-credits"}, "fmt": {"json"}}.Encode())
	if err != nil {
		return nil, err
	}
	var g releaseGroup
	if err := json.Unmarshal(body, &g); err != nil || g.ID == "" {
		return nil, fmt.Errorf("MusicBrainz: unexpected response")
	}
	a := m.album(g)
	return &a, nil
}

// ErrNotFound is returned by LookupAlbum for an unknown id.
var ErrNotFound = errors.New("MusicBrainz: not found")

var mbidRe = regexp.MustCompile(`^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$`)

type releaseGroup struct {
	ID           string `json:"id"`
	Title        string `json:"title"`
	FirstRelease string `json:"first-release-date"`
	PrimaryType  string `json:"primary-type"`
	ArtistCredit []struct {
		Name       string `json:"name"`
		JoinPhrase string `json:"joinphrase"`
	} `json:"artist-credit"`
}

func (m *MusicBrainz) album(g releaseGroup) Album {
	var artist strings.Builder
	for _, c := range g.ArtistCredit {
		artist.WriteString(c.Name + c.JoinPhrase)
	}
	a := Album{ID: g.ID, Title: g.Title, Artist: artist.String(), Type: g.PrimaryType}
	if len(g.FirstRelease) >= 4 {
		a.Year = g.FirstRelease[:4]
	}
	if m.CoverBaseURL != "" {
		a.CoverURL = m.CoverBaseURL + "/release-group/" + g.ID + "/front-250"
	}
	return a
}

// fetch GETs u and returns the body of a 200 response. MusicBrainz answers
// 503 when it is busy or rate limiting; that is retried twice.
func (m *MusicBrainz) fetch(ctx context.Context, u string) ([]byte, error) {
	m.mu.Lock()
	if c, ok := m.cache[u]; ok && time.Since(c.at) < cacheTTL {
		m.mu.Unlock()
		return c.body, nil
	}
	m.mu.Unlock()
	b, err := m.fetchLive(ctx, u)
	if err == nil {
		m.mu.Lock()
		if m.cache == nil || len(m.cache) > 1000 {
			m.cache = map[string]cached{}
		}
		m.cache[u] = cached{time.Now(), b}
		m.mu.Unlock()
	}
	return b, err
}

func (m *MusicBrainz) fetchLive(ctx context.Context, u string) ([]byte, error) {
	for attempt := 0; ; attempt++ {
		status, b, err := m.get(ctx, u)
		if err != nil {
			return nil, err
		}
		switch {
		case status == http.StatusOK:
			return b, nil
		case status == http.StatusNotFound || status == http.StatusBadRequest:
			return nil, ErrNotFound
		case status != http.StatusServiceUnavailable:
			return nil, fmt.Errorf("MusicBrainz: HTTP %d", status)
		case attempt >= 2:
			return nil, fmt.Errorf("MusicBrainz er travelt akkurat nå (HTTP 503). Prøv igjen om litt.")
		}
		select {
		case <-ctx.Done():
			return nil, ctx.Err()
		case <-time.After(time.Duration(attempt+1) * time.Second):
		}
	}
}

// Song is one MusicBrainz recording, with the album it is best found on.
// Apps download songs as that whole album (ReleaseID).
type Song struct {
	ID         string `json:"id"` // recording id
	Title      string `json:"title"`
	Artist     string `json:"artist"`
	DurationMs int64  `json:"duration_ms,omitempty"`
	Album      string `json:"album,omitempty"`
	ReleaseID  string `json:"release_id,omitempty"` // release group, as in Album.ID
	Year       string `json:"year,omitempty"`
	CoverURL   string `json:"cover_url,omitempty"`
}

// SearchSongs finds recordings matching a free-text query such as
// "Sleep Token Look to Windward".
func (m *MusicBrainz) SearchSongs(ctx context.Context, query string, limit int) ([]Song, error) {
	query = strings.TrimSpace(query)
	if query == "" {
		return nil, nil
	}
	if limit <= 0 || limit > 25 {
		limit = 10
	}
	q := url.Values{"query": {query}, "fmt": {"json"}, "limit": {fmt.Sprint(limit)}}
	body, err := m.fetch(ctx, m.BaseURL+"/recording/?"+q.Encode())
	if err != nil {
		return nil, err
	}
	var r struct {
		Recordings []struct {
			ID           string `json:"id"`
			Title        string `json:"title"`
			Length       int64  `json:"length"`
			ArtistCredit []struct {
				Name       string `json:"name"`
				JoinPhrase string `json:"joinphrase"`
			} `json:"artist-credit"`
			Releases []struct {
				Title        string `json:"title"`
				Date         string `json:"date"`
				Status       string `json:"status"`
				ReleaseGroup struct {
					ID             string   `json:"id"`
					PrimaryType    string   `json:"primary-type"`
					SecondaryTypes []string `json:"secondary-types"`
				} `json:"release-group"`
			} `json:"releases"`
		} `json:"recordings"`
	}
	if err := json.Unmarshal(body, &r); err != nil {
		return nil, fmt.Errorf("MusicBrainz: unexpected response: %w", err)
	}
	out := make([]Song, 0, len(r.Recordings))
	seen := map[string]bool{}
	for _, rec := range r.Recordings {
		var artist strings.Builder
		for _, c := range rec.ArtistCredit {
			artist.WriteString(c.Name + c.JoinPhrase)
		}
		s := Song{ID: rec.ID, Title: rec.Title, Artist: artist.String(), DurationMs: rec.Length}
		// Prefer an official studio album, then any album, then anything.
		best := -1
		score := func(i int) int {
			rel := rec.Releases[i]
			n := 0
			if rel.ReleaseGroup.PrimaryType == "Album" {
				n += 4
			}
			if len(rel.ReleaseGroup.SecondaryTypes) == 0 {
				n += 2
			}
			if rel.Status == "Official" {
				n++
			}
			return n
		}
		for i := range rec.Releases {
			if best < 0 || score(i) > score(best) {
				best = i
			}
		}
		if best >= 0 {
			rel := rec.Releases[best]
			s.Album, s.ReleaseID = rel.Title, rel.ReleaseGroup.ID
			if len(rel.Date) >= 4 {
				s.Year = rel.Date[:4]
			}
			if m.CoverBaseURL != "" && s.ReleaseID != "" {
				s.CoverURL = m.CoverBaseURL + "/release-group/" + s.ReleaseID + "/front-250"
			}
		}
		key := songKey(s.Artist + "|" + s.Title + "|" + s.ReleaseID)
		if seen[key] {
			continue // the same song on the same album, listed twice
		}
		seen[key] = true
		out = append(out, s)
	}
	return out, nil
}

func songKey(s string) string { return strings.ToLower(strings.TrimSpace(s)) }
