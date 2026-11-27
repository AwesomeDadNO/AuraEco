package config

import (
	"errors"
	"os"
	"path/filepath"
	"testing"
)

func TestDefaultsAndRoundTrip(t *testing.T) {
	path := filepath.Join(t.TempDir(), "a", "config.json")
	s, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	if c := s.Get(); !c.Metadata.MusicBrainz || !c.Metadata.CoverArt {
		t.Fatalf("defaults: %+v", c.Metadata)
	}
	_, err = s.Update(func(c *Config) error {
		c.Admin = &Admin{Username: "admin"}
		c.Debrid = map[string]DebridAccount{"torbox": {Token: "t"}}
		c.Metadata.CoverArt = false
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	info, _ := os.Stat(path)
	if info.Mode().Perm() != 0o600 {
		t.Fatalf("perm = %v", info.Mode().Perm())
	}
	s2, _ := Open(path)
	c := s2.Get()
	if c.Admin.Username != "admin" || c.Debrid["torbox"].Token != "t" || c.Metadata.CoverArt || !c.Metadata.MusicBrainz {
		t.Fatalf("reloaded %+v", c)
	}
}

func TestGetReturnsIndependentCopy(t *testing.T) {
	s, _ := Open(filepath.Join(t.TempDir(), "c.json"))
	s.Update(func(c *Config) error {
		c.Debrid = map[string]DebridAccount{"x": {Token: "1"}}
		return nil
	})
	c := s.Get()
	c.Debrid["x"] = DebridAccount{Token: "changed"}
	if s.Get().Debrid["x"].Token != "1" {
		t.Fatal("Get leaked internal map")
	}
}

func TestUpdateErrorSavesNothing(t *testing.T) {
	path := filepath.Join(t.TempDir(), "c.json")
	s, _ := Open(path)
	_, err := s.Update(func(c *Config) error {
		c.MusicDir = "/x"
		return errors.New("no")
	})
	if err == nil || s.Get().MusicDir != "" {
		t.Fatal("failed update was applied")
	}
	if _, err := os.Stat(path); !os.IsNotExist(err) {
		t.Fatal("file written on failed update")
	}
}

func TestMigratesLegacyTorboxKey(t *testing.T) {
	path := filepath.Join(t.TempDir(), "c.json")
	os.WriteFile(path, []byte(`{"torbox_api_key":"old","torbox_enabled":true,"music_dir":"/m"}`), 0o600)
	s, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	c := s.Get()
	if a := c.Debrid["torbox"]; a.Token != "old" || !a.Enabled {
		t.Fatalf("not migrated: %+v", c.Debrid)
	}
	if c.LegacyTorboxKey != "" || !c.Metadata.MusicBrainz || c.MusicDir != "/m" {
		t.Fatalf("got %+v", c)
	}
}
