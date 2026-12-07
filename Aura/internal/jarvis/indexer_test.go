package jarvis

import (
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestBuildIndexFindsSymbolsConfigurationsAndEvidence(t *testing.T) {
	root := t.TempDir()
	if err := os.Mkdir(filepath.Join(root, "internal"), 0700); err != nil {
		t.Fatal(err)
	}
	goSource := []byte("package api\nimport (\"net/http\"; \"crypto/tls\"; \"encoding/json\")\ntype Server struct{}\nfunc (s *Server) Serve(w http.ResponseWriter,r *http.Request){ json.NewDecoder(r.Body); _=tls.Config{InsecureSkipVerify:true}; _=http.Server{Addr:\":8989\"} }\n")
	if err := os.WriteFile(filepath.Join(root, "internal", "server.go"), goSource, 0600); err != nil {
		t.Fatal(err)
	}
	cfg := []byte("listen = :8080\napi_key = abc123\ninsecure_skip_verify: true\n")
	if err := os.WriteFile(filepath.Join(root, "app.yaml"), cfg, 0600); err != nil {
		t.Fatal(err)
	}
	got, err := buildIndex(context.Background(), root)
	if err != nil {
		t.Fatal(err)
	}
	if len(got.Files) != 2 || len(got.Symbols) < 3 || len(got.Configs) != 3 {
		t.Fatalf("index incomplete: %+v", got)
	}
	for _, item := range got.Configs {
		if item.Key == "api_key" && item.Value != "[redacted]" {
			t.Fatalf("configuration secret was retained: %+v", item)
		}
	}
	findings := map[string]bool{}
	for _, item := range got.Evidence {
		findings[item.Finding] = true
		if item.Subject == "" || item.Line < 1 || item.Confidence <= 0 {
			t.Fatalf("incomplete evidence: %+v", item)
		}
	}
	for _, needle := range []string{"no explicit ReadHeaderTimeout", "directly; check size limits", "certificate verification is disabled", "hard-coded credential", "wildcard listener"} {
		found := false
		for finding := range findings {
			if contains(finding, needle) {
				found = true
			}
		}
		if !found {
			t.Errorf("missing check %q, findings=%v", needle, findings)
		}
	}
}

func TestJSONConfigFindingsIncludeSourceLine(t *testing.T) {
	content := []byte("{\n  \"network\": {\n    \"listen_address\": \":8080\"\n  }\n}\n")
	configs, findings, err := parseJSONConfig("settings.json", content)
	if err != nil {
		t.Fatal(err)
	}
	if len(configs) != 1 || configs[0].Line != 3 {
		t.Fatalf("configuration line missing: %+v", configs)
	}
	if len(findings) != 1 || findings[0].Source != "settings.json" || findings[0].Line != 3 || findings[0].Subject != "network.listen_address" {
		t.Fatalf("finding source line missing: %+v", findings)
	}
}

func TestIndexCapturesModuleTagsAndKnownListeners(t *testing.T) {
	root := t.TempDir()
	source := []byte("package api\nimport (\"net\"; \"net/http\")\nvar tags = []string{\"tag:aura\"}\nfunc start() { _ = http.Server{Addr: \":8080\"}; _, _ = net.Listen(\"tcp\", \"127.0.0.1:0\") }\n")
	if err := os.WriteFile(filepath.Join(root, "server.go"), source, 0600); err != nil {
		t.Fatal(err)
	}
	index, err := buildIndex(context.Background(), root)
	if err != nil {
		t.Fatal(err)
	}
	if len(index.ModuleTags) != 1 || index.ModuleTags[0].Tag != "tag:aura" || index.ModuleTags[0].Line != 3 {
		t.Fatalf("module tags not indexed with line: %+v", index.ModuleTags)
	}
	if len(index.NetworkEndpoints) != 2 {
		t.Fatalf("known listeners not indexed: %+v", index.NetworkEndpoints)
	}
	wildcard := false
	loopback := false
	for _, endpoint := range index.NetworkEndpoints {
		if endpoint.File != "server.go" || endpoint.Line < 1 {
			t.Fatalf("listener provenance missing: %+v", endpoint)
		}
		wildcard = wildcard || endpoint.Address == ":8080"
		loopback = loopback || endpoint.Address == "127.0.0.1:0"
	}
	if !wildcard || !loopback {
		t.Fatalf("listeners not classified by address: %+v", index.NetworkEndpoints)
	}
	foundWildcardFinding := false
	for _, finding := range index.Evidence {
		if strings.Contains(finding.Finding, "all interfaces") && finding.Classification == "suspicious" {
			foundWildcardFinding = true
		}
	}
	if !foundWildcardFinding {
		t.Fatalf("wildcard listener finding missing: %+v", index.Evidence)
	}
}

func TestIndexCapturesTailscaleStyleListeners(t *testing.T) {
	root := t.TempDir()
	source := []byte("package network\nfunc start(server *tsnet.Server) { _, _ = server.Listen(\"tcp\", \":80\"); _, _ = server.ListenTLS(\"tcp\", \":443\") }\n")
	if err := os.WriteFile(filepath.Join(root, "tailscale.go"), source, 0600); err != nil {
		t.Fatal(err)
	}
	index, err := buildIndex(context.Background(), root)
	if err != nil {
		t.Fatal(err)
	}
	if len(index.NetworkEndpoints) != 2 {
		t.Fatalf("Tailscale listener endpoints not found: %+v", index.NetworkEndpoints)
	}
	addresses := map[string]bool{}
	for _, endpoint := range index.NetworkEndpoints {
		addresses[endpoint.Address] = true
	}
	if !addresses[":80"] || !addresses[":443"] {
		t.Fatalf("Tailscale port binds missing: %+v", index.NetworkEndpoints)
	}
}

func TestIndexSkipsTestOnlySecurityHints(t *testing.T) {
	root := t.TempDir()
	content := []byte("package fixtures\nimport(\"encoding/json\";\"net/http\")\nfunc test(w http.ResponseWriter,r *http.Request){_ = json.NewDecoder(r.Body); _ = http.Server{Addr:\":8080\"}}\n")
	if err := os.WriteFile(filepath.Join(root, "fixture_test.go"), content, 0600); err != nil {
		t.Fatal(err)
	}
	index, err := buildIndex(context.Background(), root)
	if err != nil {
		t.Fatal(err)
	}
	if len(index.Evidence) != 0 {
		t.Fatalf("test fixtures produced security alerts: %+v", index.Evidence)
	}
}

func TestKnownTrustBoundaryExceptionsAreExplicit(t *testing.T) {
	cases := []struct{ path, content, reason string }{
		{"internal/network/tailscale.go", `package network
import "tailscale.com/tsnet"
func serve(server *tsnet.Server) { _, _ = server.ListenTLS("tcp", ":443") }`, "tsnet listener is served only on the Tailscale userspace network"},
		{"internal/home/dirigera.go", `package home
func client() { var _ = &tls.Config{InsecureSkipVerify:true, VerifyPeerCertificate: func(raw [][]byte, _ [][]*x509.Certificate) error { sum := sha256.Sum256(raw[0]); return verifyFingerprint(sum[:]) }} }`, "self-signed Dirigera certificate is checked against the pairing fingerprint"},
		{"internal/home/cast.go", `package home
var config = &tls.Config{InsecureSkipVerify:true}`, "Cast device certificates are not system-trusted; connection is restricted to the discovered LAN device and remains vulnerable to an on-LAN impersonator"},
	}
	for _, tc := range cases {
		findings, _ := securityEvidence(tc.path, []byte(tc.content))
		found := false
		for _, finding := range findings {
			if finding.ExceptionReason == tc.reason && finding.Classification == "accepted_exception" {
				found = true
			}
		}
		if !found {
			t.Errorf("known trust boundary not recorded for %s: %+v", tc.path, findings)
		}
	}
}

func TestIndexSkipsGeneratedAndRejectsCancelledContext(t *testing.T) {
	root := t.TempDir()
	if err := os.Mkdir(filepath.Join(root, "build"), 0700); err != nil {
		t.Fatal(err)
	}
	_ = os.WriteFile(filepath.Join(root, "build", "generated.go"), []byte("package generated"), 0600)
	got, err := buildIndex(context.Background(), root)
	if err != nil || len(got.Files) != 0 {
		t.Fatalf("unexpected generated file: %+v, %v", got, err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err := buildIndex(ctx, root); err == nil {
		t.Fatal("cancelled index completed")
	}
}
func contains(s, part string) bool { return strings.Contains(s, part) }

func TestAuraCoreReadOnlyAuditIndex(t *testing.T) {
	root, err := filepath.Abs(filepath.Join("..", ".."))
	if err != nil {
		t.Fatal(err)
	}
	index, err := buildIndex(context.Background(), root)
	if err != nil {
		t.Fatal(err)
	}
	if len(index.Files) == 0 || len(index.Symbols) == 0 {
		t.Fatalf("empty AuraCore index: %+v", index)
	}
	t.Logf("indexed %d supported files, %d Go symbols, %d config entries, %d module tags, %d network endpoints, %d deterministic findings", len(index.Files), len(index.Symbols), len(index.Configs), len(index.ModuleTags), len(index.NetworkEndpoints), len(index.Evidence))
	for _, finding := range index.Evidence {
		if finding.Subject == "" || finding.Source == "" || finding.Classification == "" {
			t.Fatalf("incomplete finding: %+v", finding)
		}
	}
}
