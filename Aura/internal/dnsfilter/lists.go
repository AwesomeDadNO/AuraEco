// Package dnsfilter is AuraGuard's DNS filter: AuraCore answers DNS for the home network (like Pi-hole or
// AdGuard Home) and refuses known ad, tracker, malware and phishing domains from maintained block lists, with a
// stricter setting for children's devices (adult and gambling sites blocked, safe search forced). Everything
// else is passed on encrypted (DNS over HTTPS) to the upstream the owner picks.
package dnsfilter

import (
	"bufio"
	"io"
	"net/netip"
	"strings"
)

// List is one block list AuraCore downloads and keeps up to date.
type List struct {
	ID       string `json:"id"`
	Name     string `json:"name"`
	URL      string `json:"url"`
	Category string `json:"category"` // ads, malware, phishing, adult, gambling, other
	Enabled  bool   `json:"enabled"`
	// KidsOnly lists apply only to devices on the strict (children's) setting.
	KidsOnly bool `json:"kids_only,omitempty"`
}

// Categories a list can have.
var Categories = map[string]bool{"ads": true, "malware": true, "phishing": true, "adult": true, "gambling": true, "other": true}

// MaxLists is how many block lists can be set up (each has a bit in a 64-bit mask; the last bits are AuraCore's).
const MaxLists = 40

// The bits after the lists: the owner's own block list.
const customBit = 63

// DefaultLists are well-known, maintained lists. Ads and trackers, malware and phishing are on for everyone;
// adult and gambling only for devices set to strict.
func DefaultLists() []List {
	return []List{
		{ID: "ads", Name: "Ads and trackers (StevenBlack)", URL: "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts", Category: "ads", Enabled: true},
		{ID: "malware", Name: "Malware (URLhaus)", URL: "https://urlhaus.abuse.ch/downloads/hostfile/", Category: "malware", Enabled: true},
		{ID: "phishing", Name: "Phishing (Phishing Army)", URL: "https://phishing.army/download/phishing_army_blocklist.txt", Category: "phishing", Enabled: true},
		{ID: "adult", Name: "Adult sites (StevenBlack)", URL: "https://raw.githubusercontent.com/StevenBlack/hosts/master/alternates/porn-only/hosts", Category: "adult", Enabled: true, KidsOnly: true},
		{ID: "gambling", Name: "Gambling (StevenBlack)", URL: "https://raw.githubusercontent.com/StevenBlack/hosts/master/alternates/gambling-only/hosts", Category: "gambling", Enabled: true, KidsOnly: true},
	}
}

// NormalizeName lower-cases a domain name and drops the trailing dot. It returns "" for something that is not a
// plain host name.
func NormalizeName(s string) string {
	s = strings.ToLower(strings.TrimSpace(s))
	s = strings.TrimSuffix(s, ".")
	if s == "" || len(s) > 253 {
		return ""
	}
	for i := 0; i < len(s); i++ {
		c := s[i]
		if !(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '-' || c == '.' || c == '_') {
			return ""
		}
	}
	if strings.HasPrefix(s, ".") || strings.Contains(s, "..") {
		return ""
	}
	return s
}

// hostsSkip are names hosts files list for the machine itself, never blocked.
var hostsSkip = map[string]bool{"localhost": true, "localhost.localdomain": true, "local": true, "broadcasthost": true,
	"ip6-localhost": true, "ip6-loopback": true, "ip6-localnet": true, "ip6-mcastprefix": true, "ip6-allnodes": true,
	"ip6-allrouters": true, "ip6-allhosts": true, "0.0.0.0": true}

// ParseList reads a block list and calls add for each domain. It understands hosts files ("0.0.0.0 example.com"),
// plain domain lists, "*.example.com" and the simple Adblock form "||example.com^". Wildcard and adblock entries
// block the domain and everything under it (sub is true); the others block that exact name. Lines it does not
// understand (comments, exceptions, rules with paths or options) are skipped.
func ParseList(r io.Reader, add func(domain string, sub bool)) (int, error) {
	sc := bufio.NewScanner(r)
	sc.Buffer(make([]byte, 64<<10), 1<<20)
	n := 0
	for sc.Scan() {
		line := sc.Text()
		if i := strings.IndexByte(line, '#'); i >= 0 {
			line = line[:i]
		}
		line = strings.TrimSpace(line)
		if line == "" || line[0] == '!' || line[0] == '[' || strings.HasPrefix(line, "@@") {
			continue
		}
		if strings.HasPrefix(line, "||") {
			rest := strings.TrimSuffix(line[2:], "^")
			if strings.ContainsAny(rest, "^$/*|") {
				continue
			}
			if d := NormalizeName(rest); d != "" && strings.Contains(d, ".") {
				add(d, true)
				n++
			}
			continue
		}
		f := strings.Fields(line)
		if len(f) >= 2 {
			if _, err := netip.ParseAddr(f[0]); err != nil {
				continue
			}
			for _, name := range f[1:] {
				if d := NormalizeName(name); d != "" && !hostsSkip[d] && strings.Contains(d, ".") {
					add(d, false)
					n++
				}
			}
			continue
		}
		sub := false
		name := f[0]
		if strings.HasPrefix(name, "*.") {
			sub, name = true, name[2:]
		}
		if d := NormalizeName(name); d != "" && strings.Contains(d, ".") {
			if _, err := netip.ParseAddr(d); err == nil {
				continue
			}
			add(d, sub)
			n++
		}
	}
	return n, sc.Err()
}

// blocker answers "is this name on a list?". Each name carries a mask with a bit per list.
type blocker struct {
	exact map[string]uint64
	sub   map[string]uint64
}

func newBlocker() *blocker {
	return &blocker{exact: map[string]uint64{}, sub: map[string]uint64{}}
}

func (b *blocker) add(bit int, domain string, sub bool) {
	if sub {
		b.sub[domain] |= 1 << bit
	} else {
		b.exact[domain] |= 1 << bit
	}
}

// match returns the lowest list bit that blocks name among those in mask, or -1.
func (b *blocker) match(name string, mask uint64) int {
	if b == nil || mask == 0 {
		return -1
	}
	hit := b.exact[name] & mask
	for n := name; ; {
		hit |= b.sub[n] & mask
		i := strings.IndexByte(n, '.')
		if i < 0 {
			break
		}
		n = n[i+1:]
	}
	if hit == 0 {
		return -1
	}
	for i := 0; i < 64; i++ {
		if hit&(1<<i) != 0 {
			return i
		}
	}
	return -1
}

// size is the number of names on the lists (a name on two lists counts once per form).
func (b *blocker) size() int {
	if b == nil {
		return 0
	}
	return len(b.exact) + len(b.sub)
}

// suffixSet matches a name and everything under it (the owner's allow list).
type suffixSet map[string]bool

func (s suffixSet) has(name string) bool {
	for n := name; ; {
		if s[n] {
			return true
		}
		i := strings.IndexByte(n, '.')
		if i < 0 {
			return false
		}
		n = n[i+1:]
	}
}

// safeSearchTarget is where a search engine's own "safe search" lives, for children's devices.
func safeSearchTarget(name string) string {
	switch name {
	case "www.bing.com", "bing.com":
		return "strict.bing.com"
	case "duckduckgo.com", "www.duckduckgo.com", "start.duckduckgo.com", "html.duckduckgo.com":
		return "safe.duckduckgo.com"
	case "www.youtube.com", "youtube.com", "m.youtube.com", "youtubei.googleapis.com", "youtube.googleapis.com",
		"www.youtube-nocookie.com":
		return "restrict.youtube.com"
	}
	n := strings.TrimPrefix(name, "www.")
	if rest, ok := strings.CutPrefix(n, "google."); ok {
		parts := strings.Split(rest, ".")
		if len(parts) <= 2 {
			for _, p := range parts {
				if len(p) < 2 || len(p) > 3 || strings.Trim(p, "abcdefghijklmnopqrstuvwxyz") != "" {
					return ""
				}
			}
			return "forcesafesearch.google.com"
		}
	}
	return ""
}
