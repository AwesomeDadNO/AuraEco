package aurasync

import (
	"context"
	"net/http/httptest"
	"path/filepath"
	"testing"
)

// A phone's data synced as "default" before this version ends up in the main profile, the newer copy winning.
func TestMergeIntoMainProfile(t *testing.T) {
	path := filepath.Join(t.TempDir(), "sync.db")
	st, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	ctx := context.Background()
	exec := func(q string, args ...any) {
		t.Helper()
		if _, err := st.db.ExecContext(ctx, q, args...); err != nil {
			t.Fatal(err)
		}
	}
	like := "INSERT INTO sync_likes(profile_id,entity_type,entity_id,title,updated_at_ms) VALUES (?,?,?,?,?)"
	exec(like, "default", "track", "t1", "phone only", 10)
	exec(like, "default", "track", "t2", "phone newer", 30)
	exec(like, MainProfile, "track", "t2", "tv older", 20)
	exec(like, "default", "artist", "a1", "phone older", 5)
	exec(like, MainProfile, "artist", "a1", "tv newer", 50)
	exec("INSERT INTO sync_events(profile_id,event_id,device_id,entity,entity_id,action,updated_at_ms,payload_json) VALUES (?,?,?,?,?,?,?,?)",
		"default", "e1", "phone", "liked-track", "t1", "set", 10, "{}")
	st.Close()

	s, err := New(path, func() Config { return Config{Enabled: true} }, func(string) (DeviceScope, bool) { return DeviceScope{ID: "phone", Profiles: []string{"default"}}, true })
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	titles := map[string]string{}
	rows, err := s.store.db.QueryContext(ctx, "SELECT profile_id, entity_id, title FROM sync_likes")
	if err != nil {
		t.Fatal(err)
	}
	for rows.Next() {
		var p, id, title string
		_ = rows.Scan(&p, &id, &title)
		if p != MainProfile {
			t.Fatalf("a like left in %q", p)
		}
		titles[id] = title
	}
	rows.Close()
	if titles["t1"] != "phone only" || titles["t2"] != "phone newer" || titles["a1"] != "tv newer" {
		t.Fatalf("merged likes: %v", titles)
	}
	var events int
	_ = s.store.db.QueryRowContext(ctx, "SELECT COUNT(*) FROM sync_events WHERE profile_id=?", MainProfile).Scan(&events)
	if events != 1 {
		t.Fatalf("events moved: %d", events)
	}

	// From now on a phone that names no profile syncs straight into the main profile.
	r := httptest.NewRequest("GET", "/api/v1/sync/state", nil)
	r.Header.Set("Authorization", "Bearer phone-token")
	if p, ok := s.ProfileOf(r); !ok || p != MainProfile {
		t.Fatalf("phone profile: %q %v", p, ok)
	}
	r.Header.Set("X-Profile-ID", "default")
	if p, _ := s.ProfileOf(r); p != MainProfile {
		t.Fatalf("named default: %q", p)
	}
	r.Header.Set("X-Profile-ID", "p_kid")
	if _, ok := s.ProfileOf(r); ok {
		t.Fatal("device was granted another profile")
	}
}
