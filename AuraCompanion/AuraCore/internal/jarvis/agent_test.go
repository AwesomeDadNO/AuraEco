package jarvis

import (
	"context"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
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
	cmd := exec.Command("git", "apply", "--check", "-")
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

func TestPatchDecisionIsPersistentAndOneTime(t *testing.T) {
	db, err := openMemory(filepath.Join(t.TempDir(), "assistant.sqlite"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	ctx := context.Background()
	agent := &Agent{memory: db}
	if _, err := db.Exec("INSERT INTO jarvis_patches(path,explanation,diff,tests) VALUES('file','reason','diff','pass')"); err != nil {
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

func TestOfflineReviewQueuesValidatedDiff(t *testing.T) {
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
	if _, err := agent.Converse(ctx, "/review", ""); err != nil {
		t.Fatal(err)
	}
	state, err := agent.Snapshot(ctx)
	if err != nil || len(state.PendingPatches) != 1 || state.LastAudit == nil {
		t.Fatalf("unexpected audit state: %+v, %v", state, err)
	}
	data, err := os.ReadFile(path)
	if err != nil || string(data) != string(source) {
		t.Fatalf("source changed: %v", err)
	}
}
