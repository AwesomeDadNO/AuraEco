package auraconnect

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func strPtr(s string) *string { return &s }

func TestSmartMergePreservesIsolatedModulesAndCredentialsLWW(t *testing.T) {
	st, err := Open(filepath.Join(t.TempDir(), "auraconnect.db"))
	if err != nil {
		t.Fatalf("open store: %v", err)
	}
	defer st.Close()

	// 1. AuraAmp pushes profile + ARL + modules["amp"]
	ampSnap := AuraSnapshot{
		SchemaVersion:  1,
		SourceApp:      "no.aura.amp",
		SourceDeviceID: "desktop-1",
		Core: CoreBundle{
			ActiveProfileID: MainProfile,
			Profiles: []AuraProfile{
				{
					ID:        MainProfile,
					Name:      "Hovedprofil",
					Role:      "ADMIN",
					UpdatedAt: 1000,
					Credentials: ProfileCredentials{
						DeezerArl: strPtr("arl_initial_123"),
						UpdatedAt: 1000,
					},
				},
			},
			TrustedPeers: []TrustedPeerDevice{
				{DeviceID: "desktop-1", Name: "MacBook", Platform: "macos", SharedSecretBase64: "abc"},
			},
			GlobalPreferences: GlobalPreferences{
				ThemeID:                "nordic_pine_orange",
				Language:               "en",
				ScreensaverIdleSeconds: 180,
				UpdatedAt:              1000,
			},
		},
		Modules: map[string]json.RawMessage{
			"amp": json.RawMessage(`{"preferredAudioQuality":"FLAC","likedTrackIds":["t1"]}`),
		},
	}

	merged1, err := st.MergeAndSave(ampSnap)
	if err != nil {
		t.Fatalf("merge amp: %v", err)
	}
	if string(merged1.Modules["amp"]) == "" {
		t.Fatalf("expected amp module saved")
	}

	// 2. AuraHome pushes rooms/scenes in modules["home"] + newer ARL, with OLDER global prefs
	homeSnap := AuraSnapshot{
		SchemaVersion:  1,
		SourceApp:      "no.aura.home",
		SourceDeviceID: "iphone-1",
		Core: CoreBundle{
			ActiveProfileID: MainProfile,
			Profiles: []AuraProfile{
				{
					ID:        MainProfile,
					Name:      "Stale Name",
					Role:      "ADMIN",
					UpdatedAt: 500, // older than 1000 -> should NOT overwrite name
					Credentials: ProfileCredentials{
						DeezerArl: strPtr("arl_updated_999"),
						UpdatedAt: 2000, // newer -> MUST win
					},
				},
			},
			GlobalPreferences: GlobalPreferences{
				ThemeID:                "old_theme",
				ScreensaverIdleSeconds: 600,
				UpdatedAt:              500, // older -> should NOT overwrite
			},
		},
		Modules: map[string]json.RawMessage{
			"home": json.RawMessage(`{"rooms":[{"id":"stue","name":"Stue"}]}`),
		},
	}

	merged2, err := st.MergeAndSave(homeSnap)
	if err != nil {
		t.Fatalf("merge home: %v", err)
	}

	if _, ok := merged2.Modules["amp"]; !ok {
		t.Fatalf("amp module pocket was lost during home merge")
	}
	if _, ok := merged2.Modules["home"]; !ok {
		t.Fatalf("home module pocket missing")
	}
	if merged2.Core.GlobalPreferences.ScreensaverIdleSeconds != 180 {
		t.Fatalf("older global prefs overwrote newer: got %d", merged2.Core.GlobalPreferences.ScreensaverIdleSeconds)
	}
	if len(merged2.Core.Profiles) != 1 {
		t.Fatalf("expected 1 merged profile, got %d", len(merged2.Core.Profiles))
	}
	p := merged2.Core.Profiles[0]
	if p.Name != "Hovedprofil" {
		t.Fatalf("older profile name overwrote newer: got %q", p.Name)
	}
	if p.Credentials.DeezerArl == nil || *p.Credentials.DeezerArl != "arl_updated_999" {
		t.Fatalf("expected newer ARL to win, got %v", p.Credentials.DeezerArl)
	}

	// Verify SQLite BackupTo works cleanly
	backupPath := filepath.Join(t.TempDir(), "auraconnect-backup.db")
	if err := st.BackupTo(backupPath); err != nil {
		t.Fatalf("BackupTo failed: %v", err)
	}
}

func TestHTTPHandlersAndRealtimeStream(t *testing.T) {
	st, err := Open(filepath.Join(t.TempDir(), "auraconnect.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()

	hub := NewHub(st)
	mux := http.NewServeMux()
	hub.RegisterRoutes(mux)
	srv := httptest.NewServer(mux)
	defer srv.Close()

	// 1. Hello endpoint
	resp, err := http.Get(srv.URL + "/api/auraconnect/hello")
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("hello status = %d", resp.StatusCode)
	}
	var hello map[string]any
	if err := json.NewDecoder(resp.Body).Decode(&hello); err != nil {
		t.Fatal(err)
	}
	if hello["protocol"] != "AuraConnect/1.0" || hello["role"] != "core" {
		t.Fatalf("unexpected hello: %#v", hello)
	}

	// 2. Open SSE stream for tv-stue-01
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	streamReq, _ := http.NewRequestWithContext(ctx, http.MethodGet, srv.URL+"/api/auraconnect/stream?deviceId=tv-stue-01", nil)
	streamResp, err := http.DefaultClient.Do(streamReq)
	if err != nil {
		t.Fatal(err)
	}
	defer streamResp.Body.Close()

	received := make(chan Envelope, 4)
	go func() {
		sc := bufio.NewScanner(streamResp.Body)
		for sc.Scan() {
			line := sc.Text()
			if strings.HasPrefix(line, "data: ") {
				var env Envelope
				if json.Unmarshal([]byte(strings.TrimPrefix(line, "data: ")), &env) == nil {
					received <- env
				}
			}
		}
	}()

	// Wait briefly for client registration
	deadline := time.Now().Add(time.Second)
	for hub.ConnectedCount() == 0 && time.Now().Before(deadline) {
		time.Sleep(10 * time.Millisecond)
	}

	// 3. Push snapshot from phone-1 -> TV stream should receive sync.snapshotUpdated
	snapBody, _ := json.Marshal(AuraSnapshot{
		SourceApp:      "no.aura.amp",
		SourceDeviceID: "phone-1",
		Core: CoreBundle{
			ActiveProfileID: MainProfile,
			Profiles: []AuraProfile{
				{ID: MainProfile, Name: "Hovedprofil", Role: "ADMIN", UpdatedAt: 3000},
			},
		},
		Modules: map[string]json.RawMessage{
			"amp": json.RawMessage(`{"preferredAudioQuality":"FLAC"}`),
		},
	})
	pushResp, err := http.Post(srv.URL+"/api/auraconnect/snapshot", "application/json", bytes.NewReader(snapBody))
	if err != nil {
		t.Fatal(err)
	}
	pushResp.Body.Close()
	if pushResp.StatusCode != http.StatusOK {
		t.Fatalf("push snapshot status = %d", pushResp.StatusCode)
	}

	select {
	case env := <-received:
		if env.Module != "sync" || env.Action != "snapshotUpdated" {
			t.Fatalf("unexpected snapshot event: %#v", env)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for snapshotUpdated over /api/auraconnect/stream")
	}

	// 4. Dispatch AuraPlay cast directly to tv-stue-01
	castBody, _ := json.Marshal(Envelope{
		SenderID: "phone-1",
		TargetID: "tv-stue-01",
		Module:   "play",
		Action:   "cast",
		Payload:  json.RawMessage(`{"title":"Blinding Lights"}`),
	})
	dispResp, err := http.Post(srv.URL+"/api/auraconnect/dispatch", "application/json", bytes.NewReader(castBody))
	if err != nil {
		t.Fatal(err)
	}
	dispResp.Body.Close()
	if dispResp.StatusCode != http.StatusAccepted {
		t.Fatalf("dispatch status = %d", dispResp.StatusCode)
	}

	select {
	case env := <-received:
		if env.Module != "play" || env.Action != "cast" {
			t.Fatalf("unexpected dispatch event: %#v", env)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for play.cast over /api/auraconnect/stream")
	}
}

func TestGuardedAmpLibraryUsesSelectedProfile(t *testing.T) {
	scope := DeviceScope{ID: "phone", Profiles: []string{"a", "b"}, SelectedProfile: "a"}
	input := AuraSnapshot{Modules: map[string]json.RawMessage{
		"amp":         json.RawMessage(`{"likedTrackIds":["a-track"]}`),
		"amp_library": json.RawMessage(`{"byProfile":{"a":{"playlists":["a-list"]},"b":{"playlists":["forged"]}}}`),
	}}
	if !scope.incoming(&input) || len(input.Modules) != 2 {
		t.Fatal("expected two scoped pockets")
	}
	if _, ok := input.Modules["amp_library_profile_b"]; ok {
		t.Fatal("write to a different profile escaped scope")
	}
	input.Modules["amp_library_profile_b"] = json.RawMessage(`{"playlists":["b-list"]}`)
	view := scope.snapshot(&input)
	if got := string(view.Modules["amp_library"]); got != `{"byProfile":{"a":{"playlists":["a-list"]}}}` {
		t.Fatalf("unexpected profile projection: %s", got)
	}
	if len(view.Modules) != 2 {
		t.Fatal("internal profile storage keys were exposed")
	}
}
