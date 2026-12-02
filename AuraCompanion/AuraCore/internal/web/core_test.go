package web

import (
	"encoding/json"
	"net/http"
	"path/filepath"
	"strings"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/core"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/database"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/energy"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/remote"
)

type pingModule struct{}

func (pingModule) ID() string   { return "ping" }
func (pingModule) Name() string { return "Ping" }
func (pingModule) Register(h *core.Host) error {
	h.Handle("GET", "/who", core.AdminOrDevice, func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, http.StatusOK, core.WhoFrom(r))
	})
	return nil
}

func TestCoreCollectsEventsAndGatesModules(t *testing.T) {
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
	if err := s.kernel.Add(pingModule{}); err != nil {
		t.Fatal(err)
	}
	mux := http.NewServeMux()
	s.registerCoreRoutes(mux)
	h := securityHeaders(mux)

	// The smart home, playback, pairing and security all land in the log.
	val := 21.5
	s.reportHome(home.Snapshot{Devices: []home.Device{
		{ID: "hue:light:1", Name: "Taklampe", Kind: "light", Room: "Stue", On: true, Available: true},
		{ID: "sensor.stue", Name: "Temperatur", Kind: "sensor", Room: "Stue", Available: true, Value: &val},
		{ID: "scene.kino", Name: "Kino", Kind: "scene"},
	}})
	s.reportPlayback(remote.SessionState{DeviceID: "tv-1", DeviceName: "Stue-TV", Title: "Film", MediaID: "tmdb:movie:1", IsPlaying: true})
	s.reportPlayback(remote.SessionState{DeviceID: "tv-1", Title: "Film", MediaID: "tmdb:movie:1", IsPlaying: true, PositionMS: 5000})
	s.reportPlayback(remote.SessionState{DeviceID: "tv-1"})
	s.guard.Record("login_failed", "192.168.1.66", "wrong password")

	w := send(h, "GET", "/api/v1/eventlog?kinds=home.,media.,guard.", "127.0.0.1:1", "localhost:8989", "")
	var got struct {
		Events []core.Event `json:"events"`
	}
	if err := json.Unmarshal(w.Body.Bytes(), &got); err != nil || w.Code != 200 {
		t.Fatalf("events: %d %s", w.Code, w.Body)
	}
	count := map[string]int{}
	for _, e := range got.Events {
		count[e.Kind]++
	}
	if count["home.added"] != 2 || count["media.play"] != 1 || count["media.stop"] != 1 || count["guard.login_failed"] != 1 {
		t.Fatalf("events by kind: %v", count) // the scene is not a thing; a position update is not an event
	}
	if w := send(h, "GET", "/api/v1/eventlog", "192.168.1.50:1", "core:8989", ""); w.Code != 401 {
		t.Fatalf("the log is the admin's only: %d", w.Code)
	}
	if w := send(h, "GET", "/api/v1/eventlog?kinds=Home.Changed", "127.0.0.1:1", "localhost:8989", ""); w.Code != 400 {
		t.Fatalf("bad kind filter: %d", w.Code)
	}
	w = send(h, "GET", "/api/v1/model", "127.0.0.1:1", "localhost:8989", "")
	var model struct {
		Rooms  []string     `json:"rooms"`
		Things []core.Thing `json:"things"`
	}
	_ = json.Unmarshal(w.Body.Bytes(), &model)
	if len(model.Things) != 2 || len(model.Rooms) != 1 || model.Things[0].Source == "" {
		t.Fatalf("model: %+v", model)
	}

	// A module route goes through the same gate as AuraCore's own: admin here, a paired device, nobody else.
	code, _ := s.devices.NewCode("admin")
	token, _, _ := s.devices.ClaimCode(code.Code, "tv-1", "Stue-TV", "TV")
	if w := send(h, "GET", "/api/v1/ping/who", "192.168.1.20:1", "core:8989", "", "Authorization", "Bearer "+token); w.Code != 200 ||
		!json.Valid(w.Body.Bytes()) || !strings.Contains(w.Body.String(), `"DeviceID":"tv-1"`) {
		t.Fatalf("device: %d %s", w.Code, w.Body)
	}
	if w := send(h, "GET", "/api/v1/ping/who", "127.0.0.1:1", "localhost:8989", ""); w.Code != 200 || !strings.Contains(w.Body.String(), `"Admin":true`) {
		t.Fatalf("admin: %d %s", w.Code, w.Body)
	}
	if w := send(h, "GET", "/api/v1/ping/who", "192.168.1.20:1", "core:8989", ""); w.Code != 401 {
		t.Fatalf("nobody: %d", w.Code)
	}
	if w := send(h, "PUT", "/api/v1/modules/ping", "127.0.0.1:1", "localhost:8989", `{"enabled":false}`); w.Code != 200 {
		t.Fatalf("switch off: %d %s", w.Code, w.Body)
	}
	if w := send(h, "GET", "/api/v1/ping/who", "127.0.0.1:1", "localhost:8989", ""); w.Code != 404 {
		t.Fatalf("switched-off module: %d", w.Code)
	}

	// Energy is a module: off on a new install, on once the owner switches it on, and readable only by the admin
	// or a paired device allowed to control the home (paired devices are, unless the owner said no).
	if w := send(h, "GET", "/api/v1/energy", "127.0.0.1:1", "localhost:8989", ""); w.Code != 404 {
		t.Fatalf("energy on a new install: %d", w.Code)
	}
	if w := send(h, "PUT", "/api/v1/modules/energy", "127.0.0.1:1", "localhost:8989", `{"enabled":true}`); w.Code != 200 {
		t.Fatalf("switch energy on: %d %s", w.Code, w.Body)
	}
	if w := send(h, "GET", "/api/v1/energy", "127.0.0.1:1", "localhost:8989", ""); w.Code != 200 {
		t.Fatalf("energy for the admin: %d %s", w.Code, w.Body)
	}
	if w := send(h, "GET", "/api/v1/energy", "192.168.1.20:1", "core:8989", "", "Authorization", "Bearer "+token); w.Code != 200 {
		t.Fatalf("energy for a paired device with remote rights: %d", w.Code)
	}
	if w := send(h, "GET", "/api/v1/energy", "192.168.1.20:1", "core:8989", ""); w.Code != 401 {
		t.Fatalf("energy for nobody: %d", w.Code)
	}
	// AuraHome is a module too: on by default, and gone from the API when the owner switches it off.
	if w := send(h, "GET", "/api/v1/home", "192.168.1.20:1", "core:8989", "", "Authorization", "Bearer "+token); w.Code != 200 {
		t.Fatalf("home for a paired device: %d %s", w.Code, w.Body)
	}
	if w := send(h, "PUT", "/api/v1/modules/home", "127.0.0.1:1", "localhost:8989", `{"enabled":false}`); w.Code != 200 {
		t.Fatalf("switch home off: %d", w.Code)
	}
	if w := send(h, "GET", "/api/v1/home", "127.0.0.1:1", "localhost:8989", ""); w.Code != 404 {
		t.Fatalf("home switched off: %d", w.Code)
	}
	if w := send(h, "DELETE", "/api/v1/eventlog", "127.0.0.1:1", "localhost:8989", ""); w.Code != 200 {
		t.Fatalf("clear: %d", w.Code)
	}
}
