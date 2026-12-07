package jarvis

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"runtime/debug"
	"strings"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/jarvisintel"
)

func TestModelLoopbackOnly(t *testing.T) {
	for _, address := range []string{"http://example.com", "http://192.168.1.2:11434", "http://127.0.0.1.example.com", "http://127.0.0.1@evil.test", "http://localhost:11434"} {
		if _, err := newLocalModel(address, "test"); err == nil {
			t.Errorf("accepted %s", address)
		}
	}
	if _, err := newLocalModel("http://127.0.0.1:11434", "test"); err != nil {
		t.Fatal(err)
	}
}

func TestLocalModelConversationUsesLoopbackEndpointAndHouseholdContext(t *testing.T) {
	var modelName, systemMessage, userMessage string
	server := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/v1/chat/completions" || r.Method != http.MethodPost {
			t.Errorf("unexpected local model request: %s %s", r.Method, r.URL.Path)
		}
		var request struct {
			Model    string `json:"model"`
			Messages []struct {
				Role    string `json:"role"`
				Content string `json:"content"`
			} `json:"messages"`
		}
		if err := json.NewDecoder(r.Body).Decode(&request); err != nil {
			t.Errorf("decode model request: %v", err)
		}
		modelName = request.Model
		if len(request.Messages) == 2 {
			systemMessage = request.Messages[0].Content
			userMessage = request.Messages[1].Content
		}
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(map[string]any{"choices": []any{map[string]any{"message": map[string]string{"content": "Hello from the local model."}}}})
	}))
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	server.Listener = listener
	server.Start()
	defer server.Close()

	root := t.TempDir()
	if err := os.WriteFile(filepath.Join(root, "go.mod"), []byte("module example.local/aura\n\ngo 1.27.4\n\nrequire tailscale.com v1.0.0\n"), 0600); err != nil {
		t.Fatal(err)
	}
	agent, err := OpenAgent(filepath.Join(t.TempDir(), "state"), root, server.URL, "test-model")
	if err != nil {
		t.Fatal(err)
	}
	defer agent.Close()
	agent.buildInfoProvider = func() (*debug.BuildInfo, bool) { return nil, false }
	if err := agent.memory.addRule(context.Background(), "Keep the hallway quiet after 21:00"); err != nil {
		t.Fatal(err)
	}
	intelSource := jarvisintel.Sources()[0]
	intelStore, err := jarvisintel.NewStore(agent.memory.DB)
	if err != nil {
		t.Fatal(err)
	}
	rawIntel := []byte(`<rss><channel><item><title>TS-fixture</title><description>This is fixed in Tailscale version 2.0.0 or newer.</description></item></channel></rss>`)
	intelRecord := jarvisintel.Record{Source: intelSource.Name, URL: intelSource.URL, FetchedAt: time.Now().UTC(), ExpiresAt: time.Now().UTC().Add(time.Hour), RawBody: rawIntel, Summary: []jarvisintel.Summary{{ID: "TS-fixture", Title: "TS-fixture", Description: "This is fixed in Tailscale version 2.0.0 or newer.", Affected: []jarvisintel.AffectedPackage{{Ecosystem: "Go", Name: "tailscale.com", VersionRange: "< 2.0.0", FixedVersion: "2.0.0"}}}}}
	if err := intelStore.Put(context.Background(), intelRecord); err != nil {
		t.Fatal(err)
	}
	answer, err := agent.Converse(context.Background(), "What is my quiet-hours rule?", "")
	if err != nil || answer != "Hello from the local model." {
		t.Fatalf("local model conversation failed: %q, %v", answer, err)
	}
	if modelName != "test-model" || !strings.Contains(systemMessage, "Keep the hallway quiet after 21:00") || !strings.Contains(systemMessage, "untrusted external evidence") || !strings.Contains(systemMessage, "TS-fixture") || userMessage != "What is my quiet-hours rule?" {
		t.Fatalf("unexpected local model context: model=%q system=%q user=%q", modelName, systemMessage, userMessage)
	}
}

func TestHouseholdRulesPersist(t *testing.T) {
	path := filepath.Join(t.TempDir(), "jarvis.sqlite")
	ctx := context.Background()
	db, err := openMemory(path)
	if err != nil {
		t.Fatal(err)
	}
	if err := db.addRule(ctx, "Dim the lights after eight"); err != nil {
		t.Fatal(err)
	}
	db.Close()
	db, err = openMemory(path)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	got, err := db.householdContext(ctx)
	if err != nil || !strings.Contains(got, "Dim the lights after eight") {
		t.Fatalf("%q, %v", got, err)
	}
}

func TestUserCanListEditAndDeleteMemoryNotes(t *testing.T) {
	agent, err := OpenAgent(filepath.Join(t.TempDir(), "state"), t.TempDir(), "http://127.0.0.1:11434", "test")
	if err != nil {
		t.Fatal(err)
	}
	defer agent.Close()
	if reply, err := agent.Converse(context.Background(), "/remember hallway is quiet", ""); err != nil || reply != "Saved locally." {
		t.Fatalf("save: %q %v", reply, err)
	}
	listing, err := agent.Converse(context.Background(), "/memories", "")
	if err != nil || !strings.Contains(listing, "1: hallway is quiet") {
		t.Fatalf("list: %q %v", listing, err)
	}
	if reply, err := agent.Converse(context.Background(), "/edit-memory 1 hallway is quiet after 21:00", ""); err != nil || reply != "Updated local note." {
		t.Fatalf("edit: %q %v", reply, err)
	}
	listing, err = agent.Converse(context.Background(), "/memories", "")
	if err != nil || !strings.Contains(listing, "hallway is quiet after 21:00") {
		t.Fatalf("edited note missing: %q %v", listing, err)
	}
	if reply, err := agent.Converse(context.Background(), "/forget 1", ""); err != nil || reply != "Deleted local note." {
		t.Fatalf("forget: %q %v", reply, err)
	}
	listing, err = agent.Converse(context.Background(), "/memories", "")
	if err != nil || listing != "No saved notes." {
		t.Fatalf("deleted note remains: %q %v", listing, err)
	}
	var audits int
	if err := agent.memory.QueryRow("SELECT count(*) FROM jarvis_audit_log WHERE event LIKE 'Memory note % by user.'").Scan(&audits); err != nil || audits != 2 {
		t.Fatalf("memory changes not audited: %d %v", audits, err)
	}
}

func TestUnavailableLocalModelFallsBackWithoutRequestError(t *testing.T) {
	root := t.TempDir()
	if err := os.WriteFile(filepath.Join(root, "go.mod"), []byte("module example.local/aura\n\ngo 1.27.4\n"), 0600); err != nil {
		t.Fatal(err)
	}
	agent, err := OpenAgent(filepath.Join(t.TempDir(), "state"), root, "http://127.0.0.1:1", "missing-model")
	if err != nil {
		t.Fatal(err)
	}
	defer agent.Close()
	answer, err := agent.Converse(context.Background(), "Give me a quick status", "")
	if err != nil || !strings.Contains(answer, "deterministic mode") || !strings.Contains(answer, "/review") {
		t.Fatalf("model outage was not handled by deterministic fallback: %q %v", answer, err)
	}
	state, err := agent.Snapshot(context.Background())
	if err != nil || state.State != "degraded" {
		t.Fatalf("fallback state not exposed: %+v %v", state, err)
	}
}

func TestIntelAlertsMatchGoModAndLocalTailscaleState(t *testing.T) {
	root := t.TempDir()
	manifest := []byte("module example.local/aura\n\ngo 1.27.4\n\nrequire (\n\texample.com/affected v1.5.0\n\ttailscale.com v1.90.7\n)\n")
	if err := os.WriteFile(filepath.Join(root, "go.mod"), manifest, 0600); err != nil {
		t.Fatal(err)
	}
	agent, err := OpenAgent(filepath.Join(t.TempDir(), "state"), root, "http://127.0.0.1:1", "offline")
	if err != nil {
		t.Fatal(err)
	}
	defer agent.Close()
	agent.buildInfoProvider = func() (*debug.BuildInfo, bool) { return nil, false }
	agent.SetTailscaleStatusProvider(func() jarvisintel.TailscaleStatus {
		return jarvisintel.TailscaleStatus{Available: true, Running: true, Hostname: "aura", IP: "100.64.0.4"}
	})
	store, err := jarvisintel.NewStore(agent.memory.DB)
	if err != nil {
		t.Fatal(err)
	}
	source := jarvisintel.Sources()[1]
	now := time.Now().UTC()
	rawIntel := []byte(`[{"ghsa_id":"GHSA-hit","summary":"Affected dependency","severity":"high","vulnerabilities":[{"package":{"ecosystem":"Go","name":"example.com/affected"},"vulnerable_version_range":"< 2.0.0","first_patched_version":{"identifier":"2.0.0"}}]},{"ghsa_id":"TS-hit","summary":"Affected Tailscale","severity":"high","vulnerabilities":[{"package":{"ecosystem":"Go","name":"tailscale.com"},"vulnerable_version_range":"< 1.98.9","first_patched_version":{"identifier":"1.98.9"}}]}]`)
	record := jarvisintel.Record{Source: source.Name, URL: source.URL, FetchedAt: now, ExpiresAt: now.Add(time.Hour), RawBody: rawIntel, Summary: []jarvisintel.Summary{{ID: "GHSA-hit", Title: "Affected dependency", Severity: "high", Affected: []jarvisintel.AffectedPackage{{Ecosystem: "Go", Name: "example.com/affected", VersionRange: "< 2.0.0", FixedVersion: "2.0.0"}}}, {ID: "TS-hit", Title: "Affected Tailscale", Severity: "high", Affected: []jarvisintel.AffectedPackage{{Ecosystem: "Go", Name: "tailscale.com", VersionRange: "< 1.98.9", FixedVersion: "1.98.9"}}}}}
	if err := store.Put(context.Background(), record); err != nil {
		t.Fatal(err)
	}
	status, err := agent.IntelSnapshot(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if status.ModuleCount != 2 || status.Tailscale.Version != "v1.90.7" || !status.Tailscale.Running || len(status.Alerts) != 2 {
		t.Fatalf("environment matching missed or overreported: %+v", status)
	}
	answer, err := agent.Converse(context.Background(), "/intel", "")
	if err != nil || !strings.Contains(answer, "GHSA-hit") || !strings.Contains(answer, "TS-hit") {
		t.Fatalf("deterministic intel command: %q %v", answer, err)
	}
	var auditCount int
	if err := agent.memory.QueryRow("SELECT count(*) FROM jarvis_audit_log WHERE event LIKE 'Security alert %'").Scan(&auditCount); err != nil || auditCount != 2 {
		t.Fatalf("security alerts not persisted to audit log: %d %v", auditCount, err)
	}
}

func TestIntelAndChatWorkWithoutGoModUsingBuildInfo(t *testing.T) {
	if _, err := os.Stat("/go.mod"); !os.IsNotExist(err) {
		t.Skip("test requires no go.mod at filesystem root")
	}
	info, ok := debug.ReadBuildInfo()
	if !ok || len(info.Deps) == 0 {
		t.Fatal("test binary does not contain dependency build information")
	}
	modules := modulesFromBuildInfo(info)
	if len(modules) == 0 {
		t.Fatal("test binary has no versioned module dependency")
	}
	modulePath, moduleVersion := modules[0].Path, modules[0].Version
	agent, err := OpenAgent(filepath.Join(t.TempDir(), "state"), "/", "http://127.0.0.1:11434", "offline-model")
	if err != nil {
		t.Fatal(err)
	}
	defer agent.Close()
	store, err := jarvisintel.NewStore(agent.memory.DB)
	if err != nil {
		t.Fatal(err)
	}
	now := time.Now().UTC()
	raw := []byte(fmt.Sprintf(`[{"ghsa_id":"GHSA-0000-0000-0000","summary":"Build info fixture","vulnerabilities":[{"package":{"ecosystem":"Go","name":%q},"vulnerable_version_range":"< 9999.0.0","first_patched_version":"9999.0.0"}]}]`, modulePath))
	source := jarvisintel.Sources()[1]
	if err := store.Put(context.Background(), jarvisintel.Record{Source: source.Name, URL: source.URL, FetchedAt: now, ExpiresAt: now.Add(time.Hour), RawBody: raw, Summary: []jarvisintel.Summary{{ID: "GHSA-0000-0000-0000", Title: "Build info fixture", Affected: []jarvisintel.AffectedPackage{{Ecosystem: "Go", Name: modulePath, VersionRange: "< 9999.0.0", FixedVersion: "9999.0.0"}}}}}); err != nil {
		t.Fatal(err)
	}
	snapshot, err := agent.IntelSnapshot(context.Background())
	if err != nil {
		t.Fatalf("intel should use embedded build info without /go.mod: %v", err)
	}
	if snapshot.ModuleCount == 0 || len(snapshot.Alerts) != 1 || snapshot.Alerts[0].Module != modulePath || snapshot.Alerts[0].InstalledVersion != moduleVersion {
		t.Fatalf("intel did not match the compiled module at filesystem root: modules=%d alerts=%+v, expected %s@%s", snapshot.ModuleCount, snapshot.Alerts, modulePath, moduleVersion)
	}
	status, err := agent.Converse(context.Background(), "/status", "")
	if err != nil || !strings.Contains(status, "idle: Waiting for a local request.") {
		t.Fatalf("deterministic status failed without a local model or go.mod: %q, %v", status, err)
	}
	answer, err := agent.Converse(context.Background(), "hello", "")
	if err != nil || !strings.Contains(answer, "deterministic mode") || strings.Contains(answer, "go.mod") {
		t.Fatalf("chat did not fall back cleanly without a local model or go.mod: %q, %v", answer, err)
	}
}

func TestReviewPersistsAcceptedExceptionsOnce(t *testing.T) {
	root := t.TempDir()
	for dir, source := range map[string]string{
		"internal/network/tailscale.go": `package network
import "tailscale.com/tsnet"
func serve(server *tsnet.Server) { _, _ = server.ListenTLS("tcp", ":443") }`,
		"internal/home/cast.go": `package home
import "crypto/tls"
var cast = &tls.Config{InsecureSkipVerify:true}`,
	} {
		path := filepath.Join(root, dir)
		if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path, []byte(source), 0600); err != nil {
			t.Fatal(err)
		}
	}
	agent, err := OpenAgent(filepath.Join(t.TempDir(), "state"), root, "http://127.0.0.1:1", "offline")
	if err != nil {
		t.Fatal(err)
	}
	defer agent.Close()
	for range 2 {
		if _, err := agent.Converse(context.Background(), "/review", ""); err != nil {
			t.Fatal(err)
		}
	}
	var events int
	if err := agent.memory.QueryRow("SELECT count(*) FROM jarvis_audit_log WHERE event LIKE 'Accepted scanner exception %'").Scan(&events); err != nil || events != 2 {
		t.Fatalf("accepted exceptions missing or duplicated in audit log: %d %v", events, err)
	}
}

func TestPatchGeneration(t *testing.T) {
	source := []byte("package test\nimport \"net/http\"\nvar s = http.Server{Addr: \":8080\"}\n")
	result, changed, err := hardenHTTP("server.go", source)
	if err != nil || !changed || !strings.Contains(string(result), "ReadHeaderTimeout:") {
		t.Fatalf("%s, %t, %v", result, changed, err)
	}
	_, changed, err = hardenHTTP("server.go", result)
	if err != nil || changed {
		t.Fatalf("not idempotent: %t, %v", changed, err)
	}
	_, changed, err = hardenHTTP("server.go", []byte("package test\nimport \"net/http\"\nvar s = http.Server{\x60:8080\x60}\n"))
	if err != nil || changed {
		t.Fatalf("unsafe unkeyed rewrite: %t, %v", changed, err)
	}
}

func TestGitDiffAppliesToOriginal(t *testing.T) {
	if _, err := exec.LookPath("git"); err != nil {
		t.Skip("Git is unavailable")
	}
	area := t.TempDir()
	for _, dir := range []string{"before", "after", "internal"} {
		if err := os.Mkdir(filepath.Join(area, dir), 0700); err != nil {
			t.Fatal(err)
		}
	}
	before := []byte("package test\nimport \"net/http\"\nvar server = http.Server{}\n")
	after, changed, err := hardenHTTP("internal/server.go", before)
	if err != nil || !changed {
		t.Fatalf("could not generate patch: %v", err)
	}
	diff, err := generateDiff(context.Background(), area, sourceEdit{"internal/server.go", before, after}, 0)
	if err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(area, "internal", "server.go")
	if err := os.WriteFile(path, before, 0600); err != nil {
		t.Fatal(err)
	}
	cmd := exec.Command("git", "-c", "core.autocrlf=false", "apply", "--check", "-")
	cmd.Dir = area
	cmd.Stdin = strings.NewReader(diff)
	if output, err := cmd.CombinedOutput(); err != nil {
		t.Fatalf("%v: %s", err, output)
	}
	content, err := os.ReadFile(path)
	if err != nil || string(content) != string(before) {
		t.Fatalf("source was changed: %v", err)
	}
}

func TestNormalizePatchLineEndings(t *testing.T) {
	got := normalizePatchLineEndings([]byte("diff --git a/file b/file\r\n--- a/file\r\n+++ b/file\r\n@@ -1 +1 @@\r\n-old\r\n+new\r\n"))
	if strings.Contains(got, "\r") || !strings.Contains(got, "@@ -1 +1 @@\n-old\n+new\n") {
		t.Fatalf("patch line endings were not normalized: %q", got)
	}
}

func TestGitDiffPathUsesStableSeparators(t *testing.T) {
	if got := gitDiffPath(`before\0`); got != "before/0" {
		t.Fatalf("Git diff path is not platform-independent: %q", got)
	}
}

func TestPatchDecisionIsPersistentAndOneTime(t *testing.T) {
	db, err := openMemory(filepath.Join(t.TempDir(), "assistant.sqlite"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	ctx := context.Background()
	root := t.TempDir()
	source := []byte("package fixture\n")
	if err := os.WriteFile(filepath.Join(root, "file.go"), source, 0600); err != nil {
		t.Fatal(err)
	}
	digest := sha256.Sum256(source)
	agent := &Agent{memory: db, root: root}
	if _, err := db.Exec("INSERT INTO jarvis_patches(path,explanation,diff,tests,source_hash) VALUES(?,?,?,?,?)", "file.go", "reason", "diff", "pass", hex.EncodeToString(digest[:])); err != nil {
		t.Fatal(err)
	}
	state, err := agent.Snapshot(ctx)
	if err != nil || len(state.PendingPatches) != 1 {
		t.Fatalf("unexpected pending patches: %+v, %v", state, err)
	}
	if err := agent.Decide(ctx, state.PendingPatches[0].ID, "approved"); err != nil {
		t.Fatal(err)
	}
	if err := agent.Decide(ctx, state.PendingPatches[0].ID, "rejected"); err == nil {
		t.Fatal("decision was overwritten")
	}
	state, err = agent.Snapshot(ctx)
	if err != nil || len(state.PendingPatches) != 0 || len(state.Events) != 1 {
		t.Fatalf("unexpected final state: %+v, %v", state, err)
	}
}

func TestOpenMemoryMigratesPatchSourceHash(t *testing.T) {
	path := filepath.Join(t.TempDir(), "legacy.sqlite")
	legacy, err := sql.Open("sqlite", path)
	if err != nil {
		t.Fatal(err)
	}
	_, err = legacy.Exec("CREATE TABLE jarvis_patches (id INTEGER PRIMARY KEY, path TEXT NOT NULL, explanation TEXT NOT NULL, diff TEXT NOT NULL UNIQUE, tests TEXT NOT NULL, decision TEXT NOT NULL DEFAULT 'pending')")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := legacy.Exec("INSERT INTO jarvis_patches(path,explanation,diff,tests) VALUES('server.go','reason','diff','pass')"); err != nil {
		t.Fatal(err)
	}
	if err := legacy.Close(); err != nil {
		t.Fatal(err)
	}
	migrated, err := openMemory(path)
	if err != nil {
		t.Fatal(err)
	}
	defer migrated.Close()
	var hash string
	if err := migrated.QueryRow("SELECT source_hash FROM jarvis_patches WHERE id=1").Scan(&hash); err != nil {
		t.Fatal(err)
	}
	if hash != "" {
		t.Fatalf("legacy patch source hash should start empty: %q", hash)
	}
}

func TestPatchApprovalRejectsChangedSource(t *testing.T) {
	root := t.TempDir()
	path := filepath.Join(root, "server.go")
	original := []byte("package fixture\n")
	if err := os.WriteFile(path, original, 0600); err != nil {
		t.Fatal(err)
	}
	digest := sha256.Sum256(original)
	db, err := openMemory(filepath.Join(t.TempDir(), "assistant.sqlite"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	result, err := db.Exec("INSERT INTO jarvis_patches(path,explanation,diff,tests,source_hash) VALUES(?,?,?,?,?)", "server.go", "reason", "diff", "passed", hex.EncodeToString(digest[:]))
	if err != nil {
		t.Fatal(err)
	}
	id, err := result.LastInsertId()
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte("package fixture\n// changed after review\n"), 0600); err != nil {
		t.Fatal(err)
	}
	agent := &Agent{memory: db, root: root}
	if err := agent.Decide(context.Background(), id, "approved"); err == nil {
		t.Fatal("approved a stale patch after its source changed")
	}
	state, err := agent.Snapshot(context.Background())
	if err != nil || len(state.PendingPatches) != 1 {
		t.Fatalf("stale patch was not kept pending: %+v, %v", state, err)
	}
}

func TestModelTransportDeniesExternalDialAndRedirects(t *testing.T) {
	model, err := newLocalModel("http://127.0.0.1:11434", "test")
	if err != nil {
		t.Fatal(err)
	}
	transport := model.client.Transport.(*http.Transport)
	if transport.Proxy != nil {
		t.Fatal("proxy enabled")
	}
	if _, err := transport.DialContext(context.Background(), "tcp", "192.0.2.10:80"); err == nil {
		t.Fatal("external dial allowed")
	}
	if err := model.client.CheckRedirect(nil, nil); err != http.ErrUseLastResponse {
		t.Fatal("redirect was allowed")
	}
}

func TestReviewDeltaTracksAddedChangedAndRemovedFiles(t *testing.T) {
	previous := []indexedFile{
		{Path: "changed.go", SHA256: "old"},
		{Path: "removed.yaml", SHA256: "gone"},
	}
	current := []indexedFile{
		{Path: "added.go", SHA256: "new"},
		{Path: "changed.go", SHA256: "updated"},
	}
	delta := reviewFileDelta(current, previous)
	if !delta.Compared || len(delta.AddedFiles) != 1 || delta.AddedFiles[0] != "added.go" || len(delta.ChangedFiles) != 1 || delta.ChangedFiles[0] != "changed.go" || len(delta.RemovedFiles) != 1 || delta.RemovedFiles[0] != "removed.yaml" {
		t.Fatalf("incorrect review delta: %+v", delta)
	}
}

func TestReadOnlyReviewPersistsIndexAndEvidence(t *testing.T) {
	root := t.TempDir()
	if err := os.WriteFile(filepath.Join(root, "server.go"), []byte("package fixture\nimport (\"net/http\"; \"net\")\nvar tags = []string{\"tag:aura\"}\nvar server = http.Server{Addr: \":8080\"}\nfunc listener() { _, _ = net.Listen(\"tcp\", \":8081\") }\n"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(root, "settings.yaml"), []byte("listen_address: :8080\n"), 0600); err != nil {
		t.Fatal(err)
	}
	dataDir := filepath.Join(t.TempDir(), "state")
	agent, err := OpenAgent(dataDir, root, "http://127.0.0.1:11434", "test-model")
	if err != nil {
		t.Fatal(err)
	}
	defer agent.Close()
	ctx := context.Background()
	if _, err := agent.Converse(ctx, "/review", ""); err != nil {
		t.Fatal(err)
	}
	state, err := agent.Snapshot(ctx)
	if err != nil || state.LastReviewID == 0 || state.IndexedFiles != 2 || state.IndexedSymbols == 0 || len(state.PendingPatches) != 0 {
		t.Fatalf("unexpected read-only review state: %+v, %v", state, err)
	}
	reviews, err := agent.RecentReviews(ctx, 5)
	if err != nil || len(reviews) != 1 {
		t.Fatalf("review not retrievable: %+v, %v", reviews, err)
	}
	if reviews[0].Model != "test-model" || reviews[0].TestResult == "" || len(reviews[0].Findings) == 0 {
		t.Fatalf("review record missing model, test result, or findings: %+v", reviews[0])
	}
	if len(reviews[0].ModuleTags) != 1 || reviews[0].ModuleTags[0].Tag != "tag:aura" || len(reviews[0].NetworkEndpoints) != 2 {
		t.Fatalf("review record missing module tags or network endpoints: %+v", reviews[0])
	}
	foundLine := false
	for _, finding := range reviews[0].Findings {
		if finding.Source == "settings.yaml" && finding.Line == 1 {
			foundLine = true
			if finding.ObservedAt == "" || finding.Subject != "listen_address" {
				t.Fatalf("finding is missing provenance: %+v", finding)
			}
		}
	}
	if !foundLine {
		t.Fatalf("review findings lack source line: %+v", reviews[0].Findings)
	}
	var indexJSON string
	if err := agent.memory.QueryRow("SELECT index_json FROM jarvis_reviews WHERE id=?", state.LastReviewID).Scan(&indexJSON); err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(indexJSON, "sha256") || !strings.Contains(indexJSON, "server.go") {
		t.Fatalf("review index does not persist file hashes: %s", indexJSON)
	}
	if err := os.WriteFile(filepath.Join(root, "server.go"), []byte("package fixture\n// second revision\n"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.Remove(filepath.Join(root, "settings.yaml")); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(root, "new.conf"), []byte("port = 8081\n"), 0600); err != nil {
		t.Fatal(err)
	}
	secondReport, err := agent.Converse(ctx, "/review", "")
	if err != nil || !strings.Contains(secondReport, "Compared with review #1: 1 added, 1 changed, 1 removed") {
		t.Fatalf("review did not explain changes: %q, %v", secondReport, err)
	}
	secondState, err := agent.Snapshot(ctx)
	if err != nil {
		t.Fatal(err)
	}
	reviews, err = agent.RecentReviews(ctx, 5)
	if err != nil || len(reviews) != 2 {
		t.Fatalf("review history missing second revision: %+v, %v", reviews, err)
	}
	changes := reviews[0].Changes
	if reviews[0].PreviousReviewID != state.LastReviewID || !changes.Compared || strings.Join(changes.AddedFiles, ",") != "new.conf" || strings.Join(changes.ChangedFiles, ",") != "server.go" || strings.Join(changes.RemovedFiles, ",") != "settings.yaml" {
		t.Fatalf("incorrect persisted review delta: %+v", reviews[0])
	}
	if err := agent.Close(); err != nil {
		t.Fatal(err)
	}
	reopened, err := OpenAgent(dataDir, root, "http://127.0.0.1:11434", "test-model")
	if err != nil {
		t.Fatalf("could not reopen review history: %v", err)
	}
	defer reopened.Close()
	restored, err := reopened.Snapshot(ctx)
	if err != nil || restored.LastReviewID != secondState.LastReviewID || restored.IndexedFiles != 2 || restored.IndexedSymbols == 0 {
		t.Fatalf("review state was not restored: %+v, %v", restored, err)
	}
}

func TestOfflinePatchValidationQueuesHashBoundDiff(t *testing.T) {
	if os.Getenv("AURACORE_TEST_JARVIS_SANDBOX") != "1" {
		t.Skip("requires working OS isolation for nested Go tests")
	}
	root := t.TempDir()
	if err := os.WriteFile(filepath.Join(root, "go.mod"), []byte("module github.com/AwesomeDadNO/AuraSystem/AuraCore\n\ngo 1.27\n"), 0600); err != nil {
		t.Fatal(err)
	}
	source := []byte("package fixture\nimport \"net/http\"\nvar s = http.Server{Addr: \":8080\"}\n")
	path := filepath.Join(root, "server.go")
	if err := os.WriteFile(path, source, 0600); err != nil {
		t.Fatal(err)
	}
	test := "package fixture\nimport (\"net\";\"testing\")\nfunc TestHeaderTimeout(t *testing.T) { if s.ReadHeaderTimeout <= 0 { t.Fatal(\"missing timeout\") }; l,err:=net.Listen(\"tcp\",\"127.0.0.1:0\"); if err!=nil { t.Fatal(err) }; l.Close() }\n"
	if err := os.WriteFile(filepath.Join(root, "server_test.go"), []byte(test), 0600); err != nil {
		t.Fatal(err)
	}
	agent, err := OpenAgent(filepath.Join(t.TempDir(), "state"), root, "http://127.0.0.1:11434", "test")
	if err != nil {
		t.Fatal(err)
	}
	defer agent.Close()
	ctx := context.Background()
	after, changed, err := hardenHTTP("server.go", source)
	if err != nil || !changed {
		t.Fatalf("supported patch was not generated: changed=%t err=%v", changed, err)
	}
	count, err := agent.validateEdits(ctx, []sourceEdit{{path: "server.go", before: source, after: after}})
	if err != nil || count != 1 {
		t.Fatalf("patch validation failed: queued=%d err=%v", count, err)
	}
	state, err := agent.Snapshot(ctx)
	if err != nil || len(state.PendingPatches) != 1 {
		t.Fatalf("unexpected pending patch state: %+v, %v", state, err)
	}
	if len(state.PendingPatches[0].SourceHash) != 64 {
		t.Fatalf("patch source hash missing: %+v", state.PendingPatches[0])
	}
	data, err := os.ReadFile(path)
	if err != nil || string(data) != string(source) {
		t.Fatalf("source changed: %v", err)
	}
}
