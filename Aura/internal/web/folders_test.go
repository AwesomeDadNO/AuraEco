package web

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
)

func TestListFolders(t *testing.T) {
	s, mux, dir := backupServer(t, false) // before setup: no login needed
	s.registerFolderRoutes(mux)
	_ = os.MkdirAll(filepath.Join(dir, "Filmer", "Barn"), 0o755)
	_ = os.MkdirAll(filepath.Join(dir, ".skjult"), 0o755)
	_ = os.WriteFile(filepath.Join(dir, "fil.txt"), []byte("x"), 0o644)
	w := httptest.NewRecorder()
	mux.ServeHTTP(w, httptest.NewRequest("GET", "/api/v1/folders?path="+dir, nil))
	var out struct {
		Path    string        `json:"path"`
		Parent  string        `json:"parent"`
		Folders []folderEntry `json:"folders"`
		Roots   []folderEntry `json:"roots"`
	}
	if err := json.Unmarshal(w.Body.Bytes(), &out); err != nil || w.Code != 200 {
		t.Fatalf("%d %s", w.Code, w.Body)
	}
	if len(out.Folders) != 1 || out.Folders[0].Name != "Filmer" || out.Parent == "" || len(out.Roots) == 0 {
		t.Fatalf("listing: %+v", out)
	}
	for _, bad := range []string{"relative/path", filepath.Join(dir, "nope")} {
		w := httptest.NewRecorder()
		mux.ServeHTTP(w, httptest.NewRequest("GET", "/api/v1/folders?path="+bad, nil))
		if w.Code == http.StatusOK {
			t.Errorf("%s listed", bad)
		}
	}
	// After setup the picker needs the admin (httptest requests come from a non-local address).
	s2, mux2, _ := backupServer(t, true)
	s2.registerFolderRoutes(mux2)
	w = httptest.NewRecorder()
	mux2.ServeHTTP(w, httptest.NewRequest("GET", "/api/v1/folders?path="+dir, nil))
	if w.Code != http.StatusUnauthorized {
		t.Fatalf("after setup without login: %d", w.Code)
	}
}
