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
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"time"

	"github.com/kkdai/youtube/v2"
)

// YtDlp is a client for extracting audio using native Go client, yt-dlp binary, or Cobalt API.
type YtDlp struct {
	BinaryPath  string // default "yt-dlp"
	AudioFormat string // "flac", "wav", "mp3"
	CobaltURL   string // optional Cobalt REST API
	HTTP        *http.Client
}

func NewYtDlp(binaryPath, audioFormat, cobaltURL string) *YtDlp {
	if binaryPath == "" {
		binaryPath = "yt-dlp"
	}
	if audioFormat == "" {
		audioFormat = "mp3"
	}
	return &YtDlp{
		BinaryPath:  binaryPath,
		AudioFormat: strings.ToLower(audioFormat),
		CobaltURL:   strings.TrimRight(strings.TrimSpace(cobaltURL), "/"),
		HTTP:        &http.Client{Timeout: 60 * time.Second},
	}
}

func (*YtDlp) Name() string { return "YouTube" }

type ytDlpDump struct {
	ID         string      `json:"id"`
	Title      string      `json:"title"`
	Uploader   string      `json:"uploader"`
	Duration   float64     `json:"duration"`
	WebpageURL string      `json:"webpage_url"`
	Entries    []ytDlpDump `json:"entries"`
}

type pipedSearchHit struct {
	URL      string `json:"url"`
	Title    string `json:"title"`
	Uploader string `json:"uploaderName"`
	Duration int64  `json:"duration"`
}

type pipedSearchResp struct {
	Items []pipedSearchHit `json:"items"`
}

func (y *YtDlp) findBinary() (string, bool) {
	bin := resolveYtDlpBinary(y.BinaryPath)
	cmd := exec.Command(bin, "--version")
	if out, err := cmd.Output(); err == nil && len(out) > 0 {
		return bin, true
	}
	return "", false
}

func resolveYtDlpBinary(userPath string) string {
	userPath = strings.TrimSpace(userPath)
	if userPath != "" {
		if p, err := exec.LookPath(userPath); err == nil {
			return p
		}
		if _, err := os.Stat(userPath); err == nil {
			return userPath
		}
	}
	if p, err := exec.LookPath("yt-dlp"); err == nil {
		return p
	}
	candidates := []string{
		"/opt/homebrew/bin/yt-dlp",
		"/usr/local/bin/yt-dlp",
		"/usr/bin/yt-dlp",
		filepath.Join(os.Getenv("HOME"), ".local", "bin", "yt-dlp"),
	}
	for _, c := range candidates {
		if _, err := os.Stat(c); err == nil {
			return c
		}
	}
	return "yt-dlp"
}

// Status checks if YouTube audio downloading is ready.
func (y *YtDlp) Status(ctx context.Context) (string, error) {
	if y.CobaltURL != "" {
		req, err := http.NewRequestWithContext(ctx, http.MethodGet, y.CobaltURL, nil)
		if err == nil {
			resp, err := y.HTTP.Do(req)
			if err == nil {
				resp.Body.Close()
				return "Cobalt API (" + y.CobaltURL + ")", nil
			}
		}
	}

	// Check if CLI is installed
	if bin, ok := y.findBinary(); ok {
		cmd := exec.CommandContext(ctx, bin, "--version")
		out, err := cmd.Output()
		if err == nil && len(out) > 0 {
			return "yt-dlp CLI (" + strings.TrimSpace(string(out)) + ")", nil
		}
	}

	// Default: Native Go client is always ready
	return "Innebygd YouTube-nedlaster (Go Native)", nil
}

// Search queries YouTube for audio tracks via yt-dlp or Piped API fallback.
func (y *YtDlp) Search(ctx context.Context, query string, limit int) ([]Release, error) {
	query = strings.TrimSpace(query)
	if query == "" {
		return nil, nil
	}
	if limit <= 0 || limit > 20 {
		limit = 10
	}

	// 1. Try yt-dlp CLI if available on the system
	if bin, ok := y.findBinary(); ok {
		searchQuery := fmt.Sprintf("ytsearch%d:%s", limit, query)
		cmd := exec.CommandContext(ctx, bin, "--flat-playlist", "--dump-single-json", searchQuery)
		var stdout bytes.Buffer
		cmd.Stdout = &stdout
		if err := cmd.Run(); err == nil {
			var dump ytDlpDump
			if err := json.Unmarshal(stdout.Bytes(), &dump); err == nil {
				entries := dump.Entries
				if len(entries) == 0 && dump.ID != "" {
					entries = []ytDlpDump{dump}
				}
				out := make([]Release, 0, len(entries))
				for _, e := range entries {
					videoURL := e.WebpageURL
					if videoURL == "" && e.ID != "" {
						videoURL = "https://www.youtube.com/watch?v=" + e.ID
					}
					if videoURL == "" {
						continue
					}
					out = append(out, Release{
						ID:          "yt_" + e.ID,
						Title:       e.Title,
						Indexer:     "YouTube (" + e.Uploader + ")",
						Source:      y.Name(),
						Size:        int64(e.Duration * 320000 / 8),
						Seeders:     10, // secondary priority compared to FLAC/Soulseek
						Format:      strings.ToUpper(y.AudioFormat),
						PublishedAt: time.Now(),
						DownloadURL: videoURL,
					})
				}
				if len(out) > 0 {
					return out, nil
				}
			}
		}
	}

	// 2. Native YouTube API Search
	return y.searchViaYouTubeAPI(ctx, query, limit)
}

func (y *YtDlp) searchViaYouTubeAPI(ctx context.Context, query string, limit int) ([]Release, error) {
	reqBody := map[string]any{
		"context": map[string]any{
			"client": map[string]any{
				"clientName":    "WEB",
				"clientVersion": "2.20240101.00.00",
			},
		},
		"query": query,
	}
	bodyBytes, _ := json.Marshal(reqBody)
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, "https://www.youtube.com/youtubei/v1/search", bytes.NewReader(bodyBytes))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")

	resp, err := y.HTTP.Do(req)
	if err != nil {
		return nil, fmt.Errorf("YouTube søk feilet: %w", err)
	}
	defer resp.Body.Close()

	respBytes, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, fmt.Errorf("kunne ikke lese YouTube-svar: %w", err)
	}

	var raw map[string]any
	if err := json.Unmarshal(respBytes, &raw); err != nil {
		return nil, fmt.Errorf("YouTube-svar var ikke gyldig JSON: %w", err)
	}

	fmtName := strings.ToUpper(y.AudioFormat)
	if fmtName == "" {
		fmtName = "MP3"
	}

	var out []Release
	extractVideos(raw, &out, y.Name(), fmtName, limit)
	return out, nil
}

func extractVideos(node any, out *[]Release, sourceName, format string, limit int) {
	if len(*out) >= limit {
		return
	}
	switch v := node.(type) {
	case map[string]any:
		if vr, ok := v["videoRenderer"].(map[string]any); ok {
			videoID, _ := vr["videoId"].(string)
			if videoID != "" {
				title := extractText(vr["title"])
				uploader := extractText(vr["ownerText"])
				if uploader == "" {
					uploader = extractText(vr["longBylineText"])
				}
				if title != "" {
					videoURL := "https://www.youtube.com/watch?v=" + videoID
					*out = append(*out, Release{
						ID:          "yt_" + videoID,
						Title:       title,
						Indexer:     "YouTube (" + uploader + ")",
						Source:      sourceName,
						Size:        20 * 1024 * 1024,
						Seeders:     10, // secondary priority compared to FLAC/Soulseek
						Format:      format,
						PublishedAt: time.Now(),
						DownloadURL: videoURL,
					})
				}
			}
			return
		}
		for _, val := range v {
			extractVideos(val, out, sourceName, format, limit)
		}
	case []any:
		for _, elem := range v {
			extractVideos(elem, out, sourceName, format, limit)
		}
	}
}

func extractText(v any) string {
	if m, ok := v.(map[string]any); ok {
		if st, ok := m["simpleText"].(string); ok && st != "" {
			return st
		}
		if runs, ok := m["runs"].([]any); ok {
			var sb strings.Builder
			for _, r := range runs {
				if rm, ok := r.(map[string]any); ok {
					if t, ok := rm["text"].(string); ok {
						sb.WriteString(t)
					}
				}
			}
			return sb.String()
		}
	}
	return ""
}

// Magnet encodes the YouTube URL.
func (y *YtDlp) Magnet(_ context.Context, r Release) (string, error) {
	if r.DownloadURL != "" {
		return "ytdlp://" + url.QueryEscape(r.DownloadURL), nil
	}
	return "", errors.New("mangler YouTube-nettadresse")
}

// DownloadAudio extracts audio from videoURL into targetDir using Cobalt, yt-dlp, or native Go library.
func (y *YtDlp) DownloadAudio(ctx context.Context, videoURL, targetDir string) (string, error) {
	if y.CobaltURL != "" {
		return y.downloadViaCobalt(ctx, videoURL, targetDir)
	}
	if bin, ok := y.findBinary(); ok {
		return y.downloadViaYtDlp(ctx, bin, videoURL, targetDir)
	}
	return y.downloadViaNativeGo(ctx, videoURL, targetDir)
}

func (y *YtDlp) downloadViaYtDlp(ctx context.Context, binaryPath, videoURL, targetDir string) (string, error) {
	if err := os.MkdirAll(targetDir, 0o755); err != nil {
		return "", err
	}

	outputTemplate := filepath.Join(targetDir, "%(title)s.%(ext)s")

	args := []string{
		"-f", "ba/b",
		"--extractor-args", "youtube:player_client=mweb,android",
		"--no-playlist",
		"-o", outputTemplate,
		videoURL,
	}

	cmd := exec.CommandContext(ctx, binaryPath, args...)
	var stderr bytes.Buffer
	cmd.Stderr = &stderr
	if err := cmd.Run(); err != nil {
		return "", fmt.Errorf("yt-dlp nedlasting feilet: %w (%s)", err, stderr.String())
	}
	return targetDir, nil
}

func (y *YtDlp) downloadViaNativeGo(ctx context.Context, videoURL, targetDir string) (string, error) {
	if err := os.MkdirAll(targetDir, 0o755); err != nil {
		return "", err
	}

	videoID := videoURL
	if u, err := url.Parse(videoURL); err == nil {
		if v := u.Query().Get("v"); v != "" {
			videoID = v
		}
	}

	httpClient := &http.Client{
		Timeout:   60 * time.Second,
		Transport: ytTransport{},
	}

	client := youtube.Client{HTTPClient: httpClient}
	video, err := client.GetVideoContext(ctx, videoID)
	if err != nil {
		return "", fmt.Errorf("innebygd YouTube-klient feilet: %w", err)
	}

	formats := video.Formats.Type("audio")
	if len(formats) == 0 {
		formats = video.Formats
	}
	if len(formats) == 0 {
		return "", errors.New("fant ingen lydstrøm for denne YouTube-videoen")
	}

	formats.Sort()

	var lastErr error
	for _, fmtItem := range formats {
		f := fmtItem
		stream, _, err := client.GetStreamContext(ctx, video, &f)
		if err != nil {
			lastErr = err
			continue
		}

		ext := "m4a"
		if strings.Contains(f.MimeType, "mp3") {
			ext = "mp3"
		} else if strings.Contains(f.MimeType, "webm") || strings.Contains(f.MimeType, "opus") {
			ext = "opus"
		}

		title := cleanTitle(video.Title)
		if title == "" {
			title = video.ID
		}
		outPath := filepath.Join(targetDir, title+"."+ext)
		outFile, err := os.Create(outPath)
		if err != nil {
			stream.Close()
			lastErr = err
			continue
		}

		buf := make([]byte, 256<<10)
		n, copyErr := io.CopyBuffer(outFile, stream, buf)
		outFile.Close()
		stream.Close()

		if copyErr != nil || n == 0 {
			os.Remove(outPath)
			if copyErr != nil {
				lastErr = copyErr
			} else {
				lastErr = errors.New("kopierte 0 byte")
			}
			continue
		}

		return targetDir, nil
	}

	if lastErr != nil {
		if strings.Contains(lastErr.Error(), "403") {
			return "", errors.New("YouTube blokkerte direkte nedlasting for dette sporet (403 Forbidden). Prøv å laste ned fra Soulseek/Knaben, eller oppgi Cobalt URL under innstillinger.")
		}
		return "", fmt.Errorf("feil ved lagring av lydfil: %w", lastErr)
	}
	return "", errors.New("kunne ikke laste ned noen av lydstrømmene")
}

func (y *YtDlp) downloadViaCobalt(ctx context.Context, videoURL, targetDir string) (string, error) {
	cobaltReq := map[string]any{
		"url":          videoURL,
		"isAudioOnly":  true,
		"audioFormat":  y.AudioFormat,
		"audioBitrate": "320",
	}
	reqBody, _ := json.Marshal(cobaltReq)
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, y.CobaltURL, bytes.NewReader(reqBody))
	if err != nil {
		return "", err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json")

	resp, err := y.HTTP.Do(req)
	if err != nil {
		return "", fmt.Errorf("Cobalt API: %w", err)
	}
	defer resp.Body.Close()

	var cobaltResp struct {
		Status string `json:"status"`
		URL    string `json:"url"`
		Text   string `json:"text"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&cobaltResp); err != nil {
		return "", fmt.Errorf("Cobalt: uventet svar: %w", err)
	}
	if cobaltResp.Status == "error" || cobaltResp.URL == "" {
		return "", fmt.Errorf("Cobalt nedlasting feilet: %s", cobaltResp.Text)
	}

	dlReq, err := http.NewRequestWithContext(ctx, http.MethodGet, cobaltResp.URL, nil)
	if err != nil {
		return "", err
	}
	dlResp, err := y.HTTP.Do(dlReq)
	if err != nil {
		return "", fmt.Errorf("kunne ikke laste ned lyd fra Cobalt: %w", err)
	}
	defer dlResp.Body.Close()

	fileName := "downloaded_track." + y.AudioFormat
	if cd := dlResp.Header.Get("Content-Disposition"); cd != "" {
		if _, params, err := mimeParse(cd); err == nil && params["filename"] != "" {
			fileName = params["filename"]
		}
	}
	outPath := filepath.Join(targetDir, fileName)
	outFile, err := os.Create(outPath)
	if err != nil {
		return "", err
	}
	defer outFile.Close()

	if _, err := io.Copy(outFile, dlResp.Body); err != nil {
		return "", err
	}
	return targetDir, nil
}

func cleanTitle(s string) string {
	return strings.Map(func(r rune) rune {
		if r < 32 || r == 127 || strings.ContainsRune(`<>:"/\|?*`, r) {
			return '_'
		}
		return r
	}, strings.TrimSpace(s))
}

func mimeParse(header string) (string, map[string]string, error) {
	parts := strings.Split(header, ";")
	params := map[string]string{}
	for _, p := range parts[1:] {
		kv := strings.SplitN(strings.TrimSpace(p), "=", 2)
		if len(kv) == 2 {
			k := strings.ToLower(kv[0])
			v := strings.Trim(kv[1], `"`)
			params[k] = v
		}
	}
	return strings.TrimSpace(parts[0]), params, nil
}

type ytTransport struct{}

func (ytTransport) RoundTrip(req *http.Request) (*http.Response, error) {
	r := req.Clone(req.Context())
	r.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
	return http.DefaultTransport.RoundTrip(r)
}
