package dnsfilter

import (
	"strconv"
	"sync"
	"time"

	"golang.org/x/net/dns/dnsmessage"
)

// blockedTTL is how long a device may remember a blocked answer.
const blockedTTL = 60

// reply is an answer with no records: rcode, and the question when there is one.
func reply(h dnsmessage.Header, q *dnsmessage.Question, rcode dnsmessage.RCode) []byte {
	m := dnsmessage.Message{Header: dnsmessage.Header{ID: h.ID, Response: true, OpCode: h.OpCode,
		RecursionDesired: h.RecursionDesired, RecursionAvailable: true, RCode: rcode}}
	if q != nil {
		m.Questions = []dnsmessage.Question{*q}
	}
	b, err := m.Pack()
	if err != nil {
		return nil
	}
	return b
}

// blockedReply answers a blocked name the way Pi-hole does by default: 0.0.0.0 or :: for addresses, nothing
// for other kinds of record. Devices give up at once instead of waiting.
func blockedReply(h dnsmessage.Header, q dnsmessage.Question) []byte {
	m := dnsmessage.Message{Header: dnsmessage.Header{ID: h.ID, Response: true, RecursionDesired: h.RecursionDesired,
		RecursionAvailable: true}, Questions: []dnsmessage.Question{q}}
	rh := dnsmessage.ResourceHeader{Name: q.Name, Type: q.Type, Class: q.Class, TTL: blockedTTL}
	switch q.Type {
	case dnsmessage.TypeA:
		m.Answers = []dnsmessage.Resource{{Header: rh, Body: &dnsmessage.AResource{}}}
	case dnsmessage.TypeAAAA:
		m.Answers = []dnsmessage.Resource{{Header: rh, Body: &dnsmessage.AAAAResource{}}}
	}
	b, err := m.Pack()
	if err != nil {
		return nil
	}
	return b
}

// buildQuery is a plain recursive query for q.
func buildQuery(id uint16, q dnsmessage.Question) ([]byte, error) {
	m := dnsmessage.Message{Header: dnsmessage.Header{ID: id, RecursionDesired: true}, Questions: []dnsmessage.Question{q}}
	return m.Pack()
}

// truncate is the answer for a UDP client that cannot take the whole of resp: the header with TC set, so it
// asks again over TCP.
func truncate(resp []byte) []byte {
	var p dnsmessage.Parser
	h, err := p.Start(resp)
	if err != nil {
		return nil
	}
	q, err := p.Question()
	h.Truncated = true
	m := dnsmessage.Message{Header: h}
	if err == nil {
		m.Questions = []dnsmessage.Question{q}
	}
	b, _ := m.Pack()
	return b
}

// udpLimit is the largest answer the asker takes over UDP (512, or its EDNS size).
func udpLimit(q []byte) int {
	var m dnsmessage.Message
	if m.Unpack(q) != nil {
		return 512
	}
	for _, r := range m.Additionals {
		if r.Header.Type == dnsmessage.TypeOPT {
			if n := int(r.Header.Class); n > 512 {
				return min(n, 4096)
			}
		}
	}
	return 512
}

func cacheKey(name string, t dnsmessage.Type, c dnsmessage.Class) string {
	return name + "|" + strconv.Itoa(int(t)) + "|" + strconv.Itoa(int(c))
}

// cache keeps upstream answers for as long as their TTL says (at most an hour).
type cache struct {
	mu  sync.Mutex
	max int
	m   map[string]cacheEntry
}

type cacheEntry struct {
	msg     []byte
	stored  time.Time
	expires time.Time
}

func newCache(max int) *cache { return &cache{max: max, m: map[string]cacheEntry{}} }

func (c *cache) clear() {
	c.mu.Lock()
	c.m = map[string]cacheEntry{}
	c.mu.Unlock()
}

func (c *cache) len() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return len(c.m)
}

func (c *cache) put(key string, resp []byte, now time.Time) {
	var m dnsmessage.Message
	if m.Unpack(resp) != nil || m.Truncated {
		return
	}
	if m.RCode != dnsmessage.RCodeSuccess && m.RCode != dnsmessage.RCodeNameError {
		return
	}
	ttl := -1
	for _, list := range [][]dnsmessage.Resource{m.Answers, m.Authorities} {
		for _, r := range list {
			if r.Header.Type == dnsmessage.TypeOPT {
				continue
			}
			t := int(r.Header.TTL)
			if soa, ok := r.Body.(*dnsmessage.SOAResource); ok && int(soa.MinTTL) < t {
				t = int(soa.MinTTL)
			}
			if ttl < 0 || t < ttl {
				ttl = t
			}
		}
	}
	if ttl < 0 {
		ttl = 60
	}
	ttl = min(ttl, 3600)
	if ttl <= 0 {
		return
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if len(c.m) >= c.max {
		for k, e := range c.m {
			if now.After(e.expires) {
				delete(c.m, k)
			}
		}
		for k := range c.m {
			if len(c.m) < c.max*9/10 {
				break
			}
			delete(c.m, k)
		}
	}
	c.m[key] = cacheEntry{msg: append([]byte(nil), resp...), stored: now, expires: now.Add(time.Duration(ttl) * time.Second)}
}

// get is a cached answer for the asker: its id and question, the TTLs counted down.
func (c *cache) get(key string, id uint16, q dnsmessage.Question, now time.Time) []byte {
	c.mu.Lock()
	e, ok := c.m[key]
	if ok && !now.Before(e.expires) {
		delete(c.m, key)
		ok = false
	}
	c.mu.Unlock()
	if !ok {
		return nil
	}
	var m dnsmessage.Message
	if m.Unpack(e.msg) != nil {
		return nil
	}
	gone := uint32(now.Sub(e.stored) / time.Second)
	for _, list := range [][]dnsmessage.Resource{m.Answers, m.Authorities, m.Additionals} {
		for i := range list {
			if list[i].Header.Type == dnsmessage.TypeOPT {
				continue
			}
			if list[i].Header.TTL > gone {
				list[i].Header.TTL -= gone
			} else {
				list[i].Header.TTL = 0
			}
		}
	}
	m.ID = id
	m.Questions = []dnsmessage.Question{q}
	b, err := m.Pack()
	if err != nil {
		return nil
	}
	return b
}
