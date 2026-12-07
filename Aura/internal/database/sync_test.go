package database

import (
	"context"
	"path/filepath"
	"testing"
	"time"
)

func TestDatabaseSyncEngine(t *testing.T) {
	dir := t.TempDir()
	dbPath := filepath.Join(dir, "auracore.db")

	db, err := Open(dbPath)
	if err != nil {
		t.Fatalf("Open database failed: %v", err)
	}
	defer db.Close()

	ctx := context.Background()
	p1 := MediaProgress{
		MediaID:    "tmdb:movie:550",
		Status:     "WATCHING",
		PositionMS: 120000,
		DurationMS: 7200000,
		UpdatedAt:  time.Now().UnixMilli(),
	}

	if err := db.SaveProgress(ctx, "device-phone", p1); err != nil {
		t.Fatalf("SaveProgress failed: %v", err)
	}

	got, err := db.GetProgress(ctx, "tmdb:movie:550")
	if err != nil {
		t.Fatalf("GetProgress failed: %v", err)
	}
	if got.Status != "WATCHING" || got.PositionMS != 120000 {
		t.Errorf("progress mismatch: got %+v", got)
	}

	events, err := db.GetEventsSince(ctx, 0)
	if err != nil {
		t.Fatalf("GetEventsSince failed: %v", err)
	}
	if len(events) != 1 {
		t.Fatalf("expected 1 sync event, got %d", len(events))
	}
	if events[0].Entity != "progress" || events[0].DeviceID != "device-phone" {
		t.Errorf("event mismatch: got %+v", events[0])
	}
}
