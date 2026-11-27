package indexer

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"
)

// Slskd is a client for a Slskd daemon instance (Soulseek API).
type Slskd struct {
	BaseURL string
	APIKey  string
	HTTP    *http.Client
}

func NewSlskd(baseURL, apiKey string) *Slskd {
	return &Slskd{
		BaseURL: strings.TrimRight(strings.TrimSpace(baseURL), "/"),
		APIKey:  strings.TrimSpace(apiKey),
		HTTP:    &http.Client{Timeout: 30 * time.Second},
	}
}

func (*Slskd) Name() string { return "Slskd" }

// SlskdFileRef is stored inside Release.DownloadURL or ID for Slskd downloads.
type SlskdFileRef struct {
	Username string `json:"username"`
	Filename string `json:"filename"`
	Size     int64  `json:"size"`
}

type slskdSearchResp struct {
	ID        string `json:"id"`
	IsComplete bool   `json:"isComplete"`
}

type slskdResponse struct {
	Username string      `json:"username"`
	Files    []slskdFile `json:"files"`
}

type slskdFile struct {
	Filename   string `json:"filename"`
	Size       int64  `json:"size"`
	BitRate    int    `json:"bitRate"`
	SampleRate int    `json:"sampleRate"`
	Extension  string `json:"extension"`
}

func (s *Slskd) request(ctx context.Context, method, path string, body any, out any) error {
	if s.BaseURL == "" {
		return errors.New("Slskd er ikke satt opp.")
	}
	u := s.BaseURL + path
	var bodyReader io.Reader
	if body != nil {
		b, err := json.Marshal(body)
		if err != nil {
			return err
		}
		bodyReader = bytes.NewReader(b)
	}
	req, err := http.NewRequestWithContext(ctx, method, u, bodyReader)
	if err != nil {
		return err
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if s.APIKey != "" {
		req.Header.Set("X-API-Key", s.APIKey)
	}
	req.Header.Set("Accept", "application/json")
	resp, err := s.HTTP.Do(req)
	if err != nil {
		return fmt.Errorf("Slskd svarer ikke: %w", err)
	}
	defer resp.Body.Close()
	respBody, err := io.ReadAll(io.LimitReader(resp.Body, 16<<20))
	if err != nil {
		return fmt.Errorf("Slskd: %w", err)
	}
	if resp.StatusCode >= 300 {
		if resp.StatusCode == http.StatusUnauthorized || resp.StatusCode == http.StatusForbidden {
			return errors.New("Slskd avviste API-nøkkelen.")
		}
		return fmt.Errorf("Slskd: HTTP %d", resp.StatusCode)
	}
	if out != nil && len(respBody) > 0 {
		if err := json.Unmarshal(respBody, out); err != nil {
			return fmt.Errorf("Slskd: uventet svar: %w", err)
		}
	}
	return nil
}

// Status checks if Slskd API responds.
func (s *Slskd) Status(ctx context.Context) (version string, err error) {
	var st struct {
		Version string `json:"version"`
	}
	if err := s.request(ctx, http.MethodGet, "/api/v1/system/status", nil, &st); err != nil {
		return "", err
	}
	return st.Version, nil
}

// Search initiates a search on Soulseek via Slskd and fetches results.
func (s *Slskd) Search(ctx context.Context, query string, limit int) ([]Release, error) {
	query = strings.TrimSpace(query)
	if query == "" {
		return nil, nil
	}
	if limit <= 0 {
		limit = 50
	}

	// 1. Post search request
	var initResp slskdSearchResp
	err := s.request(ctx, http.MethodPost, "/api/v1/searches", map[string]any{"searchText": query}, &initResp)
	if err != nil {
		return nil, err
	}

	// 2. Poll for initial responses (wait up to 3 seconds for fast peer responses)
	searchID := initResp.ID
	time.Sleep(1500 * time.Millisecond)

	var responses []slskdResponse
	if err := s.request(ctx, http.MethodGet, "/api/v1/searches/"+url.PathEscape(searchID)+"/responses", nil, &responses); err != nil {
		return nil, err
	}

	var out []Release
	for _, r := range responses {
		for _, f := range r.Files {
			ext := strings.ToLower(strings.TrimPrefix(filepath.Ext(f.Filename), "."))
			if ext != "flac" && ext != "wav" && ext != "mp3" && ext != "m4a" && ext != "aac" {
				continue
			}
			title := filepath.Base(f.Filename)
			format := strings.ToUpper(ext)
			if f.BitRate > 0 && format == "MP3" {
				format = fmt.Sprintf("MP3 %d", f.BitRate)
			}

			ref := SlskdFileRef{Username: r.Username, Filename: f.Filename, Size: f.Size}
			refBytes, _ := json.Marshal(ref)

			out = append(out, Release{
				ID:          "slsk_" + strconv.FormatInt(f.Size, 10) + "_" + hashString(f.Filename),
				Title:       title,
				Indexer:     "Soulseek (" + r.Username + ")",
				Source:      s.Name(),
				Size:        f.Size,
				Seeders:     1,
				Format:      format,
				PublishedAt: time.Now(),
				DownloadURL: string(refBytes),
			})
			if len(out) >= limit {
				break
			}
		}
		if len(out) >= limit {
			break
		}
	}

	sort.SliceStable(out, func(i, j int) bool {
		// Prefer FLAC/WAV over MP3
		return formatScore(out[i].Format) > formatScore(out[j].Format)
	})

	return out, nil
}

// Magnet encodes the Slskd file reference.
func (s *Slskd) Magnet(_ context.Context, r Release) (string, error) {
	if r.DownloadURL != "" {
		return "slskd://" + url.QueryEscape(r.DownloadURL), nil
	}
	return "", errors.New("mangler Soulseek-filreferanse")
}

// DownloadFile sends a download request to Slskd for a given username & file.
func (s *Slskd) DownloadFile(ctx context.Context, ref SlskdFileRef) error {
	path := "/api/v1/transfers/downloads/" + url.PathEscape(ref.Username)
	body := []map[string]any{
		{"filename": ref.Filename, "size": ref.Size},
	}
	return s.request(ctx, http.MethodPost, path, body, nil)
}

func formatScore(fmtStr string) int {
	f := strings.ToUpper(fmtStr)
	switch {
	case strings.Contains(f, "FLAC"):
		return 100
	case strings.Contains(f, "WAV"):
		return 90
	case strings.Contains(f, "320"):
		return 80
	case strings.Contains(f, "MP3"):
		return 70
	default:
		return 50
	}
}

func hashString(s string) string {
	var h uint32 = 2166136261
	for i := 0; i < len(s); i++ {
		h ^= uint32(s[i])
		h *= 16777619
	}
	return fmt.Sprintf("%x", h)
}
