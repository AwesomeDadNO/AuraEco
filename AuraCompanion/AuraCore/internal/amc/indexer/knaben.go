package indexer

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

// KnabenAudioCategory is Knaben's top "Audio" category; its children
// (MP3, Lossless, ...) are included.
const KnabenAudioCategory = 1000000

// Knaben searches the public Knaben meta-indexer (https://knaben.org/api/v2),
// which collects many torrent sites. It needs no account or setup, which
// makes it AMC's default source.
type Knaben struct {
	BaseURL string // default https://api.knaben.org
	HTTP    *http.Client
}

func NewKnaben() *Knaben {
	return &Knaben{BaseURL: "https://api.knaben.org", HTTP: &http.Client{Timeout: 30 * time.Second}}
}

func (*Knaben) Name() string { return "Knaben" }

type knabenHit struct {
	ID         string    `json:"id"`
	Title      string    `json:"title"`
	Bytes      int64     `json:"bytes"`
	Hash       string    `json:"hash"`
	MagnetURL  *string   `json:"magnetUrl"`
	Seeders    int       `json:"seeders"`
	Peers      int       `json:"peers"`
	Tracker    string    `json:"tracker"`
	Details    string    `json:"details"`
	Date       time.Time `json:"date"`
	CategoryID []int     `json:"categoryId"`
}

// Search finds audio torrents matching query, most seeders first. Dead
// torrents (no seeders) and ones Knaben flags as unsafe are left out.
func (k *Knaben) Search(ctx context.Context, query string, limit int) ([]Release, error) {
	query = strings.TrimSpace(query)
	if query == "" {
		return nil, nil
	}
	if limit <= 0 || limit > 300 {
		limit = 100
	}
	q := url.Values{
		"q": {query},
		"c": {strconv.Itoa(KnabenAudioCategory)},
		"o": {"seeders"},
		"d": {"desc"},
		"s": {strconv.Itoa(limit)},
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, strings.TrimRight(k.BaseURL, "/")+"/v2/search?"+q.Encode(), nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/json")
	req.Header.Set("User-Agent", "AuraMusicCompanion/0.1")
	resp, err := k.HTTP.Do(req)
	if err != nil {
		return nil, fmt.Errorf("Knaben svarer ikke: %w", stripURLErr(err))
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 16<<20))
	if err != nil {
		return nil, fmt.Errorf("Knaben: %w", err)
	}
	if resp.StatusCode == http.StatusTooManyRequests {
		return nil, errors.New("Knaben får for mange søk akkurat nå. Prøv igjen om litt.")
	}
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("Knaben: HTTP %d", resp.StatusCode)
	}
	var r struct {
		Hits []knabenHit `json:"hits"`
	}
	if err := json.Unmarshal(body, &r); err != nil {
		return nil, errors.New("Knaben: uventet svar")
	}
	out := make([]Release, 0, len(r.Hits))
	for _, h := range r.Hits {
		hash := strings.ToLower(h.Hash)
		magnet := ""
		if h.MagnetURL != nil && strings.HasPrefix(*h.MagnetURL, "magnet:?") {
			magnet = *h.MagnetURL
		}
		if !isHash(hash) {
			if m := btihRe.FindStringSubmatch(magnet); m != nil {
				hash = strings.ToLower(m[1])
			}
		}
		if !isHash(hash) && magnet == "" {
			continue // nothing a debrid service could fetch
		}
		id := h.ID
		if id == "" {
			id = hash
		}
		out = append(out, Release{
			ID: "kn_" + id, Title: strings.TrimSpace(h.Title), Indexer: h.Tracker, Source: k.Name(),
			Size: h.Bytes, Seeders: h.Seeders, Leechers: max(h.Peers-h.Seeders, 0),
			Format: GuessFormat(h.Title), PublishedAt: h.Date, InfoURL: h.Details,
			MagnetURL: magnet, InfoHash: hash,
		})
	}
	return out, nil
}

// Magnet returns the hit's magnet link (Knaben hits always carry one or
// an info hash).
func (k *Knaben) Magnet(_ context.Context, r Release) (string, error) {
	if strings.HasPrefix(r.MagnetURL, "magnet:?") {
		return r.MagnetURL, nil
	}
	if isHash(r.InfoHash) {
		return MagnetFromHash(r.InfoHash, r.Title, nil), nil
	}
	return "", errors.New("treffet har ingen magnetlenke")
}

// stripURLErr keeps request URLs out of error text.
func stripURLErr(err error) error {
	var ue *url.Error
	if errors.As(err, &ue) {
		return ue.Err
	}
	return err
}
