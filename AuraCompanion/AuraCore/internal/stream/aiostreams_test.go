package stream

import (
	"context"
	"path/filepath"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/database"
)

func TestAIOStreamsEngine(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "config.json")
	store, _ := config.Open(path)
	db, _ := database.Open(filepath.Join(dir, "auracore.db"))
	defer db.Close()

	_ = db.SaveAIOConfig(context.Background(), database.AIOConfigDB{
		Enabled: true,
	})

	_, _ = store.Update(func(c *config.Config) error {
		c.Debrid = map[string]config.DebridAccount{
			"torbox": {Enabled: true, Token: "test-token"},
		}
		c.Devices = map[string]config.Device{
			"tv-1": {ID: "tv-1", Name: "Living Room TV", CanStream: true},
		}
		return nil
	})

	engine := NewEngine(store, db)
	streams, err := engine.ResolveStreams(context.Background(), "tmdb:movie:550")
	if err != nil {
		t.Fatalf("ResolveStreams error: %v", err)
	}
	if len(streams) != 1 || streams[0].ProviderID != "torbox" {
		t.Errorf("expected 1 torbox stream, got %+v", streams)
	}

	profile, err := engine.GetDeviceSyncProfile(context.Background(), "tv-1")
	if err != nil {
		t.Fatalf("GetDeviceSyncProfile error: %v", err)
	}
	if profile["device_id"] != "tv-1" {
		t.Errorf("profile mismatch: %+v", profile)
	}
}
