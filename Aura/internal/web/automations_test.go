package web

import (
	"context"
	"encoding/json"
	"net/http"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/core"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/database"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/energy"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/remote"
)

func TestAutomationsAreSavedAndRunOnAFilmStart(t *testing.T) {
	s, _ := securityServer(t)
	db, err := database.Open(filepath.Join(t.TempDir(), "auracore.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	s.db, s.home, s.energy = db, home.New(s.store), energy.New(s.store)
	s.startCore()
	if s.kernel == nil {
		t.Fatal("the core did not start")
	}
	mux := http.NewServeMux()
	s.registerCoreRoutes(mux)
	h := securityHeaders(mux)
	admin := func(method, path, body string) (int, string) {
		w := send(h, method, path, "127.0.0.1:1", "localhost:8989", body, "Content-Type", "application/json")
		return w.Code, w.Body.String()
	}

	body := `{"name":"Film i stua","enabled":true,"when":{"type":"media","state":"play","device":"tv-auto"},
		"only":{},"do":[{"entity_id":"light.stue","action":"brightness","value":20}]}`
	code, out := admin("PUT", "/api/v1/home/automations", body)
	if code != 200 {
		t.Fatalf("save: %d %s", code, out)
	}
	var saved struct{ ID string }
	_ = json.Unmarshal([]byte(out), &saved)
	if saved.ID == "" {
		t.Fatal("no id given")
	}
	if code, out := admin("PUT", "/api/v1/home/automations", `{"name":"x","when":{"type":"rain"},"do":[]}`); code != 400 {
		t.Fatalf("a bad automation was saved: %d %s", code, out)
	}
	if w := send(h, "GET", "/api/v1/home/automations", "192.168.1.20:1", "core:8989", ""); w.Code != 401 {
		t.Fatalf("automations are admin only: %d", w.Code)
	}
	if code, out := admin("GET", "/api/v1/home/automations", ""); code != 200 || !strings.Contains(out, "Film i stua") {
		t.Fatalf("list: %d %s", code, out)
	}

	// The engine runs while AuraHome is on: a film on tv-auto sets it off (the light is not set up, so its step fails,
	// and the run is still logged).
	deadline := time.Now().Add(3 * time.Second)
	for {
		s.automationsMu.Lock()
		running := s.automations != nil
		s.automationsMu.Unlock()
		if running || time.Now().After(deadline) {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	s.reportPlayback(remote.SessionState{DeviceID: "tv-auto", DeviceName: "Stue-TV", Title: "Film", MediaID: "tmdb:movie:1", IsPlaying: true})
	var ran bool
	for !ran && time.Now().Before(deadline.Add(5*time.Second)) {
		evs, _ := s.kernel.Events.Query(context.Background(), core.Filter{Kinds: []string{"home.automation"}})
		ran = len(evs) == 1 && evs[0].Subject == saved.ID
		if !ran {
			time.Sleep(20 * time.Millisecond)
		}
	}
	if !ran {
		t.Fatal("the automation did not run on the film start")
	}

	if code, _ := admin("POST", "/api/v1/home/automations/nope/run", ""); code != 404 {
		t.Fatalf("running an unknown automation: %d", code)
	}
	if code, _ := admin("DELETE", "/api/v1/home/automations/"+saved.ID, ""); code != 200 {
		t.Fatal("delete failed")
	}
	if n := len(s.store.Get().SmartHome.Automations); n != 0 {
		t.Fatalf("%d automations left", n)
	}
}
