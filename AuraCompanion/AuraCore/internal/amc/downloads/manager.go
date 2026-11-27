// Package downloads runs AMC's download queue: find a source, have a debrid
// service fetch the torrent, then copy the music files into the download
// folder so the library picks them up.
package downloads

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
	"unicode"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/debrid"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc/library"
)

// State is where a job is in its life.
type State string

const (
	Queued      State = "queued"      // waiting for a free slot
	Searching   State = "searching"   // looking for a source
	Adding      State = "adding"      // sending the magnet to the debrid service
	Remote      State = "remote"      // the debrid service is fetching the torrent
	Downloading State = "downloading" // AMC is copying the files
	Done        State = "done"
	Failed      State = "failed"
	Cancelled   State = "cancelled"
)

// Active reports whether a job in this state is still running or waiting to run.
func (s State) Active() bool { return s != Done && s != Failed && s != Cancelled }

// Job is one download.
type Job struct {
	ID string `json:"id"`

	// What was asked for. At least one of Magnet, Link or Artist/Album is set.
	Title     string `json:"title"`
	Artist    string `json:"artist,omitempty"`
	Album     string `json:"album,omitempty"`
	ReleaseID string `json:"release_id,omitempty"` // MusicBrainz release group
	SourceID  string `json:"source_id,omitempty"`  // search hit it came from
	Indexer   string `json:"indexer,omitempty"`
	Source    string `json:"source,omitempty"` // search service that found it (Knaben, Prowlarr)
	Format    string `json:"format,omitempty"`
	Size      int64  `json:"size,omitempty"`
	Magnet    string `json:"magnet,omitempty"`
	Link      string `json:"link,omitempty"`      // indexer download URL, resolved to Magnet later
	InfoHash  string `json:"info_hash,omitempty"` //

	Service  string `json:"service,omitempty"`   // debrid provider id
	RemoteID string `json:"remote_id,omitempty"` // transfer id at the service

	State      State   `json:"state"`
	Status     string  `json:"status,omitempty"` // short Norwegian text for the GUI
	Progress   float64 `json:"progress"`         // 0..1 within the current state
	Error      string  `json:"error,omitempty"`  //
	Folder     string  `json:"folder,omitempty"` // relative to the download folder
	Files      int     `json:"files,omitempty"`  // files to copy
	FilesDone  int     `json:"files_done,omitempty"`
	BytesTotal int64   `json:"bytes_total,omitempty"`
	BytesDone  int64   `json:"bytes_done,omitempty"`

	RequestedBy     string     `json:"requested_by"` // "admin" or a device id
	RequestedByName string     `json:"requested_by_name"`
	CreatedAt       time.Time  `json:"created_at"`
	UpdatedAt       time.Time  `json:"updated_at"`
	FinishedAt      *time.Time `json:"finished_at,omitempty"`
}

// Options wires the manager to the rest of AMC.
type Options struct {
	Path        string        // where the queue is saved (JSON)
	DownloadDir func() string // the current download folder
	// Service returns the debrid service to use, with fresh credentials.
	// preferred is the job's service when it already has one.
	Service func(ctx context.Context, preferred string) (debrid.Downloader, *debrid.Credentials, error)
	// Resolve fills in j.Magnet (and title, format, ...) for jobs that do
	// not have one yet.
	Resolve func(ctx context.Context, j Job) (Job, error)
	OnDone  func(Job) // called after files are in place (rescan the library)
	// OnUpdate is called (from one goroutine, in order) whenever a job
	// changes. A removed job is sent with State "removed".
	OnUpdate func(Job)

	HTTP         *http.Client  // file downloads; default has no overall timeout
	PollInterval time.Duration // how often to ask the service; default 10s
	MaxWait      time.Duration // give up on the service after this; default 48h
	Parallel     int           // jobs running at once; default 2
}

// Manager owns the queue. Create it with New, then call Run.
type Manager struct {
	opt Options

	mu      sync.Mutex
	jobs    map[string]*Job
	running map[string]context.CancelFunc
	wake    chan struct{}
	updates chan Job
	saved   time.Time
	dirty   bool

	svcMu sync.Mutex // one credential refresh at a time
}

// ErrNoService means no debrid service that can download is connected.
var ErrNoService = errors.New("ingen debrid-tjeneste som kan laste ned er koblet til og slått på")

func New(opt Options) *Manager {
	if opt.HTTP == nil {
		opt.HTTP = &http.Client{Transport: &http.Transport{
			Proxy: http.ProxyFromEnvironment, ResponseHeaderTimeout: time.Minute, IdleConnTimeout: time.Minute,
		}}
	}
	if opt.PollInterval <= 0 {
		opt.PollInterval = 10 * time.Second
	}
	if opt.MaxWait <= 0 {
		opt.MaxWait = 48 * time.Hour
	}
	if opt.Parallel <= 0 {
		opt.Parallel = 2
	}
	m := &Manager{opt: opt, jobs: map[string]*Job{}, running: map[string]context.CancelFunc{}, wake: make(chan struct{}, 1), updates: make(chan Job, 256)}
	m.load()
	return m
}

func (m *Manager) load() {
	if m.opt.Path == "" {
		return
	}
	b, err := os.ReadFile(m.opt.Path)
	if err != nil {
		return
	}
	var list []*Job
	if err := json.Unmarshal(b, &list); err != nil {
		log.Printf("downloads: ignoring %s: %v", m.opt.Path, err)
		return
	}
	for _, j := range list {
		if j.State.Active() { // interrupted by a restart: run again, keeping RemoteID
			j.State, j.Status, j.Progress = Queued, "Venter", 0
		}
		m.jobs[j.ID] = j
	}
}

// save writes the queue. Callers hold m.mu. Progress-only changes are
// written at most every few seconds (force=false).
func (m *Manager) save(force bool) {
	m.dirty = true
	if m.opt.Path == "" || (!force && time.Since(m.saved) < 5*time.Second) {
		return
	}
	list := make([]*Job, 0, len(m.jobs))
	for _, j := range m.jobs {
		list = append(list, j)
	}
	sort.Slice(list, func(a, b int) bool { return list[a].CreatedAt.Before(list[b].CreatedAt) })
	b, err := json.MarshalIndent(list, "", "  ")
	if err == nil {
		err = writeAtomic(m.opt.Path, b)
	}
	if err != nil {
		log.Printf("downloads: saving queue: %v", err)
		return
	}
	m.saved, m.dirty = time.Now(), false
}

func writeAtomic(p string, b []byte) error {
	if err := os.MkdirAll(filepath.Dir(p), 0o700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(filepath.Dir(p), ".downloads-*.json")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	if _, err := tmp.Write(b); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmp.Name(), p)
}

// Add queues j. If an active job already fetches the same thing, that job
// is returned instead and existing is true.
func (m *Manager) Add(j Job) (out Job, existing bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	for _, o := range m.jobs {
		if !o.State.Active() && o.State != Done {
			continue
		}
		same := (j.InfoHash != "" && o.InfoHash == j.InfoHash) ||
			(j.SourceID != "" && o.SourceID == j.SourceID) ||
			(j.ReleaseID != "" && o.ReleaseID == j.ReleaseID) ||
			(j.Magnet != "" && o.Magnet == j.Magnet)
		if same && (o.State.Active() || time.Since(o.UpdatedAt) < time.Hour) {
			return *o, true
		}
	}
	now := time.Now().UTC()
	j.ID = newID()
	j.State, j.Status, j.Progress, j.Error = Queued, "Venter", 0, ""
	j.CreatedAt, j.UpdatedAt, j.FinishedAt = now, now, nil
	if j.Title == "" {
		j.Title = strings.TrimSpace(j.Artist + " – " + j.Album)
	}
	m.jobs[j.ID] = &j
	m.save(true)
	m.notify(j)
	m.kick()
	return j, false
}

func newID() string {
	b := make([]byte, 8)
	rand.Read(b)
	return "dl_" + hex.EncodeToString(b)
}

// Removed is the State sent to OnUpdate for a job taken off the list.
const Removed State = "removed"

// notify queues j for OnUpdate. Callers hold m.mu. When the queue is full
// (nobody reading), updates are dropped; the next one carries the state.
func (m *Manager) notify(j Job) {
	if m.opt.OnUpdate == nil {
		return
	}
	select {
	case m.updates <- j:
	default:
	}
}

func (m *Manager) kick() {
	select {
	case m.wake <- struct{}{}:
	default:
	}
}

// List returns every job, newest first.
func (m *Manager) List() []Job {
	m.mu.Lock()
	defer m.mu.Unlock()
	out := make([]Job, 0, len(m.jobs))
	for _, j := range m.jobs {
		out = append(out, *j)
	}
	sort.Slice(out, func(a, b int) bool { return out[a].CreatedAt.After(out[b].CreatedAt) })
	return out
}

func (m *Manager) Get(id string) (Job, bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	j, ok := m.jobs[id]
	if !ok {
		return Job{}, false
	}
	return *j, true
}

// ActiveBy counts the active jobs a device or the admin asked for.
func (m *Manager) ActiveBy(who string) int {
	m.mu.Lock()
	defer m.mu.Unlock()
	n := 0
	for _, j := range m.jobs {
		if j.RequestedBy == who && j.State.Active() {
			n++
		}
	}
	return n
}

// Cancel stops an active job. Files already copied stay.
func (m *Manager) Cancel(id string) (Job, bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	j, ok := m.jobs[id]
	if !ok {
		return Job{}, false
	}
	if j.State.Active() {
		if stop := m.running[id]; stop != nil {
			stop()
		}
		m.finish(j, Cancelled, "Avbrutt", "")
	}
	return *j, true
}

// Retry queues a failed or cancelled job again from the start.
func (m *Manager) Retry(id string) (Job, bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	j, ok := m.jobs[id]
	if !ok {
		return Job{}, false
	}
	if !j.State.Active() && j.State != Done {
		j.State, j.Status, j.Error, j.Progress = Queued, "Venter", "", 0
		j.RemoteID, j.FinishedAt = "", nil
		j.FilesDone, j.BytesDone = 0, 0
		j.UpdatedAt = time.Now().UTC()
		m.save(true)
		m.notify(*j)
		m.kick()
	}
	return *j, true
}

// Remove deletes a finished job from the list (not its files).
func (m *Manager) Remove(id string) bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	j, ok := m.jobs[id]
	if !ok || j.State.Active() {
		return false
	}
	delete(m.jobs, id)
	m.save(true)
	m.notify(Job{ID: id, State: Removed})
	return true
}

// ClearFinished removes every job that is done, failed or cancelled.
func (m *Manager) ClearFinished() {
	m.mu.Lock()
	defer m.mu.Unlock()
	for id, j := range m.jobs {
		if !j.State.Active() {
			delete(m.jobs, id)
			m.notify(Job{ID: id, State: Removed})
		}
	}
	m.save(true)
}

// Run starts queued jobs until ctx is done.
func (m *Manager) Run(ctx context.Context) {
	if m.opt.OnUpdate != nil {
		go func() {
			for {
				select {
				case <-ctx.Done():
					return
				case j := <-m.updates:
					m.opt.OnUpdate(j)
				}
			}
		}()
	}
	tick := time.NewTicker(5 * time.Second)
	defer tick.Stop()
	for {
		m.startQueued(ctx)
		select {
		case <-ctx.Done():
			return
		case <-m.wake:
		case <-tick.C:
			m.mu.Lock()
			if m.dirty {
				m.save(true)
			}
			m.mu.Unlock()
		}
	}
}

func (m *Manager) startQueued(ctx context.Context) {
	m.mu.Lock()
	defer m.mu.Unlock()
	var queued []*Job
	for _, j := range m.jobs {
		if j.State == Queued && m.running[j.ID] == nil {
			queued = append(queued, j)
		}
	}
	sort.Slice(queued, func(a, b int) bool { return queued[a].CreatedAt.Before(queued[b].CreatedAt) })
	for _, j := range queued {
		if len(m.running) >= m.opt.Parallel {
			return
		}
		jctx, stop := context.WithCancel(ctx)
		m.running[j.ID] = stop
		go m.run(jctx, j.ID)
	}
}

// update changes the job under the lock. It does nothing if the job was
// cancelled or removed meanwhile, and reports whether it applied.
func (m *Manager) update(id string, force bool, fn func(*Job)) bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	j, ok := m.jobs[id]
	if !ok || !j.State.Active() {
		return false
	}
	fn(j)
	j.UpdatedAt = time.Now().UTC()
	m.save(force)
	m.notify(*j)
	return true
}

// finish ends a job. Callers hold m.mu.
func (m *Manager) finish(j *Job, s State, status, errMsg string) {
	now := time.Now().UTC()
	j.State, j.Status, j.Error = s, status, errMsg
	j.UpdatedAt, j.FinishedAt = now, &now
	m.save(true)
	m.notify(*j)
}

func (m *Manager) run(ctx context.Context, id string) {
	defer func() {
		m.mu.Lock()
		if stop := m.running[id]; stop != nil {
			stop()
		}
		delete(m.running, id)
		m.mu.Unlock()
		m.kick()
	}()
	j, ok := m.Get(id)
	if !ok {
		return
	}
	done, err := m.steps(ctx, j)
	if ctx.Err() != nil {
		return // cancelled (state already set) or shutting down (resumes on restart)
	}
	m.mu.Lock()
	cur := m.jobs[id]
	if cur != nil && cur.State.Active() {
		if err != nil {
			log.Printf("download %s (%s) failed: %v", id, cur.Title, err)
			m.finish(cur, Failed, "Feilet", err.Error())
		} else {
			cur.Progress = 1
			m.finish(cur, Done, "Ferdig", "")
			log.Printf("download %s (%s) done: %s", id, cur.Title, cur.Folder)
		}
	}
	m.mu.Unlock()
	if err == nil && m.opt.OnDone != nil {
		m.opt.OnDone(done)
	}
}

func (m *Manager) steps(ctx context.Context, j Job) (Job, error) {
	if j.Magnet == "" {
		m.update(j.ID, true, func(x *Job) { x.State, x.Status, x.Progress = Searching, "Søker etter kilde", 0 })
		if m.opt.Resolve == nil {
			return j, errors.New("ingen kilde å søke i")
		}
		r, err := m.opt.Resolve(ctx, j)
		if err != nil {
			return j, err
		}
		if r.Magnet == "" {
			return j, errors.New("fant ingen kilde")
		}
		j = r
		m.update(j.ID, true, func(x *Job) {
			x.Magnet, x.Title, x.Indexer, x.Format, x.Size, x.InfoHash, x.SourceID = r.Magnet, r.Title, r.Indexer, r.Format, r.Size, r.InfoHash, r.SourceID
			x.Source = r.Source
		})
	}
	if j.InfoHash == "" {
		j.InfoHash = debrid.MagnetHash(j.Magnet)
		m.update(j.ID, true, func(x *Job) { x.InfoHash = j.InfoHash })
	}

	dl, creds, err := m.opt.Service(ctx, j.Service)
	if err != nil {
		return j, err
	}
	if j.RemoteID == "" || j.Service != dl.ID() {
		m.update(j.ID, true, func(x *Job) { x.State, x.Status, x.Service = Adding, "Sender til "+dl.Name(), dl.ID() })
		id, err := dl.AddMagnet(ctx, creds, j.Magnet)
		if err != nil {
			return j, fmt.Errorf("%s tok ikke imot torrenten: %w", dl.Name(), err)
		}
		j.Service, j.RemoteID = dl.ID(), id
		m.update(j.ID, true, func(x *Job) { x.Service, x.RemoteID = dl.ID(), id })
	}

	tr, err := m.waitRemote(ctx, j, dl)
	if err != nil {
		return j, err
	}
	return m.copyFiles(ctx, j, dl, tr)
}

// waitRemote polls the service until the torrent is ready.
func (m *Manager) waitRemote(ctx context.Context, j Job, dl debrid.Downloader) (*debrid.Transfer, error) {
	deadline := j.CreatedAt.Add(m.opt.MaxWait)
	failures := 0
	for {
		_, creds, err := m.opt.Service(ctx, j.Service)
		if err != nil {
			return nil, err
		}
		tr, err := dl.Transfer(ctx, creds, j.RemoteID)
		switch {
		case errors.Is(err, debrid.ErrNotFound):
			return nil, fmt.Errorf("torrenten er fjernet fra %s", dl.Name())
		case err != nil:
			if ctx.Err() != nil {
				return nil, ctx.Err()
			}
			if failures++; failures >= 10 {
				return nil, err
			}
		default:
			failures = 0
			if tr.Failed {
				return nil, fmt.Errorf("%s klarte ikke å hente torrenten (%s)", dl.Name(), tr.Status)
			}
			if tr.Ready {
				return tr, nil
			}
			status := fmt.Sprintf("%s henter (%d %%)", dl.Name(), int(tr.Progress*100))
			if tr.Status == "queued" || tr.Status == "queuedDL" {
				status = "I kø hos " + dl.Name()
			}
			m.update(j.ID, false, func(x *Job) {
				x.State, x.Status, x.Progress = Remote, status, tr.Progress
				if tr.ID != "" {
					x.RemoteID = tr.ID
				}
			})
			if tr.ID != "" {
				j.RemoteID = tr.ID
			}
		}
		if time.Now().After(deadline) {
			return nil, fmt.Errorf("%s ble ikke ferdig innen %s", dl.Name(), m.opt.MaxWait)
		}
		select {
		case <-ctx.Done():
			return nil, ctx.Err()
		case <-time.After(m.opt.PollInterval):
		}
	}
}

func (m *Manager) copyFiles(ctx context.Context, j Job, dl debrid.Downloader, tr *debrid.Transfer) (Job, error) {
	root := ""
	if m.opt.DownloadDir != nil {
		root = m.opt.DownloadDir()
	}
	if root == "" {
		return j, errors.New("ingen lagringsmappe er valgt på admin-siden")
	}
	var files []debrid.RemoteFile
	var total int64
	audio := 0
	for _, f := range tr.Files {
		if debrid.Wanted(f.Path) {
			files = append(files, f)
			total += f.Size
			if library.IsAudio(f.Path) {
				audio++
			}
		}
	}
	if audio == 0 {
		return j, errors.New("torrenten inneholder ingen lydfiler AMC kan spille")
	}

	name := tr.Name
	if name == "" {
		name = j.Title
	}
	folder := SafeName(name)
	if folder == "" {
		folder = j.ID
	}
	dest := filepath.Join(root, folder)
	m.update(j.ID, true, func(x *Job) {
		x.State, x.Status, x.Progress = Downloading, "Laster ned til serveren", 0
		x.Folder, x.Files, x.FilesDone, x.BytesTotal, x.BytesDone = folder, len(files), 0, total, 0
	})

	// Debrid services cap the speed of each connection, so a few files are
	// fetched at once. Progress adds up every file's bytes so far.
	var (
		mu        sync.Mutex
		done      int64 // bytes of finished files
		filesDone int
		partial   = map[int]int64{} // file -> bytes so far
		firstErr  error
	)
	report := func() {
		cur := done
		for _, n := range partial {
			cur += n
		}
		fd := filesDone
		m.update(j.ID, false, func(x *Job) {
			x.FilesDone, x.BytesDone = fd, cur
			if total > 0 {
				x.Progress = float64(cur) / float64(total)
			}
		})
	}
	fctx, cancel := context.WithCancel(ctx)
	defer cancel()
	sem := make(chan struct{}, parallelFiles)
	var wg sync.WaitGroup
	for i, f := range files {
		rel := relPath(f.Path, name)
		if rel == "" {
			continue
		}
		target := filepath.Join(dest, rel)
		if !inside(dest, target) {
			continue
		}
		if st, err := os.Stat(target); err == nil && st.Size() == f.Size {
			mu.Lock()
			done += f.Size // already there from an earlier attempt
			filesDone++
			mu.Unlock()
			continue
		}
		select {
		case sem <- struct{}{}:
		case <-fctx.Done():
		}
		if fctx.Err() != nil {
			break
		}
		wg.Add(1)
		go func() {
			defer wg.Done()
			defer func() { <-sem }()
			err := m.fetchFile(fctx, j, dl, tr, f, target, func(n int64) {
				mu.Lock()
				defer mu.Unlock()
				partial[i] = n
				report()
			})
			mu.Lock()
			defer mu.Unlock()
			delete(partial, i)
			if err != nil {
				if firstErr == nil {
					firstErr = err
					cancel()
				}
				return
			}
			done += f.Size
			filesDone++
			report()
		}()
	}
	wg.Wait()
	if firstErr != nil {
		return j, firstErr
	}
	if err := ctx.Err(); err != nil {
		return j, err
	}
	mu.Lock()
	report()
	mu.Unlock()
	j.Folder = folder
	return j, nil
}

// parallelFiles is how many files of one job are downloaded at once.
const parallelFiles = 3

// fetchFile gets a fresh link for one file and downloads it.
func (m *Manager) fetchFile(ctx context.Context, j Job, dl debrid.Downloader, tr *debrid.Transfer, f debrid.RemoteFile, target string, progress func(int64)) error {
	m.svcMu.Lock()
	_, creds, err := m.opt.Service(ctx, j.Service)
	m.svcMu.Unlock()
	if err != nil {
		return err
	}
	u, err := dl.FileURL(ctx, creds, tr, f)
	if err != nil {
		return fmt.Errorf("fikk ikke nedlastingslenke fra %s: %w", dl.Name(), err)
	}
	return m.fetch(ctx, u, target, progress)
}

// fetch downloads u to target through a .part file.
func (m *Manager) fetch(ctx context.Context, u, target string, progress func(int64)) error {
	if err := os.MkdirAll(filepath.Dir(target), 0o755); err != nil {
		return err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return err
	}
	req.Header.Set("User-Agent", "AuraMusicCompanion/0.1")
	resp, err := m.opt.HTTP.Do(req)
	if err != nil {
		return fmt.Errorf("nedlasting feilet: %w", stripURL(err))
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("nedlasting feilet: HTTP %d", resp.StatusCode)
	}
	part := target + ".part"
	f, err := os.Create(part)
	if err != nil {
		return err
	}
	defer os.Remove(part) // no-op after the rename
	var n int64
	buf := make([]byte, 256<<10)
	last := time.Now()
	for {
		k, rerr := resp.Body.Read(buf)
		if k > 0 {
			if _, err := f.Write(buf[:k]); err != nil {
				f.Close()
				return err
			}
			n += int64(k)
			if time.Since(last) > time.Second {
				progress(n)
				last = time.Now()
			}
		}
		if rerr == io.EOF {
			break
		}
		if rerr != nil {
			f.Close()
			return fmt.Errorf("nedlasting brutt: %w", stripURL(rerr))
		}
	}
	if err := f.Close(); err != nil {
		return err
	}
	progress(n)
	return os.Rename(part, target)
}

// stripURL keeps signed download URLs (which carry tokens) out of errors.
func stripURL(err error) error {
	var ue *url.Error
	if errors.As(err, &ue) {
		return ue.Err
	}
	return err
}

// relPath turns a path inside the torrent into a safe relative path,
// dropping a top folder named like the torrent (it becomes the job folder).
func relPath(p, torrentName string) string {
	parts := strings.Split(strings.ReplaceAll(p, "\\", "/"), "/")
	var out []string
	for _, s := range parts {
		if s = SafeName(s); s != "" {
			out = append(out, s)
		}
	}
	if len(out) > 1 && out[0] == SafeName(torrentName) {
		out = out[1:]
	}
	return filepath.Join(out...)
}

func inside(root, p string) bool {
	rel, err := filepath.Rel(root, p)
	return err == nil && rel != "." && !strings.HasPrefix(rel, "..") && !filepath.IsAbs(rel)
}

// SafeName makes s usable as one file or folder name on macOS, Linux and
// Windows. It returns "" for names that are empty, "." or "..".
func SafeName(s string) string {
	s = strings.Map(func(r rune) rune {
		switch {
		case r < 32 || r == 127:
			return -1
		case strings.ContainsRune(`<>:"/\|?*`, r):
			return '_'
		}
		return r
	}, s)
	s = strings.TrimFunc(s, func(r rune) bool { return unicode.IsSpace(r) || r == '.' })
	for len(s) > 150 {
		_, size := lastRune(s)
		s = s[:len(s)-size]
	}
	if s == "" || s == "." || s == ".." {
		return ""
	}
	return s
}

func lastRune(s string) (rune, int) {
	for i := len(s) - 1; i >= 0; i-- {
		if s[i]&0xC0 != 0x80 {
			return []rune(s[i:])[0], len(s) - i
		}
	}
	return 0, 1
}
