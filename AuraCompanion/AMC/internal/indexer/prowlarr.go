// Package indexer searches Prowlarr (https://prowlarr.com) for music
// releases and turns a chosen release into a magnet link that a debrid
// service can fetch.
package indexer

import (
	"context"
	"crypto/sha1"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"
)

// AudioCategory is the Newznab/Torznab "Audio" category; Prowlarr includes
// its sub-categories (MP3, Lossless, ...).
const AudioCategory = 3000

// Release is one search hit.
type Release struct {
	ID          string    `json:"id"` // opaque, stable for the same hit
	Title       string    `json:"title"`
	Indexer     string    `json:"indexer"` // the site it was found on
	Source      string    `json:"source"`  // the search service: Knaben or Prowlarr
	Size        int64     `json:"size"`
	Seeders     int       `json:"seeders"`
	Leechers    int       `json:"leechers"`
	Format      string    `json:"format,omitempty"` // FLAC, MP3 320, ... guessed from the title
	PublishedAt time.Time `json:"published_at,omitzero"`
	InfoURL     string    `json:"info_url,omitempty"`

	// Where to get it. Not sent to apps.
	MagnetURL   string `json:"-"`
	DownloadURL string `json:"-"`
	InfoHash    string `json:"-"`
}

// Prowlarr is a client for one Prowlarr instance.
type Prowlarr struct {
	BaseURL string
	APIKey  string
	HTTP    *http.Client
}

func NewProwlarr(baseURL, apiKey string) *Prowlarr {
	return &Prowlarr{
		BaseURL: strings.TrimRight(strings.TrimSpace(baseURL), "/"),
		APIKey:  strings.TrimSpace(apiKey),
		HTTP:    &http.Client{Timeout: 60 * time.Second},
	}
}

func (*Prowlarr) Name() string { return "Prowlarr" }

// Error is a failure reported by Prowlarr.
type Error struct {
	Status  int
	Message string
}

func (e *Error) Error() string {
	switch e.Status {
	case http.StatusUnauthorized, http.StatusForbidden:
		return "Prowlarr avviste API-nøkkelen."
	}
	if e.Message != "" {
		return "Prowlarr: " + e.Message
	}
	return fmt.Sprintf("Prowlarr: HTTP %d", e.Status)
}

func (p *Prowlarr) get(ctx context.Context, path string, q url.Values, out any) error {
	if p.BaseURL == "" || p.APIKey == "" {
		return errors.New("Prowlarr er ikke satt opp.")
	}
	u := p.BaseURL + path
	if len(q) > 0 {
		u += "?" + q.Encode()
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return err
	}
	req.Header.Set("X-Api-Key", p.APIKey)
	req.Header.Set("Accept", "application/json")
	resp, err := p.HTTP.Do(req)
	if err != nil {
		return fmt.Errorf("Prowlarr svarer ikke: %w", err)
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 16<<20))
	if err != nil {
		return fmt.Errorf("Prowlarr: %w", err)
	}
	if resp.StatusCode >= 300 {
		var e struct {
			Message string `json:"message"`
		}
		_ = json.Unmarshal(body, &e)
		return &Error{Status: resp.StatusCode, Message: e.Message}
	}
	if err := json.Unmarshal(body, out); err != nil {
		return fmt.Errorf("Prowlarr: uventet svar (er adressen riktig?)")
	}
	return nil
}

// Status checks the URL and key, returning Prowlarr's version and the
// number of enabled indexers.
func (p *Prowlarr) Status(ctx context.Context) (version string, indexers int, err error) {
	var st struct {
		Version string `json:"version"`
	}
	if err := p.get(ctx, "/api/v1/system/status", nil, &st); err != nil {
		return "", 0, err
	}
	var list []struct {
		Enable bool `json:"enable"`
	}
	if err := p.get(ctx, "/api/v1/indexer", nil, &list); err != nil {
		return st.Version, 0, err
	}
	for _, ix := range list {
		if ix.Enable {
			indexers++
		}
	}
	return st.Version, indexers, nil
}

type prowlarrResult struct {
	GUID        string    `json:"guid"`
	Title       string    `json:"title"`
	Size        int64     `json:"size"`
	Indexer     string    `json:"indexer"`
	IndexerID   int       `json:"indexerId"`
	Seeders     *int      `json:"seeders"`
	Leechers    *int      `json:"leechers"`
	Protocol    string    `json:"protocol"`
	DownloadURL string    `json:"downloadUrl"`
	MagnetURL   string    `json:"magnetUrl"`
	InfoHash    string    `json:"infoHash"`
	InfoURL     string    `json:"infoUrl"`
	PublishDate time.Time `json:"publishDate"`
}

// Search asks every enabled indexer for audio releases matching query.
// Only torrents are returned (debrid services cannot fetch Usenet NZBs),
// most seeders first.
func (p *Prowlarr) Search(ctx context.Context, query string, limit int) ([]Release, error) {
	query = strings.TrimSpace(query)
	if query == "" {
		return nil, nil
	}
	if limit <= 0 || limit > 200 {
		limit = 100
	}
	q := url.Values{
		"query":      {query},
		"type":       {"search"},
		"categories": {strconv.Itoa(AudioCategory)},
		"limit":      {strconv.Itoa(limit)},
	}
	var raw []prowlarrResult
	if err := p.get(ctx, "/api/v1/search", q, &raw); err != nil {
		return nil, err
	}
	out := make([]Release, 0, len(raw))
	seen := map[string]bool{}
	for _, r := range raw {
		if r.Protocol != "" && r.Protocol != "torrent" {
			continue
		}
		if r.MagnetURL == "" && r.DownloadURL == "" && r.InfoHash == "" {
			continue
		}
		rel := Release{
			Title: strings.TrimSpace(r.Title), Indexer: r.Indexer, Source: p.Name(), Size: r.Size,
			Format: GuessFormat(r.Title), PublishedAt: r.PublishDate, InfoURL: r.InfoURL,
			MagnetURL: r.MagnetURL, DownloadURL: r.DownloadURL, InfoHash: strings.ToLower(r.InfoHash),
		}
		if rel.InfoHash == "" {
			if m := btihRe.FindStringSubmatch(r.MagnetURL); m != nil {
				rel.InfoHash = strings.ToLower(m[1])
			}
		}
		if r.Seeders != nil {
			rel.Seeders = *r.Seeders
		}
		if r.Leechers != nil {
			rel.Leechers = *r.Leechers
		}
		h := sha1.Sum([]byte(fmt.Sprintf("%d|%s|%s", r.IndexerID, r.GUID, r.Title)))
		rel.ID = "src_" + hex.EncodeToString(h[:10])
		key := rel.InfoHash
		if key == "" {
			key = rel.ID
		}
		if seen[key] { // the same torrent from two indexers
			continue
		}
		seen[key] = true
		out = append(out, rel)
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].Seeders > out[j].Seeders })
	return out, nil
}

// Magnet returns a magnet link for r. When the indexer only gives a
// download URL, AMC fetches it through Prowlarr: it either redirects to a
// magnet or returns a .torrent file, whose info hash is used.
func (p *Prowlarr) Magnet(ctx context.Context, r Release) (string, error) {
	if strings.HasPrefix(r.MagnetURL, "magnet:?") {
		return r.MagnetURL, nil
	}
	if isHash(r.InfoHash) {
		return MagnetFromHash(r.InfoHash, r.Title, nil), nil
	}
	src := r.DownloadURL
	if src == "" {
		src = r.MagnetURL // some indexers put a proxied link here
	}
	if strings.HasPrefix(src, "magnet:?") {
		return src, nil
	}
	if src == "" {
		return "", errors.New("treffet har ingen nedlastingslenke")
	}
	return p.fetchMagnet(ctx, src, r.Title)
}

func (p *Prowlarr) fetchMagnet(ctx context.Context, src, title string) (string, error) {
	u, err := url.Parse(src)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") {
		return "", errors.New("ugyldig nedlastingslenke")
	}
	client := *p.HTTP
	var magnet string
	client.CheckRedirect = func(req *http.Request, via []*http.Request) error {
		if len(via) >= 5 {
			return errors.New("for mange omdirigeringer")
		}
		return nil
	}
	// A redirect to magnet: makes the default client fail with an
	// "unsupported protocol" error, so catch it in the transport instead.
	base := client.Transport
	if base == nil {
		base = http.DefaultTransport
	}
	// No API key header: Prowlarr's download links carry their own key, and
	// a header would follow redirects to the indexer's site.
	client.Transport = roundTripFunc(func(req *http.Request) (*http.Response, error) {
		resp, err := base.RoundTrip(req)
		if err == nil && resp.StatusCode >= 300 && resp.StatusCode < 400 {
			if loc := resp.Header.Get("Location"); strings.HasPrefix(loc, "magnet:?") {
				magnet = loc
				resp.Body.Close()
				return &http.Response{StatusCode: http.StatusOK, Body: io.NopCloser(strings.NewReader("")), Header: http.Header{}, Request: req}, nil
			}
		}
		return resp, err
	})
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, src, nil)
	if err != nil {
		return "", err
	}
	resp, err := client.Do(req)
	if err != nil {
		return "", fmt.Errorf("kunne ikke hente torrent: %w", err)
	}
	defer resp.Body.Close()
	if magnet != "" {
		return magnet, nil
	}
	if resp.StatusCode >= 300 {
		return "", fmt.Errorf("kunne ikke hente torrent: HTTP %d", resp.StatusCode)
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, 10<<20))
	if err != nil {
		return "", err
	}
	if s := strings.TrimSpace(string(body)); strings.HasPrefix(s, "magnet:?") {
		return s, nil
	}
	hash, trackers, err := TorrentInfo(body)
	if err != nil {
		return "", err
	}
	return MagnetFromHash(hash, title, trackers), nil
}

type roundTripFunc func(*http.Request) (*http.Response, error)

func (f roundTripFunc) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }

var (
	hashRe = regexp.MustCompile(`^[0-9a-fA-F]{40}$`)
	btihRe = regexp.MustCompile(`(?i)urn:btih:([0-9a-f]{40})\b`)
)

func isHash(s string) bool { return hashRe.MatchString(s) }

// MagnetFromHash builds a magnet link from a BitTorrent v1 info hash.
func MagnetFromHash(hash, name string, trackers []string) string {
	v := url.Values{}
	if name != "" {
		v.Set("dn", name)
	}
	for _, t := range trackers {
		v.Add("tr", t)
	}
	m := "magnet:?xt=urn:btih:" + strings.ToLower(hash)
	if len(v) > 0 {
		m += "&" + v.Encode()
	}
	return m
}

var (
	reFLAC   = regexp.MustCompile(`(?i)\b(flac|lossless|alac)\b`)
	reHiRes  = regexp.MustCompile(`(?i)\b(24[ -]?bit|24-?(44|48|88|96|176|192)|hi-?res)\b`)
	reMP3    = regexp.MustCompile(`(?i)\bmp3\b`)
	reBitate = regexp.MustCompile(`(?i)\b(320|256|224|192|160|128)\s?(k|kbps|kbit)?\b|\bV0\b|\bV2\b`)
	reAAC    = regexp.MustCompile(`(?i)\b(aac|m4a)\b`)
	reOpus   = regexp.MustCompile(`(?i)\bopus\b`)
)

// GuessFormat reads the audio format from a release title.
func GuessFormat(title string) string {
	switch {
	case reFLAC.MatchString(title) && reHiRes.MatchString(title):
		return "FLAC 24-bit"
	case reFLAC.MatchString(title):
		return "FLAC"
	case reMP3.MatchString(title) || reBitate.MatchString(title):
		if m := reBitate.FindString(title); m != "" {
			m = strings.ToUpper(strings.TrimSpace(m))
			m = strings.TrimSuffix(strings.TrimSuffix(strings.TrimSuffix(m, "KBPS"), "KBIT"), "K")
			return "MP3 " + strings.TrimSpace(m)
		}
		return "MP3"
	case reAAC.MatchString(title):
		return "AAC"
	case reOpus.MatchString(title):
		return "Opus"
	}
	return ""
}
