// Package torbox is a small client for the TorBox REST API
// (https://api.torbox.app/v1/api), covering what AMC needs:
// add a magnet, watch it until it is cached, and get a download link.
package torbox

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"mime/multipart"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

const DefaultBaseURL = "https://api.torbox.app/v1/api"

// Client talks to TorBox on behalf of one API key.
type Client struct {
	baseURL string
	apiKey  string
	http    *http.Client
}

type Option func(*Client)

// WithBaseURL overrides the API root (used by tests).
func WithBaseURL(u string) Option {
	return func(c *Client) { c.baseURL = strings.TrimRight(u, "/") }
}

// WithHTTPClient swaps the underlying HTTP client.
func WithHTTPClient(h *http.Client) Option {
	return func(c *Client) { c.http = h }
}

func New(apiKey string, opts ...Option) (*Client, error) {
	if strings.TrimSpace(apiKey) == "" {
		return nil, errors.New("torbox: API key is empty")
	}
	c := &Client{
		baseURL: DefaultBaseURL,
		apiKey:  strings.TrimSpace(apiKey),
		http:    &http.Client{Timeout: 30 * time.Second},
	}
	for _, o := range opts {
		o(c)
	}
	return c, nil
}

// APIError is a failure reported by TorBox (success=false or a non-2xx status).
type APIError struct {
	Status int    // HTTP status
	Code   string // TorBox error code, e.g. BAD_TOKEN, DUPLICATE_ITEM
	Detail string // human readable message
}

func (e *APIError) Error() string {
	code := e.Code
	if code == "" {
		code = "HTTP_" + strconv.Itoa(e.Status)
	}
	return fmt.Sprintf("torbox: %s: %s", code, e.Detail)
}

// IsCode reports whether err is an APIError with the given TorBox error code.
func IsCode(err error, code string) bool {
	var ae *APIError
	return errors.As(err, &ae) && ae.Code == code
}

type envelope struct {
	Success bool            `json:"success"`
	Error   *string         `json:"error"`
	Detail  json.RawMessage `json:"detail"` // string normally, array on 422
	Data    json.RawMessage `json:"data"`
}

// do sends the request and decodes the "data" field of the envelope into out.
func (c *Client) do(req *http.Request, out any) error {
	req.Header.Set("Authorization", "Bearer "+c.apiKey)
	req.Header.Set("Accept", "application/json")
	req.Header.Set("User-Agent", "AMC/0.1")

	resp, err := c.http.Do(req)
	if err != nil {
		return fmt.Errorf("torbox: %s %s: %w", req.Method, req.URL.Path, redact(err, c.apiKey))
	}
	defer resp.Body.Close()

	body, err := io.ReadAll(io.LimitReader(resp.Body, 16<<20))
	if err != nil {
		return fmt.Errorf("torbox: reading response: %w", err)
	}

	var env envelope
	if jsonErr := json.Unmarshal(body, &env); jsonErr != nil {
		return &APIError{Status: resp.StatusCode, Detail: "unexpected non-JSON response: " + snippet(body)}
	}
	if resp.StatusCode >= 300 || !env.Success {
		ae := &APIError{Status: resp.StatusCode, Detail: detailString(env.Detail)}
		if env.Error != nil {
			ae.Code = *env.Error
		}
		return ae
	}
	if out == nil || len(env.Data) == 0 || string(env.Data) == "null" {
		return nil
	}
	if err := json.Unmarshal(env.Data, out); err != nil {
		return fmt.Errorf("torbox: decoding data: %w", err)
	}
	return nil
}

func detailString(raw json.RawMessage) string {
	var s string
	if json.Unmarshal(raw, &s) == nil {
		return s
	}
	return string(raw)
}

func snippet(b []byte) string {
	if len(b) > 200 {
		b = b[:200]
	}
	return string(b)
}

// redact keeps the API key out of error text (requestdl carries it in the URL).
func redact(err error, key string) error {
	return errors.New(strings.ReplaceAll(err.Error(), url.QueryEscape(key), "REDACTED"))
}

// User is the account behind the API key.
type User struct {
	ID    int64  `json:"id"`
	Email string `json:"email"`
	Plan  int    `json:"plan"`
}

// Me verifies the API key by fetching the account it belongs to.
func (c *Client) Me(ctx context.Context) (*User, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, c.baseURL+"/user/me", nil)
	if err != nil {
		return nil, err
	}
	var u User
	if err := c.do(req, &u); err != nil {
		return nil, err
	}
	return &u, nil
}

// Created is what TorBox returns when a torrent is added.
type Created struct {
	TorrentID int64  `json:"torrent_id"`
	Hash      string `json:"hash"`
	// QueuedID is set instead of TorrentID when the account's active slots
	// are full and TorBox parked the torrent in its queue.
	QueuedID int64 `json:"queued_id"`
}

// CreateOptions tunes CreateTorrent. The zero value is fine.
type CreateOptions struct {
	Name           string // optional display name
	OnlyIfCached   bool   // fail instead of starting a real download
	DisallowZip    bool   // TorBox zips torrents with very many files unless set
	SeedPreference int    // 0 = account default, 1 = auto, 2 = always, 3 = never
}

// CreateTorrent adds a magnet link to the account.
// Rate limit: 60/hour for uncached torrents.
func (c *Client) CreateTorrent(ctx context.Context, magnet string, opts CreateOptions) (*Created, error) {
	if !strings.HasPrefix(magnet, "magnet:?") {
		return nil, errors.New("torbox: not a magnet link")
	}
	var buf bytes.Buffer
	w := multipart.NewWriter(&buf)
	_ = w.WriteField("magnet", magnet)
	if opts.Name != "" {
		_ = w.WriteField("name", opts.Name)
	}
	if opts.OnlyIfCached {
		_ = w.WriteField("add_only_if_cached", "true")
	}
	if opts.DisallowZip {
		_ = w.WriteField("allow_zip", "false")
	}
	if opts.SeedPreference != 0 {
		_ = w.WriteField("seed", strconv.Itoa(opts.SeedPreference))
	}
	if err := w.Close(); err != nil {
		return nil, err
	}

	req, err := http.NewRequestWithContext(ctx, http.MethodPost, c.baseURL+"/torrents/createtorrent", &buf)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", w.FormDataContentType())

	var out Created
	if err := c.do(req, &out); err != nil {
		return nil, err
	}
	if out.TorrentID == 0 && out.QueuedID == 0 {
		return nil, errors.New("torbox: create succeeded but response had no torrent_id")
	}
	return &out, nil
}

// File is one file inside a torrent.
type File struct {
	ID        int64  `json:"id"`
	Name      string `json:"name"`       // path inside the torrent
	ShortName string `json:"short_name"` // file name only
	Size      int64  `json:"size"`
	MimeType  string `json:"mimetype"`
}

// Torrent is the state of one torrent in the account.
type Torrent struct {
	ID               int64   `json:"id"`
	Hash             string  `json:"hash"`
	Name             string  `json:"name"`
	Size             int64   `json:"size"`
	State            string  `json:"download_state"`
	Progress         float64 `json:"progress"` // 0..1
	DownloadSpeed    int64   `json:"download_speed"`
	ETA              int64   `json:"eta"`
	Seeds            int     `json:"seeds"`
	DownloadFinished bool    `json:"download_finished"`
	DownloadPresent  bool    `json:"download_present"`
	Cached           bool    `json:"cached"`
	Files            []File  `json:"files"`
}

// Ready reports whether the files can be streamed from TorBox right now.
func (t *Torrent) Ready() bool { return t.DownloadFinished && t.DownloadPresent }

// Failed reports whether TorBox gave up on the torrent.
func (t *Torrent) Failed() bool {
	s := strings.ToLower(t.State)
	return strings.HasPrefix(s, "error") || strings.Contains(s, "failed") || s == "missingfiles"
}

// GetTorrent fetches one torrent, bypassing TorBox's list cache so that
// polling sees fresh state.
func (c *Client) GetTorrent(ctx context.Context, id int64) (*Torrent, error) {
	q := url.Values{"id": {strconv.FormatInt(id, 10)}, "bypass_cache": {"true"}}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, c.baseURL+"/torrents/mylist?"+q.Encode(), nil)
	if err != nil {
		return nil, err
	}
	var raw json.RawMessage
	if err := c.do(req, &raw); err != nil {
		return nil, err
	}
	// With ?id= the API returns a single object; be tolerant of a list too.
	raw = bytes.TrimSpace(raw)
	if len(raw) > 0 && raw[0] == '[' {
		var list []Torrent
		if err := json.Unmarshal(raw, &list); err != nil {
			return nil, fmt.Errorf("torbox: decoding torrent list: %w", err)
		}
		for i := range list {
			if list[i].ID == id {
				return &list[i], nil
			}
		}
		return nil, &APIError{Status: 200, Code: "ITEM_NOT_FOUND", Detail: "torrent not in list"}
	}
	var t Torrent
	if err := json.Unmarshal(raw, &t); err != nil {
		return nil, fmt.Errorf("torbox: decoding torrent: %w", err)
	}
	if t.ID == 0 {
		return nil, &APIError{Status: 200, Code: "ITEM_NOT_FOUND", Detail: "torrent not found"}
	}
	return &t, nil
}

// ListTorrents returns every torrent in the account, fresh.
func (c *Client) ListTorrents(ctx context.Context) ([]Torrent, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, c.baseURL+"/torrents/mylist?bypass_cache=true", nil)
	if err != nil {
		return nil, err
	}
	var list []Torrent
	if err := c.do(req, &list); err != nil {
		return nil, err
	}
	return list, nil
}

// ErrTorrentFailed is returned by WaitUntilReady when TorBox reports an error state.
var ErrTorrentFailed = errors.New("torbox: torrent failed")

// WaitUntilReady polls the torrent every interval until its files are
// available, it fails, or ctx is done. onUpdate (optional) is called after
// each successful poll. Transient poll errors are retried; auth and
// not-found errors are returned immediately.
func (c *Client) WaitUntilReady(ctx context.Context, id int64, interval time.Duration, onUpdate func(*Torrent)) (*Torrent, error) {
	if interval < time.Second {
		interval = time.Second
	}
	const maxConsecutiveErrors = 5
	failures := 0
	for {
		t, err := c.GetTorrent(ctx, id)
		switch {
		case err == nil:
			failures = 0
			if onUpdate != nil {
				onUpdate(t)
			}
			if t.Ready() {
				return t, nil
			}
			if t.Failed() {
				return t, fmt.Errorf("%w: state %q", ErrTorrentFailed, t.State)
			}
		case ctx.Err() != nil:
			return nil, ctx.Err()
		case permanent(err):
			return nil, err
		default:
			failures++
			if failures >= maxConsecutiveErrors {
				return nil, fmt.Errorf("torbox: giving up after %d failed polls: %w", failures, err)
			}
		}

		select {
		case <-ctx.Done():
			return nil, ctx.Err()
		case <-time.After(interval):
		}
	}
}

func permanent(err error) bool {
	var ae *APIError
	if !errors.As(err, &ae) {
		return false
	}
	switch ae.Code {
	case "NO_AUTH", "BAD_TOKEN", "AUTH_ERROR", "ITEM_NOT_FOUND", "PLAN_RESTRICTED_FEATURE":
		return true
	}
	return ae.Status == http.StatusForbidden || ae.Status == http.StatusUnauthorized
}

// DownloadLink asks TorBox for a temporary direct URL to one file.
// Note: this endpoint requires the API key as a query parameter.
func (c *Client) DownloadLink(ctx context.Context, torrentID, fileID int64) (string, error) {
	q := url.Values{
		"token":      {c.apiKey},
		"torrent_id": {strconv.FormatInt(torrentID, 10)},
		"file_id":    {strconv.FormatInt(fileID, 10)},
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, c.baseURL+"/torrents/requestdl?"+q.Encode(), nil)
	if err != nil {
		return "", err
	}
	var link string
	if err := c.do(req, &link); err != nil {
		return "", err
	}
	if link == "" {
		return "", errors.New("torbox: empty download link")
	}
	return link, nil
}
