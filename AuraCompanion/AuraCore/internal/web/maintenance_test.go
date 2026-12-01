package web

import (
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestTVMaintenance(t *testing.T) {
	s, mux, dir := backupServer(t, true)
	s.registerMaintenance(mux)
	pair := func(id, kind string) string {
		t.Helper()
		code, err := s.devices.NewCode("admin")
		if err != nil {
			t.Fatal(err)
		}
		token, _, err := s.devices.ClaimCode(code.Code, id, id, kind)
		if err != nil {
			t.Fatal(err)
		}
		return "Bearer " + token
	}
	tv := pair("tv-1", "TV")
	otherTV := pair("tv-2", "TV")
	tablet := pair("tablet-1", "TABLET")
	cookie := "auracore_session=" + s.sessions.Create()
	const route = "/api/v1/link/maintenance"
	const grant = "/api/v1/admin/devices/tv-1/maintenance"
	check := func(w *httptest.ResponseRecorder, want int) {
		t.Helper()
		if w.Code != want {
			t.Fatalf("wanted %d, got %d: %s", want, w.Code, w.Body)
		}
	}
	change := func(path, body string) *httptest.ResponseRecorder {
		return call(mux, "PUT", path, []byte(body), "Cookie", cookie, "Content-Type", "application/json")
	}
	request := func(method, path, token string) *httptest.ResponseRecorder {
		return call(mux, method, path, nil, "Authorization", token)
	}

	check(request("GET", route+"/errors", ""), http.StatusUnauthorized)
	check(request("GET", route, tv), http.StatusForbidden)
	r := httptest.NewRequest("PUT", grant, strings.NewReader(`{"enabled":true}`))
	r.Host = "localhost:7777"
	r.Header.Set("Content-Type", "application/json")
	r.Header.Set("Authorization", tv)
	w := httptest.NewRecorder()
	mux.ServeHTTP(w, r)
	check(w, http.StatusUnauthorized)

	check(change("/api/v1/admin/devices/tablet-1/maintenance", `{"enabled":true}`), http.StatusNotFound)
	check(change(grant, `{"enabled":true}`), http.StatusOK)
	check(request("GET", route, otherTV), http.StatusForbidden)
	check(request("GET", route, tablet), http.StatusForbidden)
	check(request("GET", route, tv), http.StatusOK)
	check(request("POST", route+"/backup", tv), http.StatusBadRequest)

	check(call(mux, "PUT", "/api/v1/backup", []byte(`{"password":"test backup password"}`), "Cookie", cookie), http.StatusOK)
	check(request("POST", route+"/backup", tv), http.StatusAccepted)
	deadline := time.Now().Add(5 * time.Second)
	for s.maintenanceBackupActive.Load() && time.Now().Before(deadline) {
		time.Sleep(10 * time.Millisecond)
	}
	cfg := s.store.Get()
	backup := cfg.Backup
	if s.maintenanceBackupActive.Load() || backup.LastAt == "" || backup.LastErr != "" {
		t.Fatalf("TV backup did not finish successfully: %s", backup.LastErr)
	}
	if files := s.backupFiles(s.backupDir(cfg)); len(files) != 1 {
		t.Fatalf("expected one TV backup, got %d", len(files))
	}

	err := os.WriteFile(filepath.Join(dir, "auracore.log"), []byte("INFO ready\nWARN test warning\n"), 0o600)
	if err != nil {
		t.Fatal(err)
	}
	logs := request("GET", route+"/errors", tv)
	check(logs, http.StatusOK)
	if !strings.Contains(logs.Body.String(), "test warning") || strings.Contains(logs.Body.String(), "INFO ready") {
		t.Fatalf("unexpected recent errors: %s", logs.Body)
	}
	restarted := make(chan string, 1)
	s.OnServerAction = func(action string) { restarted <- action }
	check(request("POST", route+"/restart", tv), http.StatusAccepted)
	select {
	case action := <-restarted:
		if action != "restart" {
			t.Fatalf("unexpected server action: %s", action)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("restart was not requested")
	}
	check(change(grant, `{"enabled":false}`), http.StatusOK)
	check(request("POST", route+"/restart", tv), http.StatusForbidden)
}
