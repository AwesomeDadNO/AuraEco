package core

import (
	"context"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/database"
)

func testLog(t *testing.T) *Log {
	t.Helper()
	db, err := database.Open(filepath.Join(t.TempDir(), "auracore.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { db.Close() })
	l, err := NewLog(db.SQL(), 0)
	if err != nil {
		t.Fatal(err)
	}
	return l
}

func TestEventLogStoresQueriesAndStreams(t *testing.T) {
	l := testLog(t)
	ctx := context.Background()
	live, cancel := l.Subscribe()
	defer cancel()

	if _, err := l.Emit(Event{Source: "hue", Kind: "Home Changed"}); err == nil {
		t.Fatal("a kind that is not area.what must be refused")
	}
	if _, err := l.Emit(Event{Kind: "home.changed"}); err == nil {
		t.Fatal("an event without a source must be refused")
	}
	first, err := l.Emit(Event{Source: "hue", Kind: "home.changed", Subject: "hue:light:1", Room: "Stue",
		Data: map[string]any{"on": true}})
	if err != nil {
		t.Fatal(err)
	}
	if got := <-live; got.ID != first.ID || got.Subject != "hue:light:1" {
		t.Fatalf("live event: %+v", got)
	}
	_, _ = l.Emit(Event{Source: "media", Kind: "media.play", Subject: "tv-1", Profile: "p_anna"})
	_, _ = l.Emit(Event{Source: "hue", Kind: "home.changed", Subject: "hue:light:2"})

	newest, _ := l.Query(ctx, Filter{Limit: 2})
	if len(newest) != 2 || newest[0].Subject != "hue:light:2" {
		t.Fatalf("newest first: %+v", newest)
	}
	home, _ := l.Query(ctx, Filter{Kinds: []string{"home."}})
	if len(home) != 2 {
		t.Fatalf("home.* events: %d", len(home))
	}
	after, _ := l.Query(ctx, Filter{AfterID: first.ID})
	if len(after) != 2 || after[0].Kind != "media.play" || after[0].Profile != "p_anna" {
		t.Fatalf("catching up after an id: %+v", after)
	}
	one, _ := l.Query(ctx, Filter{Subject: "hue:light:1"})
	if len(one) != 1 || one[0].Data["on"] != true || one[0].Room != "Stue" {
		t.Fatalf("by subject, with data: %+v", one)
	}
	if err := l.Clear(); err != nil {
		t.Fatal(err)
	}
	if n, _ := l.Count(); n != 0 {
		t.Fatalf("after clear: %d", n)
	}
}

func TestEventLogForgetsOldEvents(t *testing.T) {
	l := testLog(t)
	now := time.Date(2026, 12, 2, 12, 0, 0, 0, time.UTC)
	l.now = func() time.Time { return now }
	_, _ = l.Emit(Event{Source: "home", Kind: "home.changed", At: now.AddDate(-2, 0, 0)})
	_, _ = l.Emit(Event{Source: "home", Kind: "home.changed", At: now.Add(-time.Hour)})
	if err := l.Prune(); err != nil {
		t.Fatal(err)
	}
	if n, _ := l.Count(); n != 1 {
		t.Fatalf("events after pruning: %d, want 1", n)
	}
}

type upper struct{}

func (upper) Seal(plain []byte, purpose string) string {
	return "aura1:" + purpose + ":" + string(plain)
}
func (upper) Open(sealed, purpose string) ([]byte, error) {
	return []byte(strings.TrimPrefix(sealed, "aura1:"+purpose+":")), nil
}

func TestEventLogEncryptsDetails(t *testing.T) {
	l := testLog(t)
	ctx := context.Background()
	_, _ = l.Emit(Event{Source: "hue", Kind: "home.changed", Subject: "old", Data: map[string]any{"on": true}})
	if err := l.Encrypt(upper{}); err != nil {
		t.Fatal(err)
	}
	_, _ = l.Emit(Event{Source: "hue", Kind: "home.changed", Subject: "new", Data: map[string]any{"on": false}})
	var plain int
	if err := l.db.QueryRow(`SELECT COUNT(*) FROM events WHERE data NOT LIKE 'aura1:event:%'`).Scan(&plain); err != nil || plain != 0 {
		t.Fatalf("details stored in the clear: %d %v", plain, err)
	}
	list, _ := l.Query(ctx, Filter{Kinds: []string{"home."}})
	if len(list) != 2 || list[0].Data["on"] != false || list[1].Data["on"] != true {
		t.Fatalf("read back: %+v", list)
	}
}
