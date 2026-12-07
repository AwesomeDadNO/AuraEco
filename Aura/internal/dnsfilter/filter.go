package dnsfilter

import (
	"context"
	"errors"
	"fmt"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"golang.org/x/net/dns/dnsmessage"
)

// Modes for a device.
const (
	ModeNormal = "normal" // ads, trackers, malware and phishing blocked
	ModeStrict = "strict" // also adult and gambling sites, and safe search forced (children)
	ModeOff    = "off"    // nothing blocked (a work laptop, a device that breaks)
)

// Device is the owner's setting for one device on the network, by its address.
type Device struct {
	IP   string `json:"ip"`
	Name string `json:"name,omitempty"`
	Mode string `json:"mode"`
}

// Config is the filter's settings (kept as the module's own settings).
type Config struct {
	Listen      string   `json:"listen,omitempty"`    // where to answer DNS; default ":53"
	Upstreams   []string `json:"upstreams,omitempty"` // https:// (DNS over HTTPS) or an IP[:port]; tried in order
	Router      string   `json:"router,omitempty"`    // the router's address: local names are asked there
	Lists       []List   `json:"lists"`
	Block       []string `json:"block,omitempty"` // the owner's own: blocked with everything under them
	Allow       []string `json:"allow,omitempty"` // never blocked, with everything under them
	Devices     []Device `json:"devices,omitempty"`
	DefaultMode string   `json:"default_mode,omitempty"` // for devices not listed: normal (default), strict or off
	// HideQueries keeps no list of what each device looked up (only counts).
	HideQueries bool `json:"hide_queries,omitempty"`
	// Known are devices the owner has looked at (no longer shown as new).
	Known []string `json:"known,omitempty"`
}

// DefaultUpstreams are Cloudflare and Quad9 over HTTPS: encrypted, no logging, Quad9 also blocks malware.
var DefaultUpstreams = []string{"https://cloudflare-dns.com/dns-query", "https://dns.quad9.net/dns-query"}

// Normalized fills in the defaults.
func (c Config) Normalized() Config {
	if c.Listen == "" {
		c.Listen = ":53"
	}
	if len(c.Upstreams) == 0 {
		c.Upstreams = slices.Clone(DefaultUpstreams)
	}
	if c.Lists == nil {
		c.Lists = DefaultLists()
	}
	if c.DefaultMode == "" {
		c.DefaultMode = ModeNormal
	}
	return c
}

// Check says what is wrong with c, in words for the owner.
func Check(c Config) error {
	c = c.Normalized()
	if _, err := netip.ParseAddrPort(fixListen(c.Listen)); err != nil {
		return fmt.Errorf("The address to answer on is not valid: %s", c.Listen)
	}
	if len(c.Upstreams) > 6 {
		return errors.New("Use at most 6 upstream servers.")
	}
	for _, u := range c.Upstreams {
		if _, err := parseUpstream(u); err != nil {
			return err
		}
	}
	if c.Router != "" {
		if _, err := plainAddr(c.Router); err != nil {
			return fmt.Errorf("The router's address is not valid: %s", c.Router)
		}
	}
	if len(c.Lists) > MaxLists {
		return fmt.Errorf("Use at most %d block lists.", MaxLists)
	}
	seen := map[string]bool{}
	for _, l := range c.Lists {
		if l.ID == "" || seen[l.ID] || len(l.ID) > 40 {
			return errors.New("Every block list needs its own id.")
		}
		seen[l.ID] = true
		u, err := url.Parse(l.URL)
		if err != nil || u.Scheme != "https" || u.Host == "" {
			return fmt.Errorf("A block list must be an https:// address: %s", l.URL)
		}
		if !Categories[l.Category] {
			return fmt.Errorf("Unknown category %q.", l.Category)
		}
	}
	if len(c.Block) > 5000 || len(c.Allow) > 5000 || len(c.Devices) > 500 || len(c.Known) > 2000 {
		return errors.New("Too many entries.")
	}
	for _, d := range append(slices.Clone(c.Block), c.Allow...) {
		if NormalizeName(strings.TrimPrefix(d, "*.")) == "" {
			return fmt.Errorf("Not a domain name: %s", d)
		}
	}
	for _, d := range c.Devices {
		if _, err := netip.ParseAddr(d.IP); err != nil {
			return fmt.Errorf("Not an IP address: %s", d.IP)
		}
		if d.Mode != ModeNormal && d.Mode != ModeStrict && d.Mode != ModeOff {
			return fmt.Errorf("Unknown setting %q.", d.Mode)
		}
	}
	if c.DefaultMode != ModeNormal && c.DefaultMode != ModeStrict && c.DefaultMode != ModeOff {
		return fmt.Errorf("Unknown setting %q.", c.DefaultMode)
	}
	return nil
}

func fixListen(s string) string {
	if strings.HasPrefix(s, ":") {
		return "0.0.0.0" + s
	}
	return s
}

// ListState is how a block list is doing.
type ListState struct {
	Domains int       `json:"domains"`
	Updated time.Time `json:"updated,omitzero"`
	Error   string    `json:"error,omitempty"`
}

// Filter is the running DNS filter.
type Filter struct {
	dir string // the module's folder: lists/ and clients.json

	mu        sync.Mutex
	cfg       Config
	modes     map[netip.Addr]string
	names     map[netip.Addr]string
	known     map[netip.Addr]bool
	allow     suffixSet
	listIDs   []string // bit → list id
	kidsMask  uint64
	normMask  uint64
	listState map[string]ListState
	listening string // what it answers on, while it does
	listenErr string
	refresh   chan bool

	blk     atomic.Pointer[blocker]
	cache   *cache
	stats   *stats
	up      *upstreams
	clients *clients

	// OnNewDevice is told about a device that asks for the first time.
	OnNewDevice func(ip, name string)
	// OnListsUpdated is told when the block lists were (re)loaded.
	OnListsUpdated func(domains int, errs []string)
	// Fetch downloads a block list (tests replace it).
	Fetch func(ctx context.Context, url string) ([]byte, error)
	Now   func() time.Time
}

// New makes a filter keeping its files in dir.
func New(dir string) *Filter {
	f := &Filter{dir: dir, cache: newCache(10000), listState: map[string]ListState{}, refresh: make(chan bool, 1),
		Now: time.Now}
	f.stats = newStats(f.now)
	f.up = newUpstreams()
	f.Fetch = f.up.fetch
	f.clients = loadClients(filepath.Join(dir, "clients.json"))
	f.Apply(Config{})
	return f
}

func (f *Filter) now() time.Time { return f.Now() }

// Config is the settings in use (with defaults filled in).
func (f *Filter) Config() Config {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.cfg
}

// Apply puts new settings to use. Block lists are reloaded from disk at once and downloaded in the background
// (by Run) when they are new.
func (f *Filter) Apply(c Config) {
	c = c.Normalized()
	f.mu.Lock()
	old := f.cfg
	f.cfg = c
	f.modes, f.names = map[netip.Addr]string{}, map[netip.Addr]string{}
	for _, d := range c.Devices {
		if a, err := netip.ParseAddr(d.IP); err == nil {
			f.modes[a.Unmap()] = d.Mode
			if d.Name != "" {
				f.names[a.Unmap()] = d.Name
			}
		}
	}
	f.known = map[netip.Addr]bool{}
	for _, k := range c.Known {
		if a, err := netip.ParseAddr(k); err == nil {
			f.known[a.Unmap()] = true
		}
	}
	f.allow = suffixSet{}
	for _, a := range c.Allow {
		if n := NormalizeName(strings.TrimPrefix(a, "*.")); n != "" {
			f.allow[n] = true
		}
	}
	f.mu.Unlock()
	f.up.set(c.Upstreams, c.Router)
	if !slices.Equal(old.Upstreams, c.Upstreams) || old.Router != c.Router {
		f.cache.clear()
	}
	f.stats.setHidden(c.HideQueries)
	f.rebuild()
	select {
	case f.refresh <- false:
	default:
	}
}

// listPath is where a downloaded list is kept.
func (f *Filter) listPath(id string) string {
	return filepath.Join(f.dir, "lists", safeFile(id)+".txt")
}

func safeFile(id string) string {
	b := []byte(id)
	for i, c := range b {
		if !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '-' || c == '_') {
			b[i] = '_'
		}
	}
	return string(b)
}

// rebuild loads the enabled lists from disk and the owner's own block list into a new blocker.
func (f *Filter) rebuild() {
	c := f.Config()
	b := newBlocker()
	var ids []string
	var kids, norm uint64
	state := map[string]ListState{}
	f.mu.Lock()
	for k, v := range f.listState {
		state[k] = v
	}
	f.mu.Unlock()
	bit := 0
	for _, l := range c.Lists {
		if !l.Enabled || bit >= customBit {
			continue
		}
		ids = append(ids, l.ID)
		kids |= 1 << bit
		if !l.KidsOnly {
			norm |= 1 << bit
		}
		st := state[l.ID]
		if fh, err := os.Open(f.listPath(l.ID)); err == nil {
			thisBit := bit
			n, _ := ParseList(fh, func(d string, sub bool) { b.add(thisBit, d, sub) })
			if fi, err := fh.Stat(); err == nil && st.Updated.IsZero() {
				st.Updated = fi.ModTime()
			}
			fh.Close()
			st.Domains = n
		}
		state[l.ID] = st
		bit++
	}
	for _, d := range c.Block {
		sub := true
		if n := NormalizeName(strings.TrimPrefix(d, "*.")); n != "" {
			b.add(customBit, n, sub)
		}
	}
	kids |= 1 << customBit
	norm |= 1 << customBit
	f.blk.Store(b)
	f.mu.Lock()
	f.listIDs, f.kidsMask, f.normMask, f.listState = ids, kids, norm, state
	f.mu.Unlock()
	f.cache.clear()
}

// listName is the list behind a bit, for the stats.
func (f *Filter) listName(bit int) string {
	if bit == customBit {
		return "custom"
	}
	f.mu.Lock()
	defer f.mu.Unlock()
	if bit >= 0 && bit < len(f.listIDs) {
		return f.listIDs[bit]
	}
	return ""
}

// modeFor is the setting for the device at a.
func (f *Filter) modeFor(a netip.Addr) (mode string, mask uint64) {
	f.mu.Lock()
	defer f.mu.Unlock()
	mode = f.modes[a]
	if mode == "" {
		mode = f.cfg.DefaultMode
	}
	switch mode {
	case ModeStrict:
		return mode, f.kidsMask
	case ModeOff:
		return mode, 0
	}
	return ModeNormal, f.normMask
}

func (f *Filter) allowed(name string) bool {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.allow.has(name)
}

// Verdict is what the filter would do with a name for a device setting (the admin page's "check a domain").
type Verdict struct {
	Name     string `json:"name"`
	Blocked  bool   `json:"blocked"`
	List     string `json:"list,omitempty"`
	Allowed  bool   `json:"allowed,omitempty"`   // on the owner's allow list
	SafeHost string `json:"safe_host,omitempty"` // sent to the search engine's safe search (strict)
}

// Check says what the filter does with name for a device on mode.
func (f *Filter) Check(name, mode string) Verdict {
	name = NormalizeName(name)
	v := Verdict{Name: name}
	if name == "" {
		return v
	}
	f.mu.Lock()
	mask := f.normMask
	if mode == ModeStrict {
		mask = f.kidsMask
	} else if mode == ModeOff {
		mask = 0
	}
	f.mu.Unlock()
	if f.allowed(name) {
		v.Allowed = true
		return v
	}
	if bit := f.blk.Load().match(name, mask); bit >= 0 {
		v.Blocked, v.List = true, f.listName(bit)
		return v
	}
	if mode == ModeStrict {
		v.SafeHost = safeSearchTarget(name)
	}
	return v
}

// Run answers DNS until ctx ends and keeps the block lists fresh.
func (f *Filter) Run(ctx context.Context) {
	go f.keepListsFresh(ctx)
	go f.clients.keepSaved(ctx)
	f.serve(ctx)
}

// RefreshLists asks for every enabled list to be downloaded again now.
func (f *Filter) RefreshLists() {
	select {
	case f.refresh <- true:
	default:
	}
}

const listMaxAge = 24 * time.Hour

func (f *Filter) keepListsFresh(ctx context.Context) {
	t := time.NewTicker(time.Hour)
	defer t.Stop()
	f.updateLists(ctx, false)
	for {
		select {
		case <-ctx.Done():
			return
		case force := <-f.refresh:
			f.updateLists(ctx, force)
		case <-t.C:
			f.updateLists(ctx, false)
		}
	}
}

// updateLists downloads the enabled lists that are missing or older than a day (all of them when force).
func (f *Filter) updateLists(ctx context.Context, force bool) {
	c := f.Config()
	changed := false
	var errs []string
	for _, l := range c.Lists {
		if !l.Enabled {
			continue
		}
		path := f.listPath(l.ID)
		if fi, err := os.Stat(path); err == nil && !force && f.now().Sub(fi.ModTime()) < listMaxAge {
			continue
		}
		cctx, cancel := context.WithTimeout(ctx, 2*time.Minute)
		body, err := f.Fetch(cctx, l.URL)
		cancel()
		if ctx.Err() != nil {
			return
		}
		f.mu.Lock()
		st := f.listState[l.ID]
		f.mu.Unlock()
		if err == nil {
			n, _ := ParseList(strings.NewReader(string(body)), func(string, bool) {})
			if n == 0 {
				err = errors.New("the list had no domains in it")
			}
		}
		if err == nil {
			err = writeFileAtomic(path, body)
		}
		if err != nil {
			st.Error = err.Error()
			errs = append(errs, l.Name+": "+err.Error())
		} else {
			st.Error, st.Updated = "", f.now()
			changed = true
		}
		f.mu.Lock()
		f.listState[l.ID] = st
		f.mu.Unlock()
	}
	if changed {
		f.rebuild()
	}
	if (changed || len(errs) > 0) && f.OnListsUpdated != nil {
		f.OnListsUpdated(f.blk.Load().size(), errs)
	}
}

func writeFileAtomic(path string, body []byte) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, body, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, path)
}

// Status is the filter as the admin page shows it.
type Status struct {
	Listening string               `json:"listening,omitempty"`
	Error     string               `json:"error,omitempty"`
	Domains   int                  `json:"domains"`
	Lists     map[string]ListState `json:"lists"`
	Cache     int                  `json:"cache"`
}

// Status says whether it answers DNS and how the lists are doing.
func (f *Filter) Status() Status {
	f.mu.Lock()
	st := Status{Listening: f.listening, Error: f.listenErr, Lists: map[string]ListState{}}
	for k, v := range f.listState {
		st.Lists[k] = v
	}
	f.mu.Unlock()
	st.Domains = f.blk.Load().size()
	st.Cache = f.cache.len()
	return st
}

// Stats is today's numbers and the latest lookups.
func (f *Filter) Stats() StatsView {
	v := f.stats.view(10)
	for i := range v.TopClients {
		v.TopClients[i].Name = f.deviceName(v.TopClients[i].IP)
	}
	return v
}

// Recent is the latest lookups, newest first, optionally for one device or only the blocked ones.
func (f *Filter) Recent(ip string, blockedOnly bool, n int) []Query {
	return f.stats.recent(ip, blockedOnly, n)
}

// Devices is every device that has asked, with the owner's setting for it.
func (f *Filter) Devices() []SeenDevice {
	list := f.clients.list()
	f.mu.Lock()
	for i := range list {
		a, _ := netip.ParseAddr(list[i].IP)
		list[i].Mode = f.modes[a]
		if n := f.names[a]; n != "" {
			list[i].Name = n
		}
		_, set := f.modes[a]
		list[i].New = !set && !f.known[a]
	}
	f.mu.Unlock()
	return list
}

func (f *Filter) deviceName(ip string) string {
	a, err := netip.ParseAddr(ip)
	if err != nil {
		return ""
	}
	f.mu.Lock()
	n := f.names[a]
	f.mu.Unlock()
	if n != "" {
		return n
	}
	return f.clients.name(ip)
}

// Resolve answers one DNS message from client. It returns nil when the message should be dropped.
func (f *Filter) Resolve(ctx context.Context, q []byte, client netip.Addr) []byte {
	client = client.Unmap()
	var p dnsmessage.Parser
	h, err := p.Start(q)
	if err != nil || h.Response {
		return nil
	}
	if !localClient(client) {
		return reply(h, nil, dnsmessage.RCodeRefused)
	}
	question, err := p.Question()
	if err != nil || h.OpCode != 0 {
		return reply(h, nil, dnsmessage.RCodeFormatError)
	}
	name := NormalizeName(question.Name.String())
	started := f.now()
	rec := Query{At: started, Client: client.String(), Name: name, Type: typeName(question.Type)}
	f.seen(client)
	defer func() {
		rec.Ms = int(f.now().Sub(started) / time.Millisecond)
		f.stats.add(rec)
	}()

	mode, mask := f.modeFor(client)
	if name != "" && mode != ModeOff && !f.allowed(name) {
		if bit := f.blk.Load().match(name, mask); bit >= 0 {
			rec.Result, rec.List = "blocked", f.listName(bit)
			return blockedReply(h, question)
		}
	}
	if local, nx := localName(name, question.Type); local {
		if nx || !f.up.hasRouter() {
			rec.Result = "local"
			return reply(h, &question, dnsmessage.RCodeNameError)
		}
		resp, err := f.up.askRouter(ctx, q)
		if err != nil {
			rec.Result = "failed"
			return reply(h, &question, dnsmessage.RCodeServerFailure)
		}
		rec.Result = "local"
		return resp
	}
	if mode == ModeStrict {
		if target := safeSearchTarget(name); target != "" {
			if resp := f.safeSearch(ctx, h, question, target); resp != nil {
				rec.Result = "safesearch"
				return resp
			}
		}
	}
	key := cacheKey(name, question.Type, question.Class)
	if resp := f.cache.get(key, h.ID, question, f.now()); resp != nil {
		rec.Result = "cached"
		if mode != ModeOff {
			if bit := f.cnameBlocked(resp, mask); bit >= 0 {
				rec.Result, rec.List = "blocked", f.listName(bit)
				return blockedReply(h, question)
			}
		}
		return resp
	}
	resp, err := f.up.ask(ctx, q)
	if err != nil {
		rec.Result = "failed"
		return reply(h, &question, dnsmessage.RCodeServerFailure)
	}
	f.cache.put(key, resp, f.now())
	if mode != ModeOff {
		if bit := f.cnameBlocked(resp, mask); bit >= 0 {
			rec.Result, rec.List = "blocked", f.listName(bit)
			return blockedReply(h, question)
		}
	}
	rec.Result = "ok"
	return resp
}

// cnameBlocked looks through an answer's CNAME chain for a blocked name (trackers hiding behind a site's own
// domain), returning the list bit or -1.
func (f *Filter) cnameBlocked(resp []byte, mask uint64) int {
	var m dnsmessage.Message
	if m.Unpack(resp) != nil {
		return -1
	}
	b := f.blk.Load()
	for _, a := range m.Answers {
		if c, ok := a.Body.(*dnsmessage.CNAMEResource); ok {
			n := NormalizeName(c.CNAME.String())
			if n != "" && !f.allowed(n) {
				if bit := b.match(n, mask); bit >= 0 {
					return bit
				}
			}
		}
	}
	return -1
}

// safeSearch answers a search engine's name with its safe-search address: a CNAME to the safe host and the
// safe host's own addresses.
func (f *Filter) safeSearch(ctx context.Context, h dnsmessage.Header, q dnsmessage.Question, target string) []byte {
	tname, err := dnsmessage.NewName(target + ".")
	if err != nil {
		return nil
	}
	tq := dnsmessage.Question{Name: tname, Type: q.Type, Class: q.Class}
	key := cacheKey(target, q.Type, q.Class)
	resp := f.cache.get(key, 0, tq, f.now())
	if resp == nil {
		ask, err := buildQuery(0, tq)
		if err != nil {
			return nil
		}
		if resp, err = f.up.ask(ctx, ask); err != nil {
			return nil
		}
		f.cache.put(key, resp, f.now())
	}
	var m dnsmessage.Message
	if m.Unpack(resp) != nil {
		return nil
	}
	out := dnsmessage.Message{Header: dnsmessage.Header{ID: h.ID, Response: true, RecursionDesired: h.RecursionDesired,
		RecursionAvailable: true}, Questions: []dnsmessage.Question{q}}
	out.Answers = append(out.Answers, dnsmessage.Resource{
		Header: dnsmessage.ResourceHeader{Name: q.Name, Type: dnsmessage.TypeCNAME, Class: q.Class, TTL: 300},
		Body:   &dnsmessage.CNAMEResource{CNAME: tname}})
	out.Answers = append(out.Answers, m.Answers...)
	b, err := out.Pack()
	if err != nil {
		return nil
	}
	return b
}

// seen notes a device that asked, telling OnNewDevice the first time.
func (f *Filter) seen(a netip.Addr) {
	if f.clients.touch(a.String(), f.now()) && f.OnNewDevice != nil {
		go func() {
			name := ""
			if f.up.hasRouter() {
				ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
				name = f.up.reverse(ctx, a)
				cancel()
				if name != "" {
					f.clients.setName(a.String(), name)
				}
			}
			f.OnNewDevice(a.String(), name)
		}()
	}
}

// localClient: only the home network, this machine and Tailscale may ask (AuraCore is never an open resolver).
func localClient(a netip.Addr) bool {
	return a.IsLoopback() || a.IsPrivate() || a.IsLinkLocalUnicast() || cgnat.Contains(a)
}

var cgnat = netip.MustParsePrefix("100.64.0.0/10")

// localName says whether name belongs on the home network (single-label names, .local, .lan, .home.arpa,
// reverse lookups of private addresses). nx: answer "no such name" without asking anyone (mDNS names).
func localName(name string, t dnsmessage.Type) (local, nx bool) {
	if name == "" {
		return false, false
	}
	if !strings.Contains(name, ".") {
		return true, false
	}
	if strings.HasSuffix(name, ".local") {
		return true, true
	}
	for _, s := range []string{".lan", ".home", ".home.arpa", ".internal", ".localdomain", ".router"} {
		if strings.HasSuffix(name, s) {
			return true, false
		}
	}
	if t == dnsmessage.TypePTR {
		if a, ok := ptrAddr(name); ok && (a.IsPrivate() || a.IsLoopback() || a.IsLinkLocalUnicast() || cgnat.Contains(a)) {
			return true, false
		}
	}
	return false, false
}

// ptrAddr reads an IPv4 reverse name (4.3.2.1.in-addr.arpa); IPv6 private reverse names are matched by prefix.
func ptrAddr(name string) (netip.Addr, bool) {
	if rest, ok := strings.CutSuffix(name, ".in-addr.arpa"); ok {
		p := strings.Split(rest, ".")
		if len(p) != 4 {
			return netip.Addr{}, false
		}
		slices.Reverse(p)
		a, err := netip.ParseAddr(strings.Join(p, "."))
		return a, err == nil
	}
	if strings.HasSuffix(name, ".ip6.arpa") {
		// fc00::/7 and fe80::/10, written backwards: ….c.f.ip6.arpa, ….d.f.ip6.arpa, ….8.e.f.ip6.arpa …
		for _, s := range []string{".c.f.ip6.arpa", ".d.f.ip6.arpa", ".8.e.f.ip6.arpa", ".9.e.f.ip6.arpa", ".a.e.f.ip6.arpa", ".b.e.f.ip6.arpa"} {
			if strings.HasSuffix(name, s) {
				return netip.MustParseAddr("fd00::1"), true
			}
		}
	}
	return netip.Addr{}, false
}

func typeName(t dnsmessage.Type) string {
	s := t.String()
	return strings.TrimPrefix(s, "Type")
}
