package auraconnect

import (
	"encoding/json"
	"path/filepath"
	"testing"
)

func TestProfileEventsPersistAndRemainIsolated(t *testing.T) {
	path := filepath.Join(t.TempDir(), "connect.db")
	s, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	apply := func(action, payload string) {
		t.Helper()
		e := Envelope{Module: "media", Action: action, Payload: json.RawMessage(payload)}
		if err := s.ApplyProfileEvent(e); err != nil {
			t.Fatal(err)
		}
	}
	apply("watchlist", `{"profileId":"p_child","mediaId":"tmdb:movie:42","mediaType":"movie","saved":true}`)
	apply("progress", `{"profileId":"p_child","mediaId":"tmdb:tv:7","mediaType":"tv","season":1,"episode":2,"positionMs":12000,"durationMs":60000}`)
	if err := s.Close(); err != nil {
		t.Fatal(err)
	}
	s, err = Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	state, err := s.ProfileState("p_child")
	if err != nil {
		t.Fatal(err)
	}
	if len(state.Watchlist) != 1 || len(state.ContinueWatching) != 1 {
		t.Fatalf("missing persisted events: %+v", state)
	}
	other, _ := s.ProfileState("p_admin")
	if len(other.Watchlist) != 0 {
		t.Fatal("profile leak")
	}
	apply("watchlist", `{"profileId":"p_child","mediaId":"tmdb:movie:42","mediaType":"movie","saved":false}`)
	state, _ = s.ProfileState("p_child")
	if len(state.Watchlist) != 0 {
		t.Fatal("removal not saved")
	}
}

func TestSnapshotUploadCannotOverwriteProfileProjection(t *testing.T) {
	s, err := Open(filepath.Join(t.TempDir(), "connect.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	e := Envelope{Module: "sync", Action: "like", Payload: json.RawMessage(`{"profileId":"main","entityType":"media","entityId":"tmdb:tv:7","liked":true}`)}
	if err = s.ApplyProfileEvent(e); err != nil {
		t.Fatal(err)
	}
	_, err = s.MergeAndSave(AuraSnapshot{Modules: map[string]json.RawMessage{"profile_state_p_admin": json.RawMessage(`{"likes":{"media":[]}}`)}})
	if err != nil {
		t.Fatal(err)
	}
	state, err := s.ProfileState("default")
	if err != nil {
		t.Fatal(err)
	}
	if len(state.Likes["media"]) != 1 {
		t.Fatal("snapshot upload overwrote server projection")
	}
	e.Payload = json.RawMessage(`{"profileId":"p_admin","entityType":"media","entityId":"tmdb:tv:7","liked":false}`)
	if err = s.ApplyProfileEvent(e); err != nil {
		t.Fatal(err)
	}
	state, _ = s.ProfileState("main")
	if len(state.Likes["media"]) != 0 {
		t.Fatal("like removal not persisted")
	}
}
