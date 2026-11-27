package debrid

import (
	"context"
	"encoding/base32"
	"encoding/hex"
	"errors"
	"net/http"
	"net/url"
	"path"
	"strconv"
	"strings"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/torbox"
)

// RemoteFile is one file of a transfer on the debrid service.
type RemoteFile struct {
	ID   string
	Path string // path inside the torrent
	Size int64
	link string // service-specific handle used by FileURL
}

// Transfer is a torrent the debrid service is fetching for AMC.
type Transfer struct {
	ID       string  // may change while queued; store the latest
	Name     string  //
	Status   string  // the service's own word for the state
	Progress float64 // 0..1
	Ready    bool    // files can be downloaded now
	Failed   bool
	Files    []RemoteFile
}

// Downloader is a Provider that can fetch torrents. AMC uses it to turn a
// magnet into files it can download over HTTPS.
type Downloader interface {
	Provider
	AddMagnet(ctx context.Context, c *Credentials, magnet string) (id string, err error)
	// Transfer reports progress. It may also take the next step on the
	// service, such as choosing which files to fetch.
	Transfer(ctx context.Context, c *Credentials, id string) (*Transfer, error)
	// FileURL returns a temporary direct download URL for f.
	FileURL(ctx context.Context, c *Credentials, t *Transfer, f RemoteFile) (string, error)
}

// ErrNotFound means the service no longer has the transfer.
var ErrNotFound = errors.New("debrid: transfer not found")

// MagnetHash returns the lower-case hex info hash of a magnet link.
func MagnetHash(magnet string) string {
	u, err := url.Parse(magnet)
	if err != nil || u.Scheme != "magnet" {
		return ""
	}
	for _, xt := range u.Query()["xt"] {
		h, ok := strings.CutPrefix(strings.ToLower(xt), "urn:btih:")
		if !ok {
			continue
		}
		switch len(h) {
		case 40:
			if _, err := hex.DecodeString(h); err == nil {
				return h
			}
		case 32:
			if b, err := base32.StdEncoding.DecodeString(strings.ToUpper(h)); err == nil {
				return hex.EncodeToString(b)
			}
		}
	}
	return ""
}

// ---- Torbox ----------------------------------------------------------------

func (t *Torbox) client(c *Credentials) (*torbox.Client, error) {
	return torbox.New(c.Token, torbox.WithBaseURL(t.BaseURL+"/v1/api"), torbox.WithHTTPClient(t.HTTP))
}

func (t *Torbox) AddMagnet(ctx context.Context, c *Credentials, magnet string) (string, error) {
	cl, err := t.client(c)
	if err != nil {
		return "", err
	}
	res, err := cl.CreateTorrent(ctx, magnet, torbox.CreateOptions{DisallowZip: true})
	if err != nil {
		return "", err
	}
	if res.TorrentID != 0 {
		return strconv.FormatInt(res.TorrentID, 10), nil
	}
	// Queued: TorBox gives it a torrent id once a slot is free; find it by hash.
	hash := strings.ToLower(res.Hash)
	if hash == "" {
		hash = MagnetHash(magnet)
	}
	return "hash:" + hash, nil
}

func (t *Torbox) Transfer(ctx context.Context, c *Credentials, id string) (*Transfer, error) {
	cl, err := t.client(c)
	if err != nil {
		return nil, err
	}
	var tor *torbox.Torrent
	if hash, ok := strings.CutPrefix(id, "hash:"); ok {
		list, err := cl.ListTorrents(ctx)
		if err != nil {
			return nil, err
		}
		for i := range list {
			if strings.EqualFold(list[i].Hash, hash) {
				tor = &list[i]
			}
		}
		if tor == nil {
			return &Transfer{ID: id, Status: "queued"}, nil
		}
	} else {
		n, err := strconv.ParseInt(id, 10, 64)
		if err != nil {
			return nil, ErrNotFound
		}
		tor, err = cl.GetTorrent(ctx, n)
		if torbox.IsCode(err, "ITEM_NOT_FOUND") {
			return nil, ErrNotFound
		}
		if err != nil {
			return nil, err
		}
	}
	tr := &Transfer{
		ID: strconv.FormatInt(tor.ID, 10), Name: tor.Name, Status: tor.State,
		Progress: tor.Progress, Ready: tor.Ready(), Failed: tor.Failed(),
	}
	if tr.Ready {
		tr.Progress = 1
	}
	for _, f := range tor.Files {
		tr.Files = append(tr.Files, RemoteFile{ID: strconv.FormatInt(f.ID, 10), Path: f.Name, Size: f.Size})
	}
	return tr, nil
}

func (t *Torbox) FileURL(ctx context.Context, c *Credentials, tr *Transfer, f RemoteFile) (string, error) {
	cl, err := t.client(c)
	if err != nil {
		return "", err
	}
	tid, err1 := strconv.ParseInt(tr.ID, 10, 64)
	fid, err2 := strconv.ParseInt(f.ID, 10, 64)
	if err1 != nil || err2 != nil {
		return "", ErrNotFound
	}
	return cl.DownloadLink(ctx, tid, fid)
}

// ---- Real-Debrid -------------------------------------------------------------

func (r *RealDebrid) rest(ctx context.Context, c *Credentials, method, path string, form url.Values, out any) error {
	var body *strings.Reader
	if form != nil {
		body = strings.NewReader(form.Encode())
	} else {
		body = strings.NewReader("")
	}
	req, err := http.NewRequestWithContext(ctx, method, r.BaseURL+"/rest/1.0"+path, body)
	if err != nil {
		return err
	}
	req.Header.Set("Authorization", "Bearer "+c.Token)
	if form != nil {
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	}
	status, err := r.call(req, out)
	if status == http.StatusNotFound {
		return ErrNotFound
	}
	return err
}

func (r *RealDebrid) AddMagnet(ctx context.Context, c *Credentials, magnet string) (string, error) {
	var out struct {
		ID string `json:"id"`
	}
	if err := r.rest(ctx, c, http.MethodPost, "/torrents/addMagnet", url.Values{"magnet": {magnet}}, &out); err != nil {
		return "", err
	}
	if out.ID == "" {
		return "", &Error{Service: "Real-Debrid", Message: "no torrent id returned"}
	}
	return out.ID, nil
}

// Wanted reports whether a file of a music torrent is worth fetching:
// audio, cover art, and cue/log files.
func Wanted(p string) bool {
	return wantedExt[strings.ToLower(path.Ext(p))]
}

var wantedExt = map[string]bool{
	".flac": true, ".mp3": true, ".m4a": true, ".m4b": true, ".alac": true, ".ogg": true, ".oga": true,
	".opus": true, ".wav": true, ".aac": true, ".jpg": true, ".jpeg": true, ".png": true, ".cue": true, ".log": true,
}

func (r *RealDebrid) Transfer(ctx context.Context, c *Credentials, id string) (*Transfer, error) {
	var info struct {
		ID       string   `json:"id"`
		Filename string   `json:"filename"`
		Status   string   `json:"status"`
		Progress float64  `json:"progress"` // 0..100
		Links    []string `json:"links"`
		Files    []struct {
			ID       int    `json:"id"`
			Path     string `json:"path"`
			Bytes    int64  `json:"bytes"`
			Selected int    `json:"selected"`
		} `json:"files"`
	}
	if err := r.rest(ctx, c, http.MethodGet, "/torrents/info/"+url.PathEscape(id), nil, &info); err != nil {
		return nil, err
	}
	if info.Status == "waiting_files_selection" {
		var ids []string
		for _, f := range info.Files {
			if Wanted(f.Path) {
				ids = append(ids, strconv.Itoa(f.ID))
			}
		}
		sel := strings.Join(ids, ",")
		if sel == "" {
			sel = "all"
		}
		if err := r.rest(ctx, c, http.MethodPost, "/torrents/selectFiles/"+url.PathEscape(id), url.Values{"files": {sel}}, nil); err != nil {
			return nil, err
		}
		return &Transfer{ID: id, Name: info.Filename, Status: "selecting files"}, nil
	}
	tr := &Transfer{
		ID: id, Name: info.Filename, Status: info.Status, Progress: info.Progress / 100,
		Ready:  info.Status == "downloaded",
		Failed: info.Status == "error" || info.Status == "virus" || info.Status == "dead" || info.Status == "magnet_error",
	}
	// links[] lists the selected files in order.
	n := 0
	for _, f := range info.Files {
		if f.Selected != 1 {
			continue
		}
		rf := RemoteFile{ID: strconv.Itoa(f.ID), Path: strings.TrimPrefix(f.Path, "/"), Size: f.Bytes}
		if n < len(info.Links) {
			rf.link = info.Links[n]
		}
		n++
		tr.Files = append(tr.Files, rf)
	}
	if tr.Ready && n != len(info.Links) {
		// Real-Debrid packs very many files into one archive link; AMC
		// cannot unpack it.
		tr.Ready, tr.Failed, tr.Status = false, true, "packed as an archive"
	}
	return tr, nil
}

func (r *RealDebrid) FileURL(ctx context.Context, c *Credentials, tr *Transfer, f RemoteFile) (string, error) {
	if f.link == "" {
		return "", ErrNotFound
	}
	var out struct {
		Download string `json:"download"`
	}
	if err := r.rest(ctx, c, http.MethodPost, "/unrestrict/link", url.Values{"link": {f.link}}, &out); err != nil {
		return "", err
	}
	if out.Download == "" {
		return "", &Error{Service: "Real-Debrid", Message: "no download link returned"}
	}
	return out.Download, nil
}
