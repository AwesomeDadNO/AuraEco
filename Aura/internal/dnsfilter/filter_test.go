package dnsfilter

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"os"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"golang.org/x/net/dns/dnsmessage"
)

func TestParseList(t *testing.T) {
	src := `# a hosts file
0.0.0.0 ads.example.com tracker.example.net # two on a line
127.0.0.1 localhost
::1 ip6-localhost
plain.example.org
*.wild.example.com
||adblock.example.com^
||path.example.com/ads^
@@||allowed.example.com^
! comment
not a domain!
10.0.0.1
`
	got := map[string]bool{}
	n, err := ParseList(strings.NewReader(src), func(d string, sub bool) {
		if sub {
			d = "*." + d
		}
		got[d] = true
	})
	if err != nil {
		t.Fatal(err)
	}
	want := []string{"ads.example.com", "tracker.example.net", "plain.example.org", "*.wild.example.com", "*.adblock.example.com"}
	if n != len(want) || len(got) != len(want) {
		t.Fatalf("got %d %v, want %v", n, got, want)
	}
	for _, w := range want {
		if !got[w] {
			t.Errorf("missing %s in %v", w, got)
		}
	}
}

func TestBlockerMatch(t *testing.T) {
	b := newBlocker()
	b.add(0, "ads.example.com", false)
	b.add(1, "bad.example", true)
	b.add(customBit, "mine.example", true)
	cases := []struct {
		name string
		mask uint64
		want int
	}{
		{"ads.example.com", 1, 0},
		{"x.ads.example.com", 1, -1}, // exact only
		{"bad.example", 3, 1},
		{"deep.sub.bad.example", 3, 1},
		{"deep.sub.bad.example", 1, -1}, // list 1 not for this device
		{"a.mine.example", 1 << customBit, customBit},
		{"example.com", 3, -1},
	}
	for _, c := range cases {
		if got := b.match(c.name, c.mask); got != c.want {
			t.Errorf("match(%s, %b) = %d, want %d", c.name, c.mask, got, c.want)
		}
	}
}

func TestSafeSearchTarget(t *testing.T) {
	for name, want := range map[string]string{
		"www.google.com": "forcesafesearch.google.com", "google.no": "forcesafesearch.google.com",
		"www.google.co.uk": "forcesafesearch.google.com", "www.bing.com": "strict.bing.com",
		"duckduckgo.com": "safe.duckduckgo.com", "m.youtube.com": "restrict.youtube.com",
		"mail.google.com": "", "google.evil.example.com": "", "example.com": "",
	} {
		if got := safeSearchTarget(name); got != want {
			t.Errorf("%s: got %q, want %q", name, got, want)
		}
	}
}

// fakeDNS answers A queries with 93.184.216.34 (and a CNAME to cdn.tracker.example for cloaked.example.org),
// counting the questions it gets.
func fakeDNS(t *testing.T) (addr string, asked *atomic.Int32) {
	t.Helper()
	pc, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { pc.Close() })
	asked = &atomic.Int32{}
	go func() {
		buf := make([]byte, 4096)
		for {
			n, from, err := pc.ReadFrom(buf)
			if err != nil {
				return
			}
			asked.Add(1)
			var m dnsmessage.Message
			if m.Unpack(buf[:n]) != nil || len(m.Questions) == 0 {
				continue
			}
			q := m.Questions[0]
			out := dnsmessage.Message{Header: dnsmessage.Header{ID: m.ID, Response: true, RecursionAvailable: true},
				Questions: m.Questions}
			name := q.Name
			if strings.EqualFold(q.Name.String(), "cloaked.example.org.") {
				cn := dnsmessage.MustNewName("cdn.tracker.example.")
				out.Answers = append(out.Answers, dnsmessage.Resource{Header: dnsmessage.ResourceHeader{Name: q.Name,
					Type: dnsmessage.TypeCNAME, Class: q.Class, TTL: 300}, Body: &dnsmessage.CNAMEResource{CNAME: cn}})
				name = cn
			}
			if q.Type == dnsmessage.TypeA {
				out.Answers = append(out.Answers, dnsmessage.Resource{Header: dnsmessage.ResourceHeader{Name: name,
					Type: dnsmessage.TypeA, Class: q.Class, TTL: 300}, Body: &dnsmessage.AResource{A: [4]byte{93, 184, 216, 34}}})
			}
			b, _ := out.Pack()
			pc.WriteTo(b, from)
		}
	}()
	return pc.LocalAddr().String(), asked
}

func query(t *testing.T, name string, typ dnsmessage.Type) []byte {
	t.Helper()
	q, err := buildQuery(4242, dnsmessage.Question{Name: dnsmessage.MustNewName(name + "."), Type: typ, Class: dnsmessage.ClassINET})
	if err != nil {
		t.Fatal(err)
	}
	return q
}

func answer(t *testing.T, resp []byte) (dnsmessage.Message, string) {
	t.Helper()
	var m dnsmessage.Message
	if err := m.Unpack(resp); err != nil {
		t.Fatalf("bad answer: %v", err)
	}
	var parts []string
	for _, a := range m.Answers {
		switch b := a.Body.(type) {
		case *dnsmessage.AResource:
			parts = append(parts, netip.AddrFrom4(b.A).String())
		case *dnsmessage.AAAAResource:
			parts = append(parts, netip.AddrFrom16(b.AAAA).String())
		case *dnsmessage.CNAMEResource:
			parts = append(parts, "cname:"+b.CNAME.String())
		}
	}
	return m, strings.Join(parts, ",")
}

func testFilter(t *testing.T) (*Filter, *atomic.Int32) {
	t.Helper()
	dir := t.TempDir()
	addr, asked := fakeDNS(t)
	f := New(dir)
	lists := map[string]string{
		"https://lists.test/ads":   "0.0.0.0 ads.example.com\n0.0.0.0 cdn.tracker.example\n",
		"https://lists.test/adult": "0.0.0.0 adult.example.com\n",
	}
	f.Fetch = func(_ context.Context, url string) ([]byte, error) {
		if s, ok := lists[url]; ok {
			return []byte(s), nil
		}
		return nil, errors.New("not found")
	}
	f.Apply(Config{Upstreams: []string{addr}, Lists: []List{
		{ID: "ads", Name: "Ads", URL: "https://lists.test/ads", Category: "ads", Enabled: true},
		{ID: "adult", Name: "Adult", URL: "https://lists.test/adult", Category: "adult", Enabled: true, KidsOnly: true},
		{ID: "gone", Name: "Gone", URL: "https://lists.test/gone", Category: "other", Enabled: true},
	}, Block: []string{"mine.example"}, Allow: []string{"ok.ads.example.com"},
		Devices: []Device{{IP: "192.168.1.50", Name: "Kid tablet", Mode: ModeStrict}, {IP: "192.168.1.60", Mode: ModeOff}}})
	f.updateLists(context.Background(), false)
	return f, asked
}

func TestResolve(t *testing.T) {
	f, asked := testFilter(t)
	ctx := context.Background()
	adult := netip.MustParseAddr("192.168.1.10")
	kid := netip.MustParseAddr("192.168.1.50")
	off := netip.MustParseAddr("192.168.1.60")

	if st := f.Status(); st.Lists["ads"].Domains != 2 || st.Lists["gone"].Error == "" {
		t.Fatalf("list state: %+v", st.Lists)
	}

	check := func(name string, typ dnsmessage.Type, from netip.Addr, want string) {
		t.Helper()
		resp := f.Resolve(ctx, query(t, name, typ), from)
		m, got := answer(t, resp)
		if m.ID != 4242 || !m.Response {
			t.Errorf("%s: header %+v", name, m.Header)
		}
		if got != want {
			t.Errorf("%s from %s: got %q, want %q", name, from, got, want)
		}
	}
	check("ads.example.com", dnsmessage.TypeA, adult, "0.0.0.0")
	check("ads.example.com", dnsmessage.TypeAAAA, adult, "::")
	check("x.mine.example", dnsmessage.TypeA, adult, "0.0.0.0")           // own list blocks what is under it
	check("ok.ads.example.com", dnsmessage.TypeA, adult, "93.184.216.34") // allow list
	check("adult.example.com", dnsmessage.TypeA, adult, "93.184.216.34")  // kids-only list
	check("adult.example.com", dnsmessage.TypeA, kid, "0.0.0.0")
	check("ads.example.com", dnsmessage.TypeA, off, "93.184.216.34")
	check("cloaked.example.org", dnsmessage.TypeA, adult, "0.0.0.0") // CNAME to a tracker
	check("cloaked.example.org", dnsmessage.TypeA, off, "cname:cdn.tracker.example.,93.184.216.34")
	check("www.google.com", dnsmessage.TypeA, kid, "cname:forcesafesearch.google.com.,93.184.216.34")
	check("www.google.com", dnsmessage.TypeA, adult, "93.184.216.34")

	// The second time comes from the cache.
	before := asked.Load()
	check("example.net", dnsmessage.TypeA, adult, "93.184.216.34")
	check("example.net", dnsmessage.TypeA, adult, "93.184.216.34")
	if got := asked.Load() - before; got != 1 {
		t.Errorf("upstream asked %d times, want 1", got)
	}

	// Local names never leave the house; without a router they do not exist.
	m, _ := answer(t, f.Resolve(ctx, query(t, "printer", dnsmessage.TypeA), adult))
	if m.RCode != dnsmessage.RCodeNameError {
		t.Errorf("single-label name: %v", m.RCode)
	}
	m, _ = answer(t, f.Resolve(ctx, query(t, "5.1.168.192.in-addr.arpa", dnsmessage.TypePTR), adult))
	if m.RCode != dnsmessage.RCodeNameError {
		t.Errorf("private reverse lookup: %v", m.RCode)
	}

	// Not an open resolver.
	m, _ = answer(t, f.Resolve(ctx, query(t, "example.net", dnsmessage.TypeA), netip.MustParseAddr("8.8.8.8")))
	if m.RCode != dnsmessage.RCodeRefused {
		t.Errorf("internet client: %v", m.RCode)
	}
	if f.Resolve(ctx, []byte{1, 2, 3}, adult) != nil {
		t.Error("garbage should be dropped")
	}

	st := f.Stats()
	if st.Blocked != 5 || st.ByList["ads"] != 3 || st.ByList["custom"] != 1 || st.ByList["adult"] != 1 {
		t.Errorf("stats: %+v", st)
	}
	if st.TopBlocked[0].Key != "ads.example.com" {
		t.Errorf("top blocked: %+v", st.TopBlocked)
	}
	if r := f.Recent("192.168.1.50", true, 10); len(r) != 1 || r[0].Name != "adult.example.com" {
		t.Errorf("recent for the kid's tablet: %+v", r)
	}
	if v := f.Check("adult.example.com", ModeStrict); !v.Blocked || v.List != "adult" {
		t.Errorf("check: %+v", v)
	}
	if v := f.Check("www.bing.com", ModeStrict); v.SafeHost != "strict.bing.com" {
		t.Errorf("check safe search: %+v", v)
	}
}

func TestHiddenQueries(t *testing.T) {
	f, _ := testFilter(t)
	c := f.Config()
	c.HideQueries = true
	f.Apply(c)
	f.Resolve(context.Background(), query(t, "ads.example.com", dnsmessage.TypeA), netip.MustParseAddr("10.0.0.2"))
	if r := f.Recent("", false, 10); len(r) != 0 {
		t.Errorf("lookups kept while hidden: %+v", r)
	}
	if s := f.Stats(); s.Blocked != 1 || len(s.TopBlocked) != 0 || !s.QueriesHidden {
		t.Errorf("stats while hidden: %+v", s)
	}
}

func TestNewDeviceAndListen(t *testing.T) {
	f, _ := testFilter(t)
	seen := make(chan string, 4)
	f.OnNewDevice = func(ip, _ string) { seen <- ip }
	f.Apply(func() Config { c := f.Config(); c.Listen = "127.0.0.1:0"; return c }())

	// Listen on a free port, ask over UDP and TCP.
	pc, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	port := pc.LocalAddr().(*net.UDPAddr).Port
	pc.Close()
	c := f.Config()
	c.Listen = "127.0.0.1:" + itoa(port)
	f.Apply(c)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go f.serve(ctx)
	deadline := time.Now().Add(3 * time.Second)
	for f.Status().Listening == "" && time.Now().Before(deadline) {
		time.Sleep(20 * time.Millisecond)
	}
	if st := f.Status(); st.Listening == "" {
		t.Fatalf("not listening: %+v", st)
	}
	resp, err := askPlain(ctx, c.Listen, query(t, "ads.example.com", dnsmessage.TypeA))
	if err != nil {
		t.Fatal(err)
	}
	if _, got := answer(t, resp); got != "0.0.0.0" {
		t.Errorf("udp: %q", got)
	}
	tctx, tcancel := context.WithTimeout(ctx, 3*time.Second)
	defer tcancel()
	resp, err = askTCP(tctx, c.Listen, query(t, "example.net", dnsmessage.TypeA))
	if err != nil {
		t.Fatal(err)
	}
	if _, got := answer(t, resp); got != "93.184.216.34" {
		t.Errorf("tcp: %q", got)
	}
	select {
	case ip := <-seen:
		if ip != "127.0.0.1" {
			t.Errorf("new device %s", ip)
		}
	case <-time.After(2 * time.Second):
		t.Error("no new-device call")
	}
	if d := f.Devices(); len(d) != 1 || d[0].IP != "127.0.0.1" || !d[0].New {
		t.Errorf("devices: %+v", d)
	}
	c.Known = []string{"127.0.0.1"}
	f.Apply(c)
	if d := f.Devices(); len(d) != 1 || d[0].New {
		t.Errorf("a known device is still new: %+v", d)
	}
	f.clients.save()
	if _, err := os.Stat(f.clients.path); err != nil {
		t.Errorf("clients not saved: %v", err)
	}
}

func itoa(n int) string {
	return netip.AddrPortFrom(netip.IPv4Unspecified(), uint16(n)).String()[len("0.0.0.0:"):]
}

func TestCheckConfig(t *testing.T) {
	if err := Check(Config{}); err != nil {
		t.Errorf("defaults: %v", err)
	}
	bad := []Config{
		{Upstreams: []string{"dns.example"}},
		{Router: "router.lan"},
		{Lists: []List{{ID: "x", URL: "http://plain.example/list", Category: "ads"}}},
		{Lists: []List{{ID: "x", URL: "https://a.example/l", Category: "nope"}}},
		{Block: []string{"not a domain"}},
		{Devices: []Device{{IP: "192.168.1.5", Mode: "max"}}},
		{Listen: "nowhere"},
	}
	for i, c := range bad {
		if Check(c) == nil {
			t.Errorf("case %d should be refused: %+v", i, c)
		}
	}
	if err := Check(Config{Upstreams: []string{"https://dns.quad9.net/dns-query", "192.168.1.1", "[2606:4700::1111]:53"}, Router: "192.168.1.1"}); err != nil {
		t.Errorf("good upstreams: %v", err)
	}
}
