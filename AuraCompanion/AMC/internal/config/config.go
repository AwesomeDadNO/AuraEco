// Package config stores AMC's settings in a JSON file.
package config

import (
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"maps"
	"os"
	"path/filepath"
	"sync"
	"time"
)

// Config is everything AMC remembers between runs.
type Config struct {
	ServerID    string                   `json:"server_id,omitempty"`   // stable id shown to Aura apps
	ServerName  string                   `json:"server_name,omitempty"` // shown when apps discover AMC
	URLSecret   string                   `json:"url_secret,omitempty"`  // signs stream/cover URLs
	Devices     map[string]Device        `json:"devices,omitempty"`     // paired Aura apps, by device id
	Admin       *Admin                   `json:"admin,omitempty"`
	Debrid      map[string]DebridAccount `json:"debrid,omitempty"`
	Metadata    Metadata                 `json:"metadata"`
	Indexer     Indexer                  `json:"indexer"`
	MusicDir    string                   `json:"music_dir"`    // where the existing library lives
	DownloadDir string                   `json:"download_dir"` // where new music is saved

	// Fields from the first version, migrated into Debrid["torbox"] on load.
	LegacyTorboxKey     string `json:"torbox_api_key,omitempty"`
	LegacyTorboxEnabled bool   `json:"torbox_enabled,omitempty"`
}

// Device is an Aura app (AuraAmp, AuraOS, ...) paired with AMC.
type Device struct {
	ID        string    `json:"id"`
	Name      string    `json:"name"`
	Type      string    `json:"type"`       // AuraConnect device type: PHONE, TABLET, TV, DESKTOP, AMP
	TokenHash string    `json:"token_hash"` // SHA-256 of the device's token; the token itself is never stored
	CanInvite bool      `json:"can_invite"` // may create pairing codes for other devices
	PairedAt  time.Time `json:"paired_at"`
	PairedVia string    `json:"paired_via"` // "admin" or the id of the device whose code was used
	// NoDownloads stops the device from asking AMC to download music.
	// Downloads are allowed by default.
	NoDownloads bool `json:"no_downloads,omitempty"`
}

// Admin is the single user allowed to manage AMC.
type Admin struct {
	Username     string `json:"username"`
	PasswordHash string `json:"password_hash"` // base64 PBKDF2-SHA256
	Salt         string `json:"salt"`          // base64
	Iterations   int    `json:"iterations"`
}

// DebridAccount is a linked debrid service (Torbox, Real-Debrid, ...).
type DebridAccount struct {
	Enabled      bool      `json:"enabled"`
	Token        string    `json:"token"`
	RefreshToken string    `json:"refresh_token,omitempty"`
	ClientID     string    `json:"client_id,omitempty"`
	ClientSecret string    `json:"client_secret,omitempty"`
	ExpiresAt    time.Time `json:"expires_at,omitzero"`
	Account      string    `json:"account,omitempty"` // username/email shown in the GUI
	PremiumUntil time.Time `json:"premium_until,omitzero"`
	ConnectedAt  time.Time `json:"connected_at,omitzero"`
}

// Metadata controls where album/artist information comes from.
type Metadata struct {
	MusicBrainz bool   `json:"musicbrainz"`
	CoverArt    bool   `json:"cover_art"`
	Contact     string `json:"contact,omitempty"` // added to the MusicBrainz User-Agent
}

// Indexer controls where AMC searches for music to download: the built-in
// Knaben search (on unless switched off) and, optionally, Prowlarr.
type Indexer struct {
	NoKnaben bool   `json:"no_knaben,omitempty"` // switch off the built-in Knaben search
	Enabled  bool   `json:"enabled"`             // use Prowlarr
	URL      string `json:"url,omitempty"`       // e.g. http://localhost:9696
	APIKey   string `json:"api_key,omitempty"`   // Prowlarr: Settings > General > API Key
}

// Clone returns a copy that shares no maps or pointers with c.
func (c Config) Clone() Config {
	c.Debrid = maps.Clone(c.Debrid)
	c.Devices = maps.Clone(c.Devices)
	if c.Admin != nil {
		a := *c.Admin
		c.Admin = &a
	}
	return c
}

// Store reads and writes a Config file. Safe for concurrent use.
type Store struct {
	path string
	mu   sync.RWMutex
	cfg  Config
}

// DefaultPath is <user config dir>/amc/config.json.
func DefaultPath() (string, error) {
	dir, err := os.UserConfigDir()
	if err != nil {
		return "", err
	}
	return filepath.Join(dir, "amc", "config.json"), nil
}

// Open loads the file at path. A missing file gives the default config.
func Open(path string) (*Store, error) {
	s := &Store{path: path, cfg: Config{Metadata: Metadata{MusicBrainz: true, CoverArt: true}}}
	b, err := os.ReadFile(path)
	switch {
	case errors.Is(err, fs.ErrNotExist):
		return s, nil
	case err != nil:
		return nil, err
	}

	var probe map[string]json.RawMessage
	if err := json.Unmarshal(b, &probe); err != nil {
		return nil, fmt.Errorf("config: %s is not valid JSON: %w", path, err)
	}
	var cfg Config
	if err := json.Unmarshal(b, &cfg); err != nil {
		return nil, fmt.Errorf("config: %s: %w", path, err)
	}
	if _, ok := probe["metadata"]; !ok {
		cfg.Metadata = s.cfg.Metadata
	}
	if cfg.LegacyTorboxKey != "" {
		if _, ok := cfg.Debrid["torbox"]; !ok {
			if cfg.Debrid == nil {
				cfg.Debrid = map[string]DebridAccount{}
			}
			cfg.Debrid["torbox"] = DebridAccount{Enabled: cfg.LegacyTorboxEnabled, Token: cfg.LegacyTorboxKey}
		}
		cfg.LegacyTorboxKey, cfg.LegacyTorboxEnabled = "", false
	}
	s.cfg = cfg
	return s, nil
}

func (s *Store) Path() string { return s.path }

// Get returns a copy of the current config.
func (s *Store) Get() Config {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.cfg.Clone()
}

// Update applies fn to a copy of the config and saves the result. If fn
// returns an error nothing is saved.
func (s *Store) Update(fn func(*Config) error) (Config, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	next := s.cfg.Clone()
	if err := fn(&next); err != nil {
		return s.cfg.Clone(), err
	}
	if err := s.write(next); err != nil {
		return s.cfg.Clone(), err
	}
	s.cfg = next
	return next.Clone(), nil
}

// write saves cfg atomically. The file holds passwords and tokens, so it is
// only readable by the owner.
func (s *Store) write(cfg Config) error {
	b, err := json.MarshalIndent(cfg, "", "  ")
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(s.path), 0o700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(filepath.Dir(s.path), ".config-*.json")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	if err := tmp.Chmod(0o600); err != nil {
		tmp.Close()
		return err
	}
	if _, err := tmp.Write(append(b, '\n')); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmp.Name(), s.path)
}
