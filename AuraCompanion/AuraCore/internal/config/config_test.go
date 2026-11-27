package config

import (
	"path/filepath"
	"testing"
)

func TestConfigStore(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "config.json")

	s, err := Open(path)
	if err != nil {
		t.Fatalf("Open failed: %v", err)
	}

	cfg := s.Get()
	if !cfg.AIOStreams.Enabled {
		t.Error("expected AIOStreams enabled by default")
	}

	_, err = s.Update(func(c *Config) error {
		c.ServerName = "AuraCore Test"
		c.SetupComplete = true
		return nil
	})
	if err != nil {
		t.Fatalf("Update failed: %v", err)
	}

	s2, err := Open(path)
	if err != nil {
		t.Fatalf("Re-open failed: %v", err)
	}

	cfg2 := s2.Get()
	if cfg2.ServerName != "AuraCore Test" || !cfg2.SetupComplete {
		t.Errorf("config persistence mismatch: got %+v", cfg2)
	}
}
