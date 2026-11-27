// Package config manages persistent configuration for AuraCore.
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

// Config represents the complete persistent settings for AuraCore.
type Config struct {
	ServerID      string                   `json:"server_id,omitempty"`
	ServerName    string                   `json:"server_name,omitempty"`
	URLSecret     string                   `json:"url_secret,omitempty"`
	SetupComplete bool                     `json:"setup_complete"`
	Admin         *Admin                   `json:"admin,omitempty"`
	Devices       map[string]Device        `json:"devices,omitempty"`
	Debrid        map[string]DebridAccount `json:"debrid,omitempty"`
	Tailscale     Tailscale                `json:"tailscale"`
	AIOStreams    AIOStreams               `json:"aiostreams"`
	SmartHome     SmartHome                `json:"smarthome"`
	MusicDir      string                   `json:"music_dir"`
	MediaDir      string                   `json:"media_dir"`
	DownloadDir   string                   `json:"download_dir"`
	AMC           AMCConfig                `json:"amc"`
	AuraSync      AuraSyncConfig           `json:"aurasync"`
}

// AMCConfig controls the embedded AuraMusic Companion module.
type AMCConfig struct {
	Enabled     bool           `json:"enabled"`
	MusicDir    string         `json:"music_dir,omitempty"`
	DownloadDir string         `json:"download_dir,omitempty"`
	Metadata    MetadataConfig `json:"metadata"`
	Indexer     IndexerConfig  `json:"indexer"`
}

// MetadataConfig controls music metadata sources (MusicBrainz, Cover Art Archive).
type MetadataConfig struct {
	MusicBrainz bool   `json:"musicbrainz"`
	CoverArt    bool   `json:"cover_art"`
	Contact     string `json:"contact,omitempty"`
}

// IndexerConfig controls music indexers (Knaben torrents, Prowlarr).
type IndexerConfig struct {
	NoKnaben bool   `json:"no_knaben,omitempty"`
	Enabled  bool   `json:"enabled"`
	URL      string `json:"url,omitempty"`
	APIKey   string `json:"api_key,omitempty"`
}

// AuraSyncConfig controls the embedded AuraSync state event journal module.
type AuraSyncConfig struct {
	Enabled bool              `json:"enabled"`
	DBPath  string            `json:"db_path,omitempty"`
	Tokens  map[string]string `json:"tokens,omitempty"` // bearer token -> profile_id
}

// Device represents a paired client device (AuraAmp, AuraOS, AuraBox, AuraRemote).
type Device struct {
	ID          string    `json:"id"`
	Name        string    `json:"name"`
	Type        string    `json:"type"`       // PHONE, TABLET, TV, DESKTOP, AMP, REMOTE
	TokenHash   string    `json:"token_hash"` // SHA-256 of Bearer token
	CanInvite   bool      `json:"can_invite"`
	CanStream   bool      `json:"can_stream"`
	CanRemote   bool      `json:"can_remote"`
	CanDownload bool      `json:"can_download"`
	PairedAt    time.Time `json:"paired_at"`
	PairedVia   string    `json:"paired_via"` // "admin" or device ID
}

// Admin represents the master administrator account.
type Admin struct {
	Username     string `json:"username"`
	PasswordHash string `json:"password_hash"`
	Salt         string `json:"salt"`
	Iterations   int    `json:"iterations"`
}

// DebridAccount stores connected Debrid services.
type DebridAccount struct {
	Enabled      bool      `json:"enabled"`
	Token        string    `json:"token"`
	RefreshToken string    `json:"refresh_token,omitempty"`
	ClientID     string    `json:"client_id,omitempty"`
	ClientSecret string    `json:"client_secret,omitempty"`
	ExpiresAt    time.Time `json:"expires_at,omitzero"`
	Account      string    `json:"account,omitempty"`
	PremiumUntil time.Time `json:"premium_until,omitzero"`
	ConnectedAt  time.Time `json:"connected_at,omitzero"`
}

// Tailscale controls embedded tsnet mesh VPN settings.
type Tailscale struct {
	Enabled  bool   `json:"enabled"`
	Hostname string `json:"hostname,omitempty"` // default "auracore"
	AuthKey  string `json:"auth_key,omitempty"` // tskey-auth-...
	HTTPS    bool   `json:"https,omitempty"`
}

// AIOStreams controls the built-in AIOStreams aggregator engine for Aura/AuraBox.
type AIOStreams struct {
	Enabled       bool   `json:"enabled"`
	PublicURL     string `json:"public_url,omitempty"`
	SyncOnPairing bool   `json:"sync_on_pairing"` // auto-sync profiles to new devices
}

// SmartHome controls smart home integration.
type SmartHome struct {
	Enabled bool   `json:"enabled"`
	Address string `json:"address,omitempty"`
	APIKey  string `json:"api_key,omitempty"`
}

// Clone returns a deep copy of c.
func (c Config) Clone() Config {
	c.Debrid = maps.Clone(c.Debrid)
	c.Devices = maps.Clone(c.Devices)
	if c.Admin != nil {
		a := *c.Admin
		c.Admin = &a
	}
	c.AuraSync.Tokens = maps.Clone(c.AuraSync.Tokens)
	return c
}

// EffectiveMusicDir returns the active music library directory.
func (c Config) EffectiveMusicDir() string {
	if c.AMC.MusicDir != "" {
		return c.AMC.MusicDir
	}
	return c.MusicDir
}

// EffectiveDownloadDir returns the active music download directory.
func (c Config) EffectiveDownloadDir() string {
	if c.AMC.DownloadDir != "" {
		return c.AMC.DownloadDir
	}
	return c.DownloadDir
}

// Store thread-safely manages Config file I/O.
type Store struct {
	path string
	mu   sync.RWMutex
	cfg  Config
}

// DefaultPath returns the OS-specific default path for AuraCore config.
func DefaultPath() (string, error) {
	dir, err := os.UserConfigDir()
	if err != nil {
		return "", err
	}
	return filepath.Join(dir, "auracore", "config.json"), nil
}

// Open loads config from path or creates defaults if missing.
func Open(path string) (*Store, error) {
	s := &Store{
		path: path,
		cfg: Config{
			AIOStreams: AIOStreams{Enabled: true, SyncOnPairing: true},
			Tailscale:  Tailscale{Hostname: "auracore"},
			AMC: AMCConfig{
				Enabled:  true,
				Metadata: MetadataConfig{MusicBrainz: true, CoverArt: true},
			},
			AuraSync: AuraSyncConfig{
				Enabled: true,
			},
		},
	}
	b, err := os.ReadFile(path)
	switch {
	case errors.Is(err, fs.ErrNotExist):
		return s, nil
	case err != nil:
		return nil, err
	}

	var cfg Config
	if err := json.Unmarshal(b, &cfg); err != nil {
		return nil, fmt.Errorf("config: %s: %w", path, err)
	}
	var raw map[string]json.RawMessage
	_ = json.Unmarshal(b, &raw)
	if _, ok := raw["amc"]; !ok {
		cfg.AMC.Enabled = true
	}
	if _, ok := raw["aurasync"]; !ok {
		cfg.AuraSync.Enabled = true
	}
	if cfg.AMC.Metadata == (MetadataConfig{}) {
		cfg.AMC.Metadata = MetadataConfig{MusicBrainz: true, CoverArt: true}
	}
	s.cfg = cfg
	return s, nil
}

func (s *Store) Path() string { return s.path }

func (s *Store) Get() Config {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.cfg.Clone()
}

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
