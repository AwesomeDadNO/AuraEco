package media

// TMDB (themoviedb.org) for posters, descriptions, cast and episode names, with the admin's own API key.
// Only titles and years are sent. Results are kept on disk so a library is looked up once.
// TMDB asks apps to say: "This product uses the TMDB API but is not endorsed or certified by TMDB."

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"
)

var tmdbBase = "https://api.themoviedb.org/3"
var tmdbImages = "https://image.tmdb.org/t/p/"

// Meta is what TMDB says about a film or series.
type Meta struct {
	TMDBID   int      `json:"tmdb_id"`
	Title    string   `json:"title"`
	Original string   `json:"original_title,omitempty"`
	Year     int      `json:"year,omitempty"`
	Overview string   `json:"overview,omitempty"`
	Tagline  string   `json:"tagline,omitempty"`
	Genres   []string `json:"genres,omitempty"`
	Runtime  int      `json:"runtime,omitempty"` // minutes
	Rating   float64  `json:"rating,omitempty"`
	Poster   string   `json:"-"` // TMDB image paths
	Backdrop string   `json:"-"`
	Cast     []string `json:"cast,omitempty"`
	Seasons  int      `json:"seasons,omitempty"`
	// Age ratings by country ("NO": "12", "US": "PG-13"); Rated is false for entries cached before ratings.
	Ratings map[string]string `json:"ratings,omitempty"`
	Rated   bool              `json:"rated,omitempty"`
}

// EpisodeMeta is one episode's name and description.
type EpisodeMeta struct {
	Name     string `json:"name,omitempty"`
	Overview string `json:"overview,omitempty"`
	AirDate  string `json:"air_date,omitempty"`
	Still    string `json:"-"`
	Runtime  int    `json:"runtime,omitempty"`
}

// metaEntry is a cached lookup; NotFound entries are retried after a week.
type metaEntry struct {
	Meta     *Meta                   `json:"meta,omitempty"`
	Episodes map[string]*EpisodeMeta `json:"episodes,omitempty"` // "s1e2"
	NotFound bool                    `json:"not_found,omitempty"`
	At       time.Time               `json:"at"`
}

type tmdb struct {
	client *http.Client
	path   string

	mu    sync.Mutex
	cache map[string]*metaEntry // "movie:<fold>:<year>", "movie#<id>", "tv:<fold>", "tv#<id>", "tv#<id>/s<n>"
	dirty bool
}

func newTMDB(dataDir string) *tmdb {
	t := &tmdb{client: &http.Client{Timeout: 15 * time.Second}, cache: map[string]*metaEntry{}}
	if dataDir != "" {
		t.path = filepath.Join(dataDir, "tmdb-cache.json")
		if b, err := os.ReadFile(t.path); err == nil {
			_ = json.Unmarshal(b, &t.cache)
		}
	}
	return t
}

func (t *tmdb) save() {
	t.mu.Lock()
	if !t.dirty || t.path == "" {
		t.mu.Unlock()
		return
	}
	b, err := json.Marshal(t.cache)
	t.dirty = false
	t.mu.Unlock()
	if err == nil {
		tmp := t.path + ".tmp"
		if os.WriteFile(tmp, b, 0o600) == nil {
			_ = os.Rename(tmp, t.path)
		}
	}
}

func (t *tmdb) get(key string) *metaEntry {
	t.mu.Lock()
	defer t.mu.Unlock()
	return t.cache[key]
}

func (t *tmdb) put(key string, e *metaEntry) {
	t.mu.Lock()
	e.At = time.Now().UTC()
	t.cache[key] = e
	t.dirty = true
	t.mu.Unlock()
}

// fresh reports whether a cached entry can be used: found ones always, not-found ones for a week.
func fresh(e *metaEntry) bool {
	return e != nil && (!e.NotFound || time.Since(e.At) < 7*24*time.Hour)
}

var errNoKey = errors.New("no TMDB key")

func (t *tmdb) call(ctx context.Context, key, lang, path string, q url.Values, out any) error {
	if key == "" {
		return errNoKey
	}
	if q == nil {
		q = url.Values{}
	}
	if lang != "" {
		q.Set("language", lang)
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, tmdbBase+path, nil)
	if err != nil {
		return err
	}
	// A v4 read access token is a long JWT; a v3 key is 32 hex characters.
	if strings.HasPrefix(key, "eyJ") {
		req.Header.Set("Authorization", "Bearer "+key)
	} else {
		q.Set("api_key", key)
	}
	req.URL.RawQuery = q.Encode()
	req.Header.Set("Accept", "application/json")
	for attempt := 0; ; attempt++ {
		res, err := t.client.Do(req)
		if err != nil {
			return err
		}
		if res.StatusCode == http.StatusTooManyRequests && attempt < 3 {
			res.Body.Close()
			select {
			case <-ctx.Done():
				return ctx.Err()
			case <-time.After(time.Duration(attempt+1) * 2 * time.Second):
			}
			continue
		}
		defer res.Body.Close()
		switch res.StatusCode {
		case http.StatusOK:
			return json.NewDecoder(io.LimitReader(res.Body, 4<<20)).Decode(out)
		case http.StatusUnauthorized:
			return errors.New("TMDB did not accept the API key")
		case http.StatusNotFound:
			return errNotFound
		default:
			return fmt.Errorf("TMDB answered %s", res.Status)
		}
	}
}

var errNotFound = errors.New("not found")

type tmdbResult struct {
	ID            int     `json:"id"`
	Title         string  `json:"title"`
	Name          string  `json:"name"`
	OriginalTitle string  `json:"original_title"`
	OriginalName  string  `json:"original_name"`
	ReleaseDate   string  `json:"release_date"`
	FirstAirDate  string  `json:"first_air_date"`
	Overview      string  `json:"overview"`
	PosterPath    string  `json:"poster_path"`
	BackdropPath  string  `json:"backdrop_path"`
	VoteAverage   float64 `json:"vote_average"`
	Popularity    float64 `json:"popularity"`
}

func yearOf(date string) int {
	if len(date) >= 4 {
		y, _ := strconv.Atoi(date[:4])
		return y
	}
	return 0
}

// pick chooses the search result that best matches title and year: same name and year first, then the
// same name, then a year within one, then TMDB's own order.
func pick(results []tmdbResult, title string, year int) *tmdbResult {
	best, bestScore := -1, -1
	for i, r := range results {
		name, orig, ry := r.Title+r.Name, r.OriginalTitle+r.OriginalName, yearOf(r.ReleaseDate+r.FirstAirDate)
		score := 0
		if fold(name) == fold(title) || fold(orig) == fold(title) {
			score += 4
		}
		switch {
		case year > 0 && ry == year:
			score += 3
		case year > 0 && (ry == year-1 || ry == year+1):
			score += 1
		case year > 0:
			score -= 2
		}
		if i < 3 {
			score += 3 - i
		}
		if score > bestScore {
			best, bestScore = i, score
		}
	}
	if best < 0 || bestScore < 2 {
		return nil
	}
	return &results[best]
}

// movie finds a film by id (from .nfo or a correction) or by title and year.
func (t *tmdb) movie(ctx context.Context, key, lang, title string, year, id int) (*Meta, error) {
	ck := "movie:" + movieKey(title, year)
	if id > 0 {
		ck = "movie#" + strconv.Itoa(id)
	}
	if e := t.get(ck); fresh(e) && (e.Meta == nil || e.Meta.Rated) {
		return e.Meta, nil
	}
	if id == 0 {
		var res struct {
			Results []tmdbResult `json:"results"`
		}
		q := url.Values{"query": {title}, "include_adult": {"false"}}
		if year > 0 {
			q.Set("year", strconv.Itoa(year))
		}
		if err := t.call(ctx, key, lang, "/search/movie", q, &res); err != nil {
			return nil, err
		}
		if len(res.Results) == 0 && year > 0 {
			q.Del("year")
			if err := t.call(ctx, key, lang, "/search/movie", q, &res); err != nil {
				return nil, err
			}
		}
		r := pick(res.Results, title, year)
		if r == nil {
			t.put(ck, &metaEntry{NotFound: true})
			return nil, nil
		}
		id = r.ID
	}
	var d struct {
		tmdbResult
		Tagline string `json:"tagline"`
		Runtime int    `json:"runtime"`
		Genres  []struct {
			Name string `json:"name"`
		} `json:"genres"`
		Credits struct {
			Cast []struct {
				Name string `json:"name"`
			} `json:"cast"`
		} `json:"credits"`
		ReleaseDates struct {
			Results []struct {
				Country string `json:"iso_3166_1"`
				Dates   []struct {
					Certification string `json:"certification"`
				} `json:"release_dates"`
			} `json:"results"`
		} `json:"release_dates"`
	}
	if err := t.call(ctx, key, lang, "/movie/"+strconv.Itoa(id), url.Values{"append_to_response": {"credits,release_dates"}}, &d); err != nil {
		if errors.Is(err, errNotFound) {
			t.put(ck, &metaEntry{NotFound: true})
			return nil, nil
		}
		return nil, err
	}
	m := &Meta{TMDBID: d.ID, Title: d.Title, Original: d.OriginalTitle, Year: yearOf(d.ReleaseDate), Overview: d.Overview, Tagline: d.Tagline,
		Runtime: d.Runtime, Rating: d.VoteAverage, Poster: d.PosterPath, Backdrop: d.BackdropPath, Ratings: map[string]string{}, Rated: true}
	for _, r := range d.ReleaseDates.Results {
		for _, rd := range r.Dates {
			if c := strings.TrimSpace(rd.Certification); c != "" && keepRating(r.Country) {
				m.Ratings[r.Country] = c
				break
			}
		}
	}
	for _, g := range d.Genres {
		m.Genres = append(m.Genres, g.Name)
	}
	for i, c := range d.Credits.Cast {
		if i == 8 {
			break
		}
		m.Cast = append(m.Cast, c.Name)
	}
	if m.Overview == "" && lang != "" && lang != "en-US" {
		var en tmdbResult
		if t.call(ctx, key, "en-US", "/movie/"+strconv.Itoa(id), nil, &en) == nil {
			m.Overview = en.Overview
		}
	}
	t.put(ck, &metaEntry{Meta: m})
	if !strings.HasPrefix(ck, "movie#") {
		t.put("movie#"+strconv.Itoa(id), &metaEntry{Meta: m})
	}
	return m, nil
}

// show finds a series by id or by name (and year, when the name carries one).
func (t *tmdb) show(ctx context.Context, key, lang, title string, year, id int) (*Meta, error) {
	ck := "tv:" + showKey(title)
	if id > 0 {
		ck = "tv#" + strconv.Itoa(id)
	}
	if e := t.get(ck); fresh(e) && (e.Meta == nil || e.Meta.Rated) {
		return e.Meta, nil
	}
	if id == 0 {
		var res struct {
			Results []tmdbResult `json:"results"`
		}
		q := url.Values{"query": {title}, "include_adult": {"false"}}
		if year > 0 {
			q.Set("first_air_date_year", strconv.Itoa(year))
		}
		if err := t.call(ctx, key, lang, "/search/tv", q, &res); err != nil {
			return nil, err
		}
		r := pick(res.Results, title, year)
		if r == nil {
			t.put(ck, &metaEntry{NotFound: true})
			return nil, nil
		}
		id = r.ID
	}
	var d struct {
		tmdbResult
		Seasons int `json:"number_of_seasons"`
		Genres  []struct {
			Name string `json:"name"`
		} `json:"genres"`
		Credits struct {
			Cast []struct {
				Name string `json:"name"`
			} `json:"cast"`
		} `json:"aggregate_credits"`
		ContentRatings struct {
			Results []struct {
				Country string `json:"iso_3166_1"`
				Rating  string `json:"rating"`
			} `json:"results"`
		} `json:"content_ratings"`
	}
	if err := t.call(ctx, key, lang, "/tv/"+strconv.Itoa(id), url.Values{"append_to_response": {"aggregate_credits,content_ratings"}}, &d); err != nil {
		if errors.Is(err, errNotFound) {
			t.put(ck, &metaEntry{NotFound: true})
			return nil, nil
		}
		return nil, err
	}
	m := &Meta{TMDBID: d.ID, Title: d.Name, Original: d.OriginalName, Year: yearOf(d.FirstAirDate), Overview: d.Overview,
		Rating: d.VoteAverage, Poster: d.PosterPath, Backdrop: d.BackdropPath, Seasons: d.Seasons, Ratings: map[string]string{}, Rated: true}
	for _, r := range d.ContentRatings.Results {
		if c := strings.TrimSpace(r.Rating); c != "" && keepRating(r.Country) {
			m.Ratings[r.Country] = c
		}
	}
	for _, g := range d.Genres {
		m.Genres = append(m.Genres, g.Name)
	}
	for i, c := range d.Credits.Cast {
		if i == 8 {
			break
		}
		m.Cast = append(m.Cast, c.Name)
	}
	t.put(ck, &metaEntry{Meta: m})
	return m, nil
}

// season fetches the episode names of one season.
func (t *tmdb) season(ctx context.Context, key, lang string, id, season int) (map[string]*EpisodeMeta, error) {
	ck := fmt.Sprintf("tv#%d/s%d", id, season)
	if e := t.get(ck); fresh(e) {
		return e.Episodes, nil
	}
	var d struct {
		Episodes []struct {
			Number   int    `json:"episode_number"`
			Name     string `json:"name"`
			Overview string `json:"overview"`
			AirDate  string `json:"air_date"`
			Still    string `json:"still_path"`
			Runtime  int    `json:"runtime"`
		} `json:"episodes"`
	}
	if err := t.call(ctx, key, lang, fmt.Sprintf("/tv/%d/season/%d", id, season), nil, &d); err != nil {
		if errors.Is(err, errNotFound) {
			t.put(ck, &metaEntry{NotFound: true})
			return nil, nil
		}
		return nil, err
	}
	eps := map[string]*EpisodeMeta{}
	for _, e := range d.Episodes {
		eps[fmt.Sprintf("s%de%d", season, e.Number)] = &EpisodeMeta{Name: e.Name, Overview: e.Overview, AirDate: e.AirDate, Still: e.Still, Runtime: e.Runtime}
	}
	t.put(ck, &metaEntry{Episodes: eps})
	return eps, nil
}

// cachedMovie / cachedShow / cachedEpisode answer from the cache only (no network): used when building views.
func (t *tmdb) cachedMovie(m *MovieGroup) (*Meta, bool) {
	ck := "movie:" + movieKey(m.Title, m.Year)
	if m.TMDBID > 0 {
		ck = "movie#" + strconv.Itoa(m.TMDBID)
	}
	e := t.get(ck)
	if e == nil || (e.Meta != nil && !e.Meta.Rated) {
		return e.metaOrNil(), e != nil && e.Meta == nil
	}
	return e.Meta, true
}

func (t *tmdb) cachedShow(s *ShowGroup) (*Meta, bool) {
	ck := "tv:" + showKey(s.Title)
	if s.TMDBID > 0 {
		ck = "tv#" + strconv.Itoa(s.TMDBID)
	}
	e := t.get(ck)
	if e == nil || (e.Meta != nil && !e.Meta.Rated) {
		return e.metaOrNil(), e != nil && e.Meta == nil
	}
	return e.Meta, true
}

func (t *tmdb) cachedEpisode(showID, season, episode int) *EpisodeMeta {
	e := t.get(fmt.Sprintf("tv#%d/s%d", showID, season))
	if e == nil {
		return nil
	}
	return e.Episodes[fmt.Sprintf("s%de%d", season, episode)]
}

// image fetches a TMDB picture once and keeps it in dir.
func (t *tmdb) image(ctx context.Context, dir, size, path string) (string, error) {
	if path == "" || strings.Contains(path, "..") || !strings.HasPrefix(path, "/") {
		return "", errNotFound
	}
	local := filepath.Join(dir, size, filepath.Base(path))
	if _, err := os.Stat(local); err == nil {
		return local, nil
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, tmdbImages+size+path, nil)
	if err != nil {
		return "", err
	}
	res, err := t.client.Do(req)
	if err != nil {
		return "", err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return "", fmt.Errorf("TMDB image: %s", res.Status)
	}
	if err := os.MkdirAll(filepath.Dir(local), 0o755); err != nil {
		return "", err
	}
	tmp, err := os.CreateTemp(filepath.Dir(local), ".img-*")
	if err != nil {
		return "", err
	}
	_, err = io.Copy(tmp, io.LimitReader(res.Body, 8<<20))
	tmp.Close()
	if err != nil {
		os.Remove(tmp.Name())
		return "", err
	}
	return local, os.Rename(tmp.Name(), local)
}

// metaOrNil lets views keep showing an entry cached before ratings while it is fetched again.
func (e *metaEntry) metaOrNil() *Meta {
	if e == nil {
		return nil
	}
	return e.Meta
}

// keepRating keeps the ratings AuraCore uses: the Nordic countries, the big European ones and the US
// (the fallback), so the cache stays small.
func keepRating(country string) bool {
	switch country {
	case "NO", "SE", "DK", "FI", "DE", "GB", "FR", "NL", "ES", "PT", "PL", "US":
		return true
	}
	return false
}

// AgeLimit is the age a rating allows (0 for all ages), in the given country with the US as fallback.
// ok is false when the film or series has no rating AuraCore understands.
func (m *Meta) AgeLimit(country string) (int, bool) {
	if m == nil {
		return 0, false
	}
	for _, c := range []string{strings.ToUpper(country), "US"} {
		if age, ok := parseRating(m.Ratings[c]); ok {
			return age, true
		}
	}
	return 0, false
}

func parseRating(r string) (int, bool) {
	r = strings.ToUpper(strings.TrimSpace(r))
	switch r {
	case "":
		return 0, false
	case "A", "U", "G", "L", "TV-Y", "TV-G", "AL", "T", "ALLE", "BTL", "TP", "0", "NR":
		if r == "NR" {
			return 0, false
		}
		return 0, true
	case "PG", "TV-Y7", "TV-Y7-FV":
		return 7, true
	case "TV-PG":
		return 10, true
	case "PG-13":
		return 13, true
	case "TV-14":
		return 14, true
	case "R", "TV-MA":
		return 17, true
	case "NC-17", "X", "R18":
		return 18, true
	}
	n := 0
	for i, c := range r {
		if c >= '0' && c <= '9' {
			for _, d := range r[i:] {
				if d < '0' || d > '9' {
					break
				}
				n = n*10 + int(d-'0')
			}
			return n, n <= 21
		}
	}
	return 0, false
}
