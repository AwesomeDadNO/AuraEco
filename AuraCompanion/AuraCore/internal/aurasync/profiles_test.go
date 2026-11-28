package aurasync

import (
	"context"
	"errors"
	"path/filepath"
	"testing"
)

func TestProfileArchiveDeletionAndAuthoritativeMerge(t *testing.T) {
	ctx := context.Background()
	s, err := New(filepath.Join(t.TempDir(), "sync.db"), func() Config { return Config{} }, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	insert := func(profile, entity, key string, payload map[string]any) {
		t.Helper()
		added, err := s.store.Insert(ctx, profile, Event{EventID: entity + key, Entity: entity,
			EntityID: key, Action: "upsert", UpdatedAt: 1, Payload: payload})
		if !added || err != nil {
			t.Fatalf("insert %s: %v", key, err)
		}
	}

	insert("p_admin", "watchlist", "tmdb:movie:1", map[string]any{"value": true})
	insert("p_admin", "profile-pref", sharedSettingsKey, map[string]any{"value": "settings"})
	insert("tv_profile", "watchlist", "tmdb:movie:2", map[string]any{"value": true})
	insert("tv_profile", "profile-pref", ProfileArchiveKey, map[string]any{
		"key": ProfileArchiveKey, "value": `{"profile_id":"tv_profile","backup_device":"TV"}`,
	})
	if err := s.RetireProfile(ctx, "tv_profile", "p_admin", "p_admin"); err != nil {
		t.Fatal(err)
	}
	aliases, err := s.ProfileAliases(ctx)
	if err != nil || aliases["tv_profile"] != "p_admin" {
		t.Fatalf("aliases: %v %v", aliases, err)
	}
	state, err := s.store.GetProfileState(ctx, "p_admin")
	if err != nil {
		t.Fatal(err)
	}
	if len(state.Watchlist) != 1 || state.Watchlist[0].MediaID != "tmdb:movie:2" {
		t.Fatalf("winning watchlist was not preserved: %+v", state.Watchlist)
	}
	if state.Preferences[sharedSettingsKey] != "settings" || state.Preferences[ProfileArchiveKey] != `{"backup_device":"TV","profile_id":"p_admin"}` {
		t.Fatalf("unexpected settings and backup: %+v", state.Preferences)
	}
	if _, err := s.store.Insert(ctx, "tv_profile", Event{EventID: "stale"}); !errors.Is(err, ErrProfileConflict) {
		t.Fatalf("accepted a retired profile write: %v", err)
	}
	if err := s.DeleteProfileArchive(ctx, "p_admin"); err != nil {
		t.Fatal(err)
	}
	state, err = s.store.GetProfileState(ctx, "p_admin")
	if err != nil || state.Preferences[ProfileArchiveKey] != "" || len(state.Watchlist) != 1 || state.Preferences[sharedSettingsKey] != "settings" {
		t.Fatalf("backup deletion affected live data: %+v %v", state, err)
	}
}
