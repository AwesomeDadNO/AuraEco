package web

import (
	"bufio"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auraconnect"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/remote"
)

// connectServer is AuraCore with unified AuraConnect and two paired devices: a TV and a phone.
func connectServer(t *testing.T) (s *Server, h http.Handler, tv, phone string) {
	t.Helper()
	s, _ = securityServer(t)
	s.remoteHub, s.home = remote.NewHub(), home.New(s.store)
	acStore, err := auraconnect.Open(filepath.Join(t.TempDir(), "auraconnect.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { acStore.Close() })
	s.AuraConnect = auraconnect.NewHub(acStore)
	pair := func(id, typ string) string {
		code, _ := s.devices.NewAdminCode()
		token, _, err := s.devices.ClaimCode(code.Code, id, id, typ)
		if err != nil {
			t.Fatal(err)
		}
		return token
	}
	tv, phone = pair("tv-1", "TV"), pair("phone-1", "PHONE")
	return s, s.Handler(), tv, phone
}

func TestAuraConnectHelloSnapshotAndStream(t *testing.T) {
	_, h, tv, phone := connectServer(t)

	// Unauthenticated requests are rejected
	if w := send(h, "GET", "/api/auraconnect/hello", "192.168.1.20:5000", "192.168.1.2:8989", ""); w.Code != http.StatusUnauthorized {
		t.Fatalf("expected 401 without token, got %d", w.Code)
	}

	// Paired device hello returns protocol 1.0 + capabilities
	w := send(h, "GET", "/api/auraconnect/hello", "192.168.1.20:5000", "192.168.1.2:8989", "", "Authorization", "Bearer "+phone)
	if w.Code != http.StatusOK {
		t.Fatalf("hello failed: %d %s", w.Code, w.Body.String())
	}
	if !strings.Contains(w.Body.String(), `"AuraConnect/1.0"`) {
		t.Fatalf("unexpected hello body: %s", w.Body.String())
	}

	// Live SSE stream + snapshot push + module dispatch
	srv := httptest.NewServer(h)
	defer srv.Close()

	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	req, _ := http.NewRequestWithContext(ctx, "GET", srv.URL+"/api/auraconnect/stream?deviceId=tv-1", nil)
	req.Header.Set("Authorization", "Bearer "+tv)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()

	events := make(chan auraconnect.Envelope, 4)
	go func() {
		sc := bufio.NewScanner(resp.Body)
		for sc.Scan() {
			line := sc.Text()
			if strings.HasPrefix(line, "data: ") {
				var env auraconnect.Envelope
				if json.Unmarshal([]byte(strings.TrimPrefix(line, "data: ")), &env) == nil {
					events <- env
				}
			}
		}
	}()

	time.Sleep(50 * time.Millisecond)

	// Phone pushes AuraAmp snapshot -> TV receives sync.snapshotUpdated
	snapBody := `{"schemaVersion":1,"sourceApp":"no.aura.amp","sourceDeviceId":"phone-1","core":{"activeProfileId":"p_admin","profiles":[{"id":"p_admin","name":"Hovedprofil","role":"ADMIN","updatedAt":1000,"credentials":{"deezerArl":"arl-123","updatedAt":1000}}]},"modules":{"amp":{"preferredAudioQuality":"FLAC"}}}`
	postReq, _ := http.NewRequest("POST", srv.URL+"/api/auraconnect/snapshot", strings.NewReader(snapBody))
	postReq.Header.Set("Authorization", "Bearer "+phone)
	postReq.Header.Set("Content-Type", "application/json")
	postResp, err := http.DefaultClient.Do(postReq)
	if err != nil {
		t.Fatal(err)
	}
	postResp.Body.Close()
	if postResp.StatusCode != http.StatusOK {
		t.Fatalf("push snapshot: HTTP %d", postResp.StatusCode)
	}

	select {
	case ev := <-events:
		if ev.Module != "sync" || ev.Action != "snapshotUpdated" {
			t.Fatalf("unexpected event: %#v", ev)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for snapshotUpdated event")
	}

	// Phone dispatches play.cast to tv-1
	castReq, _ := http.NewRequest("POST", srv.URL+"/api/auraconnect/dispatch", strings.NewReader(`{"senderId":"phone-1","targetId":"tv-1","module":"play","action":"cast","payload":{"title":"Starboy"}}`))
	castReq.Header.Set("Authorization", "Bearer "+phone)
	castReq.Header.Set("Content-Type", "application/json")
	castResp, err := http.DefaultClient.Do(castReq)
	if err != nil {
		t.Fatal(err)
	}
	castResp.Body.Close()
	if castResp.StatusCode != http.StatusAccepted {
		t.Fatalf("dispatch cast: HTTP %d", castResp.StatusCode)
	}

	select {
	case ev := <-events:
		if ev.Module != "play" || ev.Action != "cast" {
			t.Fatalf("unexpected cast event: %#v", ev)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for play.cast event")
	}
}
