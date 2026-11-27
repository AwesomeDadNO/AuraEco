package indexer

import (
	"context"
	"errors"
	"sort"
	"strings"
	"sync"
)

// Source is a place AMC can search for torrents.
type Source interface {
	Name() string
	Search(ctx context.Context, query string, limit int) ([]Release, error)
	// Magnet turns one of this source's hits into a magnet link.
	Magnet(ctx context.Context, r Release) (string, error)
}

// SearchAll asks every source at once and merges the hits, most seeders
// first, keeping one hit per torrent. It fails only when every source fails.
func SearchAll(ctx context.Context, sources []Source, query string, limit int) ([]Release, error) {
	if len(sources) == 0 {
		return nil, errors.New("ingen søkekilde er slått på")
	}
	results := make([][]Release, len(sources))
	errs := make([]error, len(sources))
	var wg sync.WaitGroup
	for i, s := range sources {
		wg.Add(1)
		go func() {
			defer wg.Done()
			results[i], errs[i] = s.Search(ctx, query, limit)
		}()
	}
	wg.Wait()

	var out []Release
	seen := map[string]bool{}
	failed := 0
	var msgs []string
	for i, rs := range results {
		if errs[i] != nil {
			failed++
			msgs = append(msgs, errs[i].Error())
			continue
		}
		for _, r := range rs {
			key := r.InfoHash
			if key == "" {
				key = r.ID
			}
			if seen[key] {
				continue
			}
			seen[key] = true
			out = append(out, r)
		}
	}
	if failed == len(sources) {
		return nil, errors.New(strings.Join(msgs, " "))
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].Seeders > out[j].Seeders })
	return out, nil
}

// MagnetFor resolves r with the source that found it.
func MagnetFor(ctx context.Context, sources []Source, r Release) (string, error) {
	if strings.HasPrefix(r.MagnetURL, "magnet:?") {
		return r.MagnetURL, nil
	}
	if isHash(r.InfoHash) {
		return MagnetFromHash(r.InfoHash, r.Title, nil), nil
	}
	for _, s := range sources {
		if s.Name() == r.Source {
			return s.Magnet(ctx, r)
		}
	}
	return "", errors.New("kilden " + r.Source + " er ikke lenger slått på")
}
