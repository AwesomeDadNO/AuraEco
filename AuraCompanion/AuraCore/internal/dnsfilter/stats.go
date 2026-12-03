package dnsfilter

import (
	"cmp"
	"context"
	"encoding/json"
	"net/netip"
	"os"
	"path/filepath"
	"slices"
	"sync"
	"time"
)

// Query is one lookup, for the admin page's list.
type Query struct {
	At     time.Time `json:"at"`
	Client string    `json:"client"`
	Name   string    `json:"name"`
	Type   string    `json:"type"`
	Result string    `json:"result"` // ok, cached, blocked, safesearch, local, failed
	List   string    `json:"list,omitempty"`
	Ms     int       `json:"ms"`
}

// Count is a name or device with how many times.
type Count struct {
	Key  string `json:"key,omitempty"`
	IP   string `json:"ip,omitempty"`
	Name string `json:"name,omitempty"`
	N    int    `json:"n"`
}

// StatsView is today's numbers.
type StatsView struct {
	Day           string         `json:"day"`
	Queries       int            `json:"queries"`
	Blocked       int            `json:"blocked"`
	Cached        int            `json:"cached"`
	Failed        int            `json:"failed"`
	ByList        map[string]int `json:"by_list"`
	Hours         [24][2]int     `json:"hours"` // [queries, blocked] per hour
	TopBlocked    []Count        `json:"top_blocked"`
	TopClients    []Count        `json:"top_clients"`
	QueriesHidden bool           `json:"queries_hidden,omitempty"`
}

const (
	recentMax = 1000
	keysMax   = 5000
)

type stats struct {
	mu      sync.Mutex
	now     func() time.Time
	hidden  bool
	day     string
	v       StatsView
	blocked map[string]int
	clients map[string]int
	ring    []Query
	next    int
}

func newStats(now func() time.Time) *stats {
	s := &stats{now: now}
	s.reset(now().Format("2006-01-02"))
	return s
}

func (s *stats) reset(day string) {
	s.day = day
	s.v = StatsView{Day: day, ByList: map[string]int{}}
	s.blocked, s.clients = map[string]int{}, map[string]int{}
}

func (s *stats) setHidden(h bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if h && !s.hidden {
		s.ring, s.next = nil, 0
		s.blocked = map[string]int{}
	}
	s.hidden = h
}

func (s *stats) add(q Query) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if day := q.At.Format("2006-01-02"); day != s.day {
		s.reset(day)
	}
	s.v.Queries++
	hr := q.At.Hour()
	s.v.Hours[hr][0]++
	switch q.Result {
	case "blocked":
		s.v.Blocked++
		s.v.Hours[hr][1]++
		s.v.ByList[q.List]++
		if !s.hidden {
			bump(s.blocked, q.Name)
		}
	case "cached":
		s.v.Cached++
	case "failed":
		s.v.Failed++
	}
	bump(s.clients, q.Client)
	if s.hidden {
		return
	}
	if len(s.ring) < recentMax {
		s.ring = append(s.ring, q)
	} else {
		s.ring[s.next] = q
	}
	s.next = (s.next + 1) % recentMax
}

func bump(m map[string]int, k string) {
	if _, ok := m[k]; ok || len(m) < keysMax {
		m[k]++
	}
}

func top(m map[string]int, n int, ip bool) []Count {
	out := make([]Count, 0, len(m))
	for k, v := range m {
		c := Count{N: v}
		if ip {
			c.IP = k
		} else {
			c.Key = k
		}
		out = append(out, c)
	}
	slices.SortFunc(out, func(a, b Count) int {
		if a.N != b.N {
			return b.N - a.N
		}
		return cmp.Compare(a.Key+a.IP, b.Key+b.IP)
	})
	if len(out) > n {
		out = out[:n]
	}
	return out
}

func (s *stats) view(n int) StatsView {
	s.mu.Lock()
	defer s.mu.Unlock()
	if day := s.now().Format("2006-01-02"); day != s.day {
		s.reset(day)
	}
	v := s.v
	v.ByList = map[string]int{}
	for k, x := range s.v.ByList {
		v.ByList[k] = x
	}
	v.TopBlocked = top(s.blocked, n, false)
	v.TopClients = top(s.clients, n, true)
	v.QueriesHidden = s.hidden
	return v
}

// recent is the newest lookups first.
func (s *stats) recent(ip string, blockedOnly bool, n int) []Query {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := []Query{}
	for i := 0; i < len(s.ring) && len(out) < n; i++ {
		j := (s.next - 1 - i + 2*recentMax) % recentMax
		if j >= len(s.ring) {
			continue
		}
		q := s.ring[j]
		if ip != "" && q.Client != ip {
			continue
		}
		if blockedOnly && q.Result != "blocked" {
			continue
		}
		out = append(out, q)
	}
	return out
}

// SeenDevice is a device that has asked the filter.
type SeenDevice struct {
	IP    string    `json:"ip"`
	Name  string    `json:"name,omitempty"`
	First time.Time `json:"first"`
	Last  time.Time `json:"last"`
	Mode  string    `json:"mode,omitempty"` // the owner's setting; empty: the default
	New   bool      `json:"new,omitempty"`  // the owner has not looked at it yet
}

// clients remembers every device that has asked (kept in clients.json), so a new one can be told about.
type clients struct {
	mu    sync.Mutex
	path  string
	m     map[string]*SeenDevice
	dirty bool
}

func loadClients(path string) *clients {
	c := &clients{path: path, m: map[string]*SeenDevice{}}
	if b, err := os.ReadFile(path); err == nil {
		var list []SeenDevice
		if json.Unmarshal(b, &list) == nil {
			for i := range list {
				d := list[i]
				c.m[d.IP] = &d
			}
		}
	}
	return c
}

// touch notes ip as seen now; true the first time ever.
func (c *clients) touch(ip string, now time.Time) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	if d, ok := c.m[ip]; ok {
		if now.Sub(d.Last) > time.Minute {
			d.Last, c.dirty = now, true
		}
		return false
	}
	if len(c.m) >= 2000 {
		return false
	}
	c.m[ip] = &SeenDevice{IP: ip, First: now, Last: now}
	c.dirty = true
	return true
}

func (c *clients) setName(ip, name string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if d, ok := c.m[ip]; ok {
		d.Name, c.dirty = name, true
	}
}

func (c *clients) name(ip string) string {
	c.mu.Lock()
	defer c.mu.Unlock()
	if d, ok := c.m[ip]; ok {
		return d.Name
	}
	return ""
}

func (c *clients) list() []SeenDevice {
	c.mu.Lock()
	defer c.mu.Unlock()
	out := make([]SeenDevice, 0, len(c.m))
	for _, d := range c.m {
		out = append(out, *d)
	}
	slices.SortFunc(out, func(a, b SeenDevice) int {
		x, _ := netip.ParseAddr(a.IP)
		y, _ := netip.ParseAddr(b.IP)
		return x.Compare(y)
	})
	return out
}

func (c *clients) save() {
	c.mu.Lock()
	if !c.dirty {
		c.mu.Unlock()
		return
	}
	list := make([]SeenDevice, 0, len(c.m))
	for _, d := range c.m {
		list = append(list, *d)
	}
	c.dirty = false
	c.mu.Unlock()
	if b, err := json.Marshal(list); err == nil {
		_ = os.MkdirAll(filepath.Dir(c.path), 0o700)
		_ = writeFileAtomic(c.path, b)
	}
}

func (c *clients) keepSaved(ctx context.Context) {
	t := time.NewTicker(time.Minute)
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			c.save()
			return
		case <-t.C:
			c.save()
		}
	}
}
