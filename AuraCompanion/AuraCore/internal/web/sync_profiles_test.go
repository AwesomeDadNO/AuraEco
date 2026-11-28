package web

import (
	"context"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/aurasync"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/database"
)

func TestDeletedTeenProfileCanBeReplacedOrRestored(t *testing.T) {
	dir := t.TempDir()
	db, err := database.Open(filepath.Join(dir, "core.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	syncService, err := aurasync.New(filepath.Join(dir, "sync.db"), func() aurasync.Config { return aurasync.Config{Tokens: map[string]string{"test-token": "p_admin"}} }, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer syncService.Close()
	server := &Server{db: db, AuraSync: syncService}
	request := func(handler http.HandlerFunc, method, id, body string, status int) {
		t.Helper()
		r := httptest.NewRequest(method, "/profiles/"+id, strings.NewReader(body))
		r.SetPathValue("id", id)
		w := httptest.NewRecorder()
		handler.ServeHTTP(w, r)
		if w.Code != status {
			t.Fatalf("%s %s returned %d, want %d: %s", method, id, w.Code, status, w.Body)
		}
	}
	mux := http.NewServeMux()
	syncService.RegisterRoutes(mux)
	writeArchive := func(expected int) {
		t.Helper()
		body := `{"events":[{"deviceId":"test","entity":"profile-pref","entityId":"aurabox.profile-backup.v1","payload":{"key":"aurabox.profile-backup.v1","value":"test archive"}}]}`
		r := httptest.NewRequest("POST", "/api/v1/sync/events", strings.NewReader(body))
		r.Header.Set("Authorization", "Bearer test-token")
		r.Header.Set("X-Profile-ID", "old")
		w := httptest.NewRecorder()
		mux.ServeHTTP(w, r)
		if w.Code != expected || expected == 202 && !strings.Contains(w.Body.String(), `"accepted":1`) {
			t.Fatalf("archive returned %d: %s", w.Code, w.Body)
		}
	}
	const teen = `{"name":"Test profile","is_kids":true,"age_group":"teen"}`
	request(server.putProfile, "PUT", "old", teen, 200)
	request(server.putProfile, "PUT", "old", `{"name":"Test profile","is_kids":true}`, 200)
	profiles, err := db.GetUserProfiles(context.Background())
	if err != nil || len(profiles) != 1 || profiles[0].AgeGroup != "teen" || !profiles[0].IsKids {
		t.Fatalf("legacy write changed teen profile: %+v, %v", profiles, err)
	}
	request(server.manageSyncProfile, "DELETE", "old", "", 200)
	request(server.putProfile, "PUT", "old", teen, 409)
	writeArchive(409)
	request(server.putProfile, "PUT", "new", teen, 200)
	request(server.restoreDeletedSyncProfile, "POST", "new", teen, 409)
	request(server.restoreDeletedSyncProfile, "POST", "old", teen, 200)
	writeArchive(202)
	request(server.putProfile, "PUT", "old", teen, 200)
	profiles, err = db.GetUserProfiles(context.Background())
	if err != nil || len(profiles) != 2 || profiles[0].AgeGroup != "teen" || profiles[1].AgeGroup != "teen" {
		t.Fatalf("profiles after replacement and recovery: %+v, %v", profiles, err)
	}
}
