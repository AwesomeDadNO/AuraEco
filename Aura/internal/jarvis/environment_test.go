package jarvis

import (
	"os"
	"path/filepath"
	"runtime/debug"
	"testing"
)

func TestModulesForBuildFallsBackToGoModInAncestor(t *testing.T) {
	root := t.TempDir()
	if err := os.WriteFile(filepath.Join(root, "go.mod"), []byte("module example.local/aura\n\ngo 1.24\n\nrequire example.com/library v1.2.3\n"), 0600); err != nil {
		t.Fatal(err)
	}
	nested := filepath.Join(root, "cmd", "service")
	if err := os.MkdirAll(nested, 0700); err != nil {
		t.Fatal(err)
	}
	modules, err := modulesForBuild(nested, &debug.BuildInfo{}, true)
	if err != nil || len(modules) != 1 || modules[0].Path != "example.com/library" || modules[0].Version != "v1.2.3" {
		t.Fatalf("ancestor go.mod fallback failed: %+v, %v", modules, err)
	}
}

func TestModulesForBuildAllowsMissingGoModAtFilesystemRoot(t *testing.T) {
	modules, err := modulesForBuild("/", nil, false)
	if err != nil || len(modules) != 0 {
		t.Fatalf("missing go.mod should produce an empty environment: %+v, %v", modules, err)
	}
}
