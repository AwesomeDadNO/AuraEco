package aurasync

import (
	"context"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestAuraSyncFullProfileWorkflow(t *testing.T) {
	tmpDir := t.TempDir()
	dbPath := filepath.Join(tmpDir, "aurasync_test.db")

	svc, err := New(dbPath, func() Config {
		return Config{
			Enabled: true,
			Tokens: map[string]string{
				"test_token_123": "p_user1",
			},
		}
	}, func(token string) (DeviceScope, bool) {
		if token == "device_token_abc" {
			return DeviceScope{ID: "test-device", Profiles: []string{"p_user1"}}, true
		}
		return DeviceScope{}, false
	})
	if err != nil {
		t.Fatalf("Failed to init service: %v", err)
	}
	defer svc.Close()

	ctx := context.Background()

	// 1. Test Watchlist insert and query
	now := time.Now().UnixMilli()
	wlEvent := Event{
		EventID:   "ev_wl_1",
		DeviceID:  "tv_1",
		Entity:    "watchlist",
		EntityID:  "tmdb:movie:550",
		Action:    "set",
		UpdatedAt: now,
		Payload: map[string]any{
			"value":      true,
			"title":      "Fight Club",
			"poster_url": "https://image.tmdb.org/t/p/w500/bptfVGEQuv6vDTIMVCHjJ9Dz8PX.jpg",
			"year":       1999,
		},
	}
	added, err := svc.store.Insert(ctx, "p_user1", wlEvent)
	if err != nil || !added {
		t.Fatalf("Insert watchlist failed: added=%v, err=%v", added, err)
	}

	wl, err := svc.store.GetWatchlist(ctx, "p_user1")
	if err != nil || len(wl) != 1 {
		t.Fatalf("Expected 1 watchlist item, got %d, err=%v", len(wl), err)
	}
	if wl[0].Title != "Fight Club" || wl[0].Year != 1999 {
		t.Errorf("Unexpected watchlist item: %+v", wl[0])
	}

	// 2. Test Progress / Continue Watching
	progEvent := Event{
		EventID:   "ev_prog_1",
		DeviceID:  "tv_1",
		Entity:    "media-progress",
		EntityID:  "tmdb:tv:1399:s1e1",
		Action:    "upsert",
		UpdatedAt: now + 10,
		Payload: map[string]any{
			"title":       "Game of Thrones",
			"subtitle":    "S1 E1 · Winter Is Coming",
			"position_ms": int64(1800000), // 30 mins
			"duration_ms": int64(3600000), // 60 mins
			"season":      1,
			"episode":     1,
			"status":      "WATCHING",
		},
	}
	added, err = svc.store.Insert(ctx, "p_user1", progEvent)
	if err != nil || !added {
		t.Fatalf("Insert progress failed: added=%v, err=%v", added, err)
	}

	cw, err := svc.store.GetContinueWatching(ctx, "p_user1", 10)
	if err != nil || len(cw) != 1 {
		t.Fatalf("Expected 1 continue watching item, got %d, err=%v", len(cw), err)
	}
	if cw[0].ProgressPct < 49.9 || cw[0].ProgressPct > 50.1 {
		t.Errorf("Expected 50%% progress, got %f", cw[0].ProgressPct)
	}

	// 3. Test Music Likes
	trackEvent := Event{
		EventID:   "ev_track_1",
		DeviceID:  "phone_1",
		Entity:    "liked-track",
		EntityID:  "amc:track:12345",
		Action:    "upsert",
		UpdatedAt: now + 20,
		Payload: map[string]any{
			"title":       "Look to Windward",
			"artist":      "Sleep Token",
			"album":       "Take Me Back To Eden",
			"cover":       "https://cover.art/1.jpg",
			"duration_ms": int64(240000),
		},
	}
	added, err = svc.store.Insert(ctx, "p_user1", trackEvent)
	if err != nil || !added {
		t.Fatalf("Insert liked track failed: added=%v, err=%v", added, err)
	}

	likes, err := svc.store.GetLikes(ctx, "p_user1", "track")
	if err != nil || len(likes) != 1 {
		t.Fatalf("Expected 1 liked track, got %d, err=%v", len(likes), err)
	}
	if likes[0].Title != "Look to Windward" || likes[0].Subtitle != "Sleep Token" {
		t.Errorf("Unexpected track like: %+v", likes[0])
	}

	// 4. Test Playlists & Playlist Items
	plEvent := Event{
		EventID:   "ev_pl_1",
		DeviceID:  "phone_1",
		Entity:    "playlist",
		EntityID:  "pl_metal_favs",
		Action:    "upsert",
		UpdatedAt: now + 30,
		Payload: map[string]any{
			"name":        "Metal Favoritter",
			"description": "Mine beste sanger",
			"kind":        "music",
			"color":       "#ec4899",
		},
	}
	added, err = svc.store.Insert(ctx, "p_user1", plEvent)
	if err != nil || !added {
		t.Fatalf("Insert playlist failed: added=%v, err=%v", added, err)
	}

	itemEvent := Event{
		EventID:   "ev_pl_item_1",
		DeviceID:  "phone_1",
		Entity:    "playlist-item",
		EntityID:  "pl_metal_favs:item:song_1",
		Action:    "upsert",
		UpdatedAt: now + 35,
		Payload: map[string]any{
			"media_id":    "amc:track:12345",
			"title":       "Look to Windward",
			"subtitle":    "Sleep Token",
			"duration_ms": int64(240000),
			"order":       1,
		},
	}
	added, err = svc.store.Insert(ctx, "p_user1", itemEvent)
	if err != nil || !added {
		t.Fatalf("Insert playlist item failed: added=%v, err=%v", added, err)
	}

	pls, err := svc.store.GetPlaylists(ctx, "p_user1")
	if err != nil || len(pls) != 1 {
		t.Fatalf("Expected 1 playlist, got %d, err=%v", len(pls), err)
	}
	if pls[0].ItemCount != 1 || pls[0].Name != "Metal Favoritter" {
		t.Errorf("Unexpected playlist details: %+v", pls[0])
	}

	// 5. Test Full Profile State Snapshot
	state, err := svc.store.GetProfileState(ctx, "p_user1")
	if err != nil {
		t.Fatalf("Failed to get profile state: %v", err)
	}
	if len(state.Watchlist) != 1 || len(state.ContinueWatching) != 1 || len(state.Likes.Tracks) != 1 || len(state.Playlists) != 1 {
		t.Errorf("Unexpected state counts: wl=%d cw=%d likes=%d pls=%d",
			len(state.Watchlist), len(state.ContinueWatching), len(state.Likes.Tracks), len(state.Playlists))
	}

	// 6. Test HTTP Endpoints via mux
	mux := http.NewServeMux()
	svc.RegisterRoutes(mux)

	// GET /api/v1/sync/state with Bearer token
	req := httptest.NewRequest("GET", "/api/v1/sync/state", nil)
	req.Header.Set("Authorization", "Bearer device_token_abc")
	w := httptest.NewRecorder()
	mux.ServeHTTP(w, req)

	if w.Code != http.StatusOK {
		t.Fatalf("GET /api/v1/sync/state returned status %d: %s", w.Code, w.Body.String())
	}
	if !strings.Contains(w.Body.String(), "Fight Club") || !strings.Contains(w.Body.String(), "Sleep Token") {
		t.Errorf("Response missing expected content: %s", w.Body.String())
	}
}
