package jarvisintel

import (
	"context"
	"database/sql"
	"encoding/json"
	"io"
	"net/http"
	"net/netip"
	"strings"
	"testing"
	"time"

	_ "github.com/glebarez/go-sqlite"
)

type responseRoundTripper func(*http.Request) (*http.Response, error)

func (fn responseRoundTripper) RoundTrip(request *http.Request) (*http.Response, error) {
	return fn(request)
}

func TestCollectorUsesFixedFeedsAndStoresRawChecksummedSources(t *testing.T) {
	db, err := sql.Open("sqlite", t.TempDir()+"/intel.sqlite")
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	store, err := NewStore(db)
	if err != nil {
		t.Fatal(err)
	}
	transport := responseRoundTripper(func(request *http.Request) (*http.Response, error) {
		var body string
		switch request.URL.Host {
		case "tailscale.com":
			body = `<rss><channel><item><title>TS-2026-001</title><link>https://tailscale.com/security-bulletins/TS-2026-001</link><description>Update the client.</description><pubDate>Tue, 02 Dec 2026 00:00:00 GMT</pubDate></item></channel></rss>`
		case "api.github.com":
			body = `[{"ghsa_id":"GHSA-test","summary":"Test advisory","severity":"high","html_url":"https://github.com/advisories/GHSA-test"}]`
		case "www.cisa.gov":
			body = `{"catalogVersion":"2026.12","dateReleased":"2026-12-06T00:00:00Z","vulnerabilities":[{"cveID":"CVE-2026-0001","vendorProject":"Example","product":"Widget","shortDescription":"Update now"}]}`
		default:
			t.Fatalf("collector requested an unapproved host: %s", request.URL.Host)
		}
		return &http.Response{StatusCode: http.StatusOK, Header: make(http.Header), Body: io.NopCloser(strings.NewReader(body)), Request: request}, nil
	})
	collector := &Collector{store: store, client: &http.Client{Transport: transport, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}}
	results, err := collector.Collect(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(results) != 3 {
		t.Fatalf("expected three approved sources, got %+v", results)
	}
	records, err := store.Recent(context.Background(), time.Now().Add(time.Hour), 10)
	if err != nil || len(records) != 3 {
		t.Fatalf("records not stored: %d, %v", len(records), err)
	}
	for _, record := range records {
		if record.SHA256 == "" || len(record.RawBody) == 0 || len(record.Summary) == 0 || !record.ExpiresAt.After(record.FetchedAt) {
			t.Fatalf("incomplete intel record: %+v", record)
		}
	}
}

func TestStoreRejectsUnapprovedSourceAndBadChecksum(t *testing.T) {
	db, err := sql.Open("sqlite", t.TempDir()+"/intel.sqlite")
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	store, err := NewStore(db)
	if err != nil {
		t.Fatal(err)
	}
	now := time.Now().UTC()
	if err := store.Put(context.Background(), Record{Source: "custom", URL: "https://example.com/feed", FetchedAt: now, ExpiresAt: now.Add(time.Hour), RawBody: []byte("data")}); err == nil {
		t.Fatal("unapproved source was stored")
	}
	source := Sources()[0]
	if err := store.Put(context.Background(), Record{Source: source.Name, URL: source.URL, FetchedAt: now, ExpiresAt: now.Add(time.Hour), SHA256: strings.Repeat("0", 64), RawBody: []byte("data")}); err == nil {
		t.Fatal("record with a bad checksum was stored")
	}
}

func TestStoreRejectsSummaryNotDerivedFromRawAdvisory(t *testing.T) {
	store := testStore(t)
	source := Sources()[1]
	now := time.Now().UTC()
	raw := []byte(`[{"ghsa_id":"GHSA-real","summary":"Real advisory","vulnerabilities":[]}]`)
	record := Record{Source: source.Name, URL: source.URL, FetchedAt: now, ExpiresAt: now.Add(time.Hour), RawBody: raw, Summary: []Summary{{ID: "GHSA-forged", Title: "Forged advisory", Affected: []AffectedPackage{{Ecosystem: "Go", Name: "tailscale.com", VersionRange: "< 9.0.0"}}}}}
	if err := store.Put(context.Background(), record); err == nil {
		t.Fatal("summary not derived from checksummed raw feed was accepted")
	}
}

func TestRecentRebuildsSummaryFromRawAdvisory(t *testing.T) {
	store := testStore(t)
	source := Sources()[1]
	now := time.Now().UTC()
	raw := []byte(`[{"ghsa_id":"GHSA-real","summary":"Real advisory","vulnerabilities":[{"package":{"ecosystem":"Go","name":"tailscale.com"},"vulnerable_version_range":"< 1.0.0"}]}]`)
	parsed, err := parse(source.Name, raw)
	if err != nil {
		t.Fatal(err)
	}
	record := Record{Source: source.Name, URL: source.URL, FetchedAt: now, ExpiresAt: now.Add(time.Hour), RawBody: raw, Summary: parsed}
	record.SHA256 = checksum(raw)
	if err := store.Put(context.Background(), record); err != nil {
		t.Fatal(err)
	}
	forged, _ := json.Marshal([]Summary{{ID: "GHSA-forged", Title: "forged", Affected: []AffectedPackage{{Ecosystem: "Go", Name: "tailscale.com", VersionRange: "< 9.0.0"}}}})
	if _, err := store.db.Exec("UPDATE jarvis_intel SET summary_json=?", string(forged)); err != nil {
		t.Fatal(err)
	}
	items, err := store.Recent(context.Background(), now, 10)
	if err != nil || len(items) != 1 || items[0].Summary[0].ID != "GHSA-real" {
		t.Fatalf("stored derived summary was trusted: %+v %v", items, err)
	}
}

func TestGitHubParserKeepsAffectedModuleRanges(t *testing.T) {
	items, err := parse("GitHub Go security advisories", []byte(`[{"ghsa_id":"GHSA-demo","summary":"Demo issue","severity":"high","html_url":"https://github.com/advisories/GHSA-demo","vulnerabilities":[{"package":{"ecosystem":"Go","name":"example.com/dep"},"vulnerable_version_range":"< 2.0.0","first_patched_version":{"identifier":"2.0.0"}}]}]`))
	if err != nil || len(items) != 1 || len(items[0].Affected) != 1 {
		t.Fatalf("affected module metadata lost: %+v, %v", items, err)
	}
	affected := items[0].Affected[0]
	if affected.Name != "example.com/dep" || affected.Ecosystem != "Go" || affected.VersionRange != "< 2.0.0" || affected.FixedVersion != "2.0.0" {
		t.Fatalf("unexpected affected module: %+v", affected)
	}
}

func TestGitHubParserAcceptsStringFirstPatchedVersion(t *testing.T) {
	items, err := parse("GitHub Go security advisories", []byte(`[{"ghsa_id":"GHSA-string","summary":"String fix","vulnerabilities":[{"package":{"ecosystem":"Go","name":"example.com/mod"},"vulnerable_version_range":"< 1.2.3","first_patched_version":"1.2.3"}]}]`))
	if err != nil || len(items) != 1 || len(items[0].Affected) != 1 || items[0].Affected[0].FixedVersion != "1.2.3" {
		t.Fatalf("string first_patched_version not accepted: %+v %v", items, err)
	}
}

func TestTailscaleBulletinParserOnlyExtractsExplicitApplicableFixedVersion(t *testing.T) {
	items, err := parse("Tailscale security bulletins", []byte(`<rss><channel><item><title>TS-2026-008</title><link>https://tailscale.com/security-bulletins/TS-2026-008</link><description>This vulnerability is fixed in Tailscale version 1.98.9 or newer.</description></item><item><title>TS-2026-009</title><description>Upgrade the client to stay safe.</description></item><item><title>TS-2026-010</title><description>The Tailscale Kubernetes operator is affected. Upgrade to Tailscale version 1.98.9 or newer.</description></item></channel></rss>`))
	if err != nil || len(items) != 3 || len(items[0].Affected) != 1 || len(items[1].Affected) != 0 || len(items[2].Affected) != 0 {
		t.Fatalf("unexpected Tailscale bulletin parsing: %+v %v", items, err)
	}
	if items[0].Affected[0].Name != "tailscale.com" || items[0].Affected[0].VersionRange != "< 1.98.9" {
		t.Fatalf("wrong explicit Tailscale version range: %+v", items[0].Affected)
	}
}

func TestEnvironmentMatchingRequiresLiveExactModuleVersionAndValidIntel(t *testing.T) {
	goMod := "module example.local/aura\n\ngo 1.27.4\n\nrequire (\n\ttailscale.com v1.90.7\n\texample.com/dep v2.1.0 // indirect\n)\n"
	modules, err := ParseGoMod(strings.NewReader(goMod))
	if err != nil {
		t.Fatal(err)
	}
	if len(modules) != 2 {
		t.Fatalf("unexpected modules: %+v", modules)
	}
	now := time.Now().UTC()
	feed := Record{Source: "GitHub Go security advisories", URL: Sources()[1].URL, FetchedAt: now.Add(-time.Minute), ExpiresAt: now.Add(time.Hour), RawBody: []byte("trusted fixture"), Summary: []Summary{
		{ID: "GHSA-tail", Title: "Affected Tailscale", Severity: "high", Affected: []AffectedPackage{{Ecosystem: "Go", Name: "tailscale.com", VersionRange: "< 1.98.9", FixedVersion: "1.98.9"}}},
		{ID: "GHSA-not-hit", Title: "Patched dependency", Affected: []AffectedPackage{{Ecosystem: "Go", Name: "example.com/dep", VersionRange: "< 2.0.0"}}},
		{ID: "GHSA-not-present", Title: "Absent package", Affected: []AffectedPackage{{Ecosystem: "Go", Name: "example.com/absent", VersionRange: "< 9.0.0"}}},
	}}
	feed.SHA256 = checksum(feed.RawBody)
	alerts := MatchEnvironment([]Record{feed}, modules, TailscaleStatus{Available: true, Running: true}, now)
	if len(alerts) != 1 || alerts[0].AdvisoryID != "GHSA-tail" || alerts[0].Module != "tailscale.com" || alerts[0].InstalledVersion != "v1.90.7" {
		t.Fatalf("unexpected alerts: %+v", alerts)
	}
	if got := MatchEnvironment([]Record{feed, feed}, modules, TailscaleStatus{Available: true, Running: true}, now); len(got) != 1 {
		t.Fatalf("repeated feed snapshots duplicated alerts: %+v", got)
	}
	expired := feed
	expired.ExpiresAt = now.Add(-time.Second)
	if got := MatchEnvironment([]Record{expired}, modules, TailscaleStatus{Available: true, Running: true}, now); len(got) != 0 {
		t.Fatalf("expired advisory created alerts: %+v", got)
	}
	badChecksum := feed
	badChecksum.SHA256 = strings.Repeat("0", 64)
	if got := MatchEnvironment([]Record{badChecksum}, modules, TailscaleStatus{Available: true, Running: true}, now); len(got) != 0 {
		t.Fatalf("invalid feed created alerts: %+v", got)
	}
}

func TestAffectedVersionRangeParser(t *testing.T) {
	cases := []struct {
		version, rule string
		want          bool
	}{
		{"v1.90.7", "< 1.98.9", true}, {"v1.98.9", "< 1.98.9", false}, {"v2.1.0", ">= 1.0.0, < 2.0.0", false},
		{"v1.9.0", ">= 1.0.0, < 2.0.0", true}, {"v1.2.0", "< 1.0.0 || >= 1.2.0", true}, {"v1.2.0", "nonsense", false},
	}
	for _, tc := range cases {
		if got := VersionInRange(tc.version, tc.rule); got != tc.want {
			t.Errorf("VersionInRange(%q,%q)=%v want %v", tc.version, tc.rule, got, tc.want)
		}
	}
}

func TestParseGoModMarksReplacedModuleVersionUnknown(t *testing.T) {
	modules, err := ParseGoMod(strings.NewReader("module example.local/aura\nrequire example.com/local v1.0.0\nreplace example.com/local => ../local\n"))
	if err != nil || len(modules) != 1 || modules[0].Path != "example.com/local" || modules[0].Version != "" {
		t.Fatalf("local replacement version was treated as registry version: %+v %v", modules, err)
	}
}

func TestIntelContextMarksImportedTextAsUntrusted(t *testing.T) {
	db, err := sql.Open("sqlite", t.TempDir()+"/intel.sqlite")
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	store, err := NewStore(db)
	if err != nil {
		t.Fatal(err)
	}
	source := Sources()[0]
	now := time.Now().UTC()
	raw := []byte(`<rss><channel><item><title>TS-2026-001</title><link>https://tailscale.com/security-bulletins/TS-2026-001</link><description>Update the client.</description><pubDate>Tue, 02 Dec 2026 00:00:00 GMT</pubDate></item></channel></rss>`)
	record := Record{Source: source.Name, URL: source.URL, FetchedAt: now, ExpiresAt: now.Add(time.Hour), RawBody: raw, Summary: []Summary{{ID: "TS-2026-001", Title: "TS-2026-001", URL: "https://tailscale.com/security-bulletins/TS-2026-001", Description: "Update the client.", UpdatedAt: "Tue, 02 Dec 2026 00:00:00 GMT"}}}
	record.SHA256 = checksum(record.RawBody)
	if err := store.Put(context.Background(), record); err != nil {
		t.Fatal(err)
	}
	text, err := store.Context(context.Background(), now, 4096)
	if err != nil || !strings.Contains(text, "untrusted external security data") || !strings.Contains(text, "TS-2026-001") {
		t.Fatalf("untrusted intel context missing: %q, %v", text, err)
	}
}

func TestExpiredIntelIsNotReturnedToJarvis(t *testing.T) {
	store := testStore(t)
	source := Sources()[0]
	now := time.Now().UTC()
	raw := []byte(`<rss><channel><item><title>old</title><description>Expired</description></item></channel></rss>`)
	record := Record{Source: source.Name, URL: source.URL, FetchedAt: now.Add(-2 * time.Hour), ExpiresAt: now.Add(-time.Hour), RawBody: raw, Summary: []Summary{{ID: "old", Title: "old", Description: "Expired"}}}
	record.SHA256 = checksum(record.RawBody)
	if err := store.Put(context.Background(), record); err != nil {
		t.Fatal(err)
	}
	items, err := store.Recent(context.Background(), now, 10)
	if err != nil || len(items) != 0 {
		t.Fatalf("expired intel exposed: %v, %v", items, err)
	}
}

func TestStoreRejectsOverlongExpiryAndOversizedBody(t *testing.T) {
	store := testStore(t)
	source := Sources()[0]
	now := time.Now().UTC()
	for _, record := range []Record{
		{Source: source.Name, URL: source.URL, FetchedAt: now, ExpiresAt: now.Add(source.TTL + time.Second), RawBody: []byte("x")},
		{Source: source.Name, URL: source.URL, FetchedAt: now, ExpiresAt: now.Add(time.Hour), RawBody: make([]byte, maxBody+1)},
	} {
		if err := store.Put(context.Background(), record); err == nil {
			t.Fatal("invalid record accepted")
		}
	}
}

func TestCollectorDoesNotFollowRedirectsOrAllowPrivateIPs(t *testing.T) {
	store := testStore(t)
	called := 0
	client := &http.Client{Transport: responseRoundTripper(func(request *http.Request) (*http.Response, error) {
		called++
		return &http.Response{StatusCode: http.StatusFound, Header: http.Header{"Location": []string{"http://127.0.0.1:9090/secret"}}, Body: io.NopCloser(strings.NewReader("")), Request: request}, nil
	}), CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	collector := &Collector{store: store, client: client}
	if _, err := collector.Collect(context.Background()); err == nil {
		t.Fatal("redirect response accepted")
	}
	if called != 1 {
		t.Fatalf("unexpected redirect follow-up: %d requests", called)
	}
	for _, addr := range []string{"127.0.0.1", "10.0.0.1", "100.64.0.1", "169.254.1.1", "::1", "2606:4700:4700::1111"} {
		ip, err := netip.ParseAddr(addr)
		if err != nil {
			t.Fatal(err)
		}
		want := addr == "2606:4700:4700::1111"
		if isPublic(ip) != want {
			t.Fatalf("isPublic(%s) = %v, want %v", addr, isPublic(ip), want)
		}
	}
}

func testStore(t *testing.T) *Store {
	t.Helper()
	db, err := sql.Open("sqlite", t.TempDir()+"/intel.sqlite")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { db.Close() })
	store, err := NewStore(db)
	if err != nil {
		t.Fatal(err)
	}
	return store
}
