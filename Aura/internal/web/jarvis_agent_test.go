package web

import (
	"bufio"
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
	"path/filepath"
	"runtime/debug"
	"strings"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/jarvis"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/jarvisintel"
	"github.com/coder/websocket"
	"github.com/coder/websocket/wsjson"
)

func TestJarvisReviewHistoryIsAuthenticatedAndContainsLineEvidence(t *testing.T) {
	s, _ := securityServer(t)
	root := t.TempDir()
	if err := os.WriteFile(filepath.Join(root, "go.mod"), []byte("module example.local/aura\n\ngo 1.27.4\n\nrequire tailscale.com v1.90.7\n"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(root, "settings.yaml"), []byte("listen_address: :8989\n"), 0600); err != nil {
		t.Fatal(err)
	}
	agent, err := jarvis.OpenAgent(filepath.Join(t.TempDir(), "agent"), root, "http://127.0.0.1:11434", "test")
	if err != nil {
		t.Fatal(err)
	}
	defer agent.Close()
	if _, err := agent.Converse(context.Background(), "/review", ""); err != nil {
		t.Fatal(err)
	}
	s.AttachJarvisAgent(agent)
	handler := s.Handler()
	path := "/api/v1/jarvis/reviews"
	if w := send(handler, "GET", path, "192.168.1.8:5000", "192.168.1.2:8989", ""); w.Code != http.StatusUnauthorized {
		t.Fatalf("review history was exposed to an unpaired client: %d", w.Code)
	}
	w := send(handler, "GET", path, "127.0.0.1:5000", "localhost", "")
	if w.Code != http.StatusOK {
		t.Fatalf("review history unavailable to local admin: %d %s", w.Code, w.Body.String())
	}
	var reviews []jarvis.ReviewSummary
	if err := json.Unmarshal(w.Body.Bytes(), &reviews); err != nil {
		t.Fatal(err)
	}
	if len(reviews) != 1 || len(reviews[0].Findings) != 1 {
		t.Fatalf("unexpected review history: %+v", reviews)
	}
	finding := reviews[0].Findings[0]
	if finding.Source != "settings.yaml" || finding.Line != 1 || finding.Subject != "listen_address" {
		t.Fatalf("review finding lost file/line provenance: %+v", finding)
	}
}

func TestJarvisIntelReadAPIIsAuthenticatedAndOmitsRawFeed(t *testing.T) {
	s, _ := securityServer(t)
	dataDir := filepath.Join(t.TempDir(), "agent")
	root := t.TempDir()
	if err := os.WriteFile(filepath.Join(root, "go.mod"), []byte("module example.local/aura\n\ngo 1.27.4\n\nrequire tailscale.com v1.90.7\n"), 0600); err != nil {
		t.Fatal(err)
	}
	agent, err := jarvis.OpenAgent(dataDir, root, "http://127.0.0.1:11434", "test")
	if err != nil {
		t.Fatal(err)
	}
	defer agent.Close()
	buildInfo, ok := debug.ReadBuildInfo()
	if !ok {
		t.Fatal("test binary does not contain build information")
	}
	var modulePath, moduleVersion string
	for _, dep := range buildInfo.Deps {
		if dep == nil {
			continue
		}
		module := dep
		if dep.Replace != nil {
			module = dep.Replace
		}
		if module.Path != "" && jarvisintel.VersionInRange(module.Version, "= "+module.Version) {
			modulePath, moduleVersion = module.Path, module.Version
			break
		}
	}
	if modulePath == "" {
		t.Fatal("test binary has no versioned dependency")
	}
	agent.SetTailscaleStatusProvider(func() jarvis.TailscaleStatus {
		return jarvis.TailscaleStatus{Available: true, Running: true, Hostname: "aura"}
	})
	store, err := jarvisintel.NewStore(agentDB(t, dataDir))
	if err != nil {
		t.Fatal(err)
	}
	source := jarvisintel.Sources()[1]
	now := time.Now().UTC()
	raw := []byte(fmt.Sprintf(`[{"ghsa_id":"GHSA-api-fixture","summary":"API build-info fixture","vulnerabilities":[{"package":{"ecosystem":"Go","name":%q},"vulnerable_version_range":"< 9999.0.0","first_patched_version":"9999.0.0"}]}]`, modulePath))
	record := jarvisintel.Record{Source: source.Name, URL: source.URL, FetchedAt: now, ExpiresAt: now.Add(time.Hour), RawBody: raw, Summary: []jarvisintel.Summary{{ID: "GHSA-api-fixture", Title: "API build-info fixture", Affected: []jarvisintel.AffectedPackage{{Ecosystem: "Go", Name: modulePath, VersionRange: "< 9999.0.0", FixedVersion: "9999.0.0"}}}}}
	if err := store.Put(context.Background(), record); err != nil {
		t.Fatal(err)
	}
	s.AttachJarvisAgent(agent)
	handler := s.Handler()
	if w := send(handler, "GET", "/api/v1/jarvis/intel", "192.168.1.8:5000", "192.168.1.2:8989", ""); w.Code != http.StatusUnauthorized {
		t.Fatalf("intel exposed to unpaired client: %d", w.Code)
	}
	w := send(handler, "GET", "/api/v1/jarvis/intel", "127.0.0.1:5000", "localhost", "")
	if w.Code != http.StatusOK || !strings.Contains(w.Body.String(), "GHSA-api-fixture") || strings.Contains(w.Body.String(), "secret raw feed") {
		t.Fatalf("unexpected local intel response: %d %s", w.Code, w.Body.String())
	}
	var snapshot jarvis.IntelSnapshot
	if err := json.Unmarshal(w.Body.Bytes(), &snapshot); err != nil {
		t.Fatal(err)
	}
	if snapshot.ModuleCount == 0 || !snapshot.Tailscale.Running || len(snapshot.Alerts) != 1 || snapshot.Alerts[0].AdvisoryID != "GHSA-api-fixture" || snapshot.Alerts[0].Module != modulePath || snapshot.Alerts[0].InstalledVersion != moduleVersion {
		t.Fatalf("endpoint did not match the local environment: %+v", snapshot)
	}
}

func agentDB(t *testing.T, dataDir string) *sql.DB {
	t.Helper()
	db, err := sql.Open("sqlite", filepath.Join(dataDir, "assistant.sqlite"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { db.Close() })
	return db
}

func TestJarvisStreamAndTerminal(t *testing.T) {
	s, _ := securityServer(t)
	dataDir, root := filepath.Join(t.TempDir(), "agent"), t.TempDir()
	source := []byte("package fixture\n")
	if err := os.WriteFile(filepath.Join(root, "server.go"), source, 0600); err != nil {
		t.Fatal(err)
	}
	agent, err := jarvis.OpenAgent(dataDir, root, "http://127.0.0.1:11434", "test")
	if err != nil {
		t.Fatal(err)
	}
	defer agent.Close()
	db, err := sql.Open("sqlite", filepath.Join(dataDir, "assistant.sqlite"))
	if err != nil {
		t.Fatal(err)
	}
	digest := sha256.Sum256(source)
	if _, err := db.Exec("INSERT INTO jarvis_patches(path,explanation,diff,tests,source_hash) VALUES(?,?,?,?,?)", "server.go", "test change", "diff --git a/server.go b/server.go", "Passed: go test", hex.EncodeToString(digest[:])); err != nil {
		db.Close()
		t.Fatal(err)
	}
	if err := db.Close(); err != nil {
		t.Fatal(err)
	}
	s.AttachJarvisAgent(agent)
	handler := s.Handler()
	for _, path := range []string{"/api/v1/jarvis/stream", "/api/v1/jarvis/terminal"} {
		w := send(handler, "GET", path, "192.168.1.8:5000", "192.168.1.2:8989", "")
		if w.Code != http.StatusUnauthorized {
			t.Fatalf("%s: expected 401, got %d", path, w.Code)
		}
	}
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewUnstartedServer(handler)
	_ = srv.Listener.Close()
	srv.Listener = listener
	srv.Start()
	defer srv.Close()
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	request, err := http.NewRequestWithContext(ctx, "GET", srv.URL+"/api/v1/jarvis/stream", nil)
	if err != nil {
		t.Fatal(err)
	}
	response, err := srv.Client().Do(request)
	if err != nil {
		t.Fatal(err)
	}
	defer response.Body.Close()
	reader := bufio.NewReader(response.Body)
	line, err := reader.ReadString('\n')
	if err != nil || !strings.Contains(line, `"state":"idle"`) || !strings.Contains(line, `"path":"server.go"`) {
		t.Fatalf("unexpected SSE: %q, %v", line, err)
	}
	endpoint := "ws" + strings.TrimPrefix(srv.URL, "http") + "/api/v1/jarvis/terminal"
	conn, _, err := websocket.Dial(ctx, endpoint, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.CloseNow()
	if err := wsjson.Write(ctx, conn, map[string]string{"message": "/rule Quiet after eight."}); err != nil {
		t.Fatal(err)
	}
	var result map[string]string
	if err := wsjson.Read(ctx, conn, &result); err != nil || result["reply"] != "Saved locally." {
		t.Fatalf("unexpected reply: %v, %v", result, err)
	}
	decision := send(handler, "POST", "/api/v1/jarvis/patches/1", "127.0.0.1:5000", "localhost", `{"decision":"approved"}`)
	if decision.Code != http.StatusOK {
		t.Fatalf("patch approval failed: %d %s", decision.Code, decision.Body.String())
	}
	updated := false
	for !updated {
		line, err = reader.ReadString('\n')
		if err != nil {
			t.Fatalf("updated SSE was not delivered: %v", err)
		}
		if strings.HasPrefix(line, "data: ") && strings.Contains(line, "Patch approved.") {
			updated = true
		}
	}
}
