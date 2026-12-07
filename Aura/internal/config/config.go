// Package config manages persistent configuration for AuraCore.
package config

import (
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"log"
	"maps"
	"os"
	"path/filepath"
	"slices"
	"sync"
	"time"
)

// Config represents the complete persistent settings for AuraCore.
type Config struct {
	ServerID      string            `json:"server_id,omitempty"`
	ServerName    string            `json:"server_name,omitempty"`
	URLSecret     string            `json:"url_secret,omitempty" secret:"true"`
	SetupComplete bool              `json:"setup_complete"`
	Admin         *Admin            `json:"admin,omitempty"`
	Devices       map[string]Device `json:"devices,omitempty"`
	Tailscale     Tailscale         `json:"tailscale"`
	SmartHome     SmartHome         `json:"smarthome"`
	Dashboard     Dashboard         `json:"dashboard"`
	Energy        EnergyConfig      `json:"energy"`
	Info          InfoConfig        `json:"info"`
	MusicDir      string            `json:"music_dir"`
	MediaDir      string            `json:"media_dir"`
	DownloadDir   string            `json:"download_dir"`
	AMC           AMCConfig         `json:"amc"`
	AuraSync      AuraSyncConfig    `json:"aurasync"`
	MediaManager  MediaManager      `json:"media_manager"`
	Backup        BackupConfig      `json:"backup"`
	Security      SecurityConfig    `json:"security"`
	// Modules: each module's on/off switch and its own settings, by module id ("home", "media" …).
	Modules map[string]ModuleConfig `json:"modules,omitempty"`

	// Core & Engine settings (matches settings dashboard)
	MusicQuality     string          `json:"music_quality,omitempty"`
	SyncFrequency    int             `json:"sync_frequency,omitempty"`
	SubtitlesEnabled bool            `json:"subtitles_enabled"`
	EnableLocalSync  bool            `json:"enable_local_sync"`
	AuraBox          AuraBoxSettings `json:"aurabox"`
}

// AuraBoxSettings controls the TV & Display settings for AuraBox.
type AuraBoxSettings struct {
	DisplayOutput string  `json:"display_output"`
	UIScale       float64 `json:"ui_scale"`
	EnableUI      bool    `json:"enable_ui"`
	DeviceID      string  `json:"device_id"`
	Version       string  `json:"version"`
}

// AMCConfig controls the embedded AuraMusic Companion module.
type AMCConfig struct {
	Enabled     bool           `json:"enabled"`
	MusicDir    string         `json:"music_dir,omitempty"`
	DownloadDir string         `json:"download_dir,omitempty"`
	Metadata    MetadataConfig `json:"metadata"`
}

// MetadataConfig controls music metadata sources (MusicBrainz, Cover Art Archive).
type MetadataConfig struct {
	MusicBrainz bool   `json:"musicbrainz"`
	CoverArt    bool   `json:"cover_art"`
	Contact     string `json:"contact,omitempty"`
}

// MediaManager is AuraMediaEngine: folders it reads films, series, home videos and music videos from,
// TMDB for posters and descriptions, and whether it may tidy the files into a folder structure.
type MediaManager struct {
	Enabled  bool          `json:"enabled"`
	Folders  []MediaFolder `json:"folders,omitempty"`
	TMDBKey  string        `json:"tmdb_key,omitempty" secret:"true"`
	Language string        `json:"language,omitempty"` // TMDB language, e.g. "nb-NO"; empty is "en-US"
	Organize MediaOrganize `json:"organize"`
	Playback MediaPlayback `json:"playback"`
	Access   MediaAccess   `json:"access"`
	Display  MediaDisplay  `json:"display"`
}

// MediaPlayback is what Aura apps pick when a film starts: audio and subtitle language, when subtitles show,
// and which version of a film when there are several. Languages are ISO 639-1 codes ("no", "en").
type MediaPlayback struct {
	AudioLang    string `json:"audio_lang,omitempty"`
	SubtitleLang string `json:"subtitle_lang,omitempty"`
	SubtitleMode string `json:"subtitle_mode,omitempty"` // auto (when the audio is another language), always, forced, off
	Quality      string `json:"quality,omitempty"`       // best, 2160p, 1080p, 720p
}

// MediaAccess is who sees what. Age limits use the official ratings TMDB knows (Norwegian when the
// country is NO). 0 means the default: 6 for kids, 15 for teens; 99 means no limit.
type MediaAccess struct {
	KidsMaxAge        int    `json:"kids_max_age,omitempty"`
	TeenMaxAge        int    `json:"teen_max_age,omitempty"`
	ShowUnratedToKids bool   `json:"show_unrated_to_kids,omitempty"`
	HomeVideos        string `json:"home_videos,omitempty"` // all (default) or adults
	Country           string `json:"country,omitempty"`     // rating country; empty: from the TMDB language (nb-NO → NO)
}

// MediaDisplay is how the library shows on Aura devices.
type MediaDisplay struct {
	Sections   []string `json:"sections,omitempty"` // movies, shows, home, music; empty: all
	Sort       string   `json:"sort,omitempty"`     // title (default), added, year
	HideRecent bool     `json:"hide_recent,omitempty"`
}

// MediaFolder is one folder AuraMediaEngine reads. Kind is "auto" (work it out per file) or what every
// file in it is: "movies", "series", "home", "music_videos".
type MediaFolder struct {
	Path string `json:"path"`
	Kind string `json:"kind,omitempty"`
}

// MediaOrganize controls tidying: when on, AuraCore proposes moving files into
// Root/Movies/Title (Year)/, Root/Series/Name/Season 01/ and so on. Nothing moves until the admin approves.
type MediaOrganize struct {
	Enabled bool   `json:"enabled"`
	Root    string `json:"root,omitempty"` // empty: the first folder
}

// SecurityConfig is AuraSecurity's settings.
// ModuleConfig is one module's switch (nil: on) and its own settings, which only that module reads.
type ModuleConfig struct {
	Enabled  *bool           `json:"enabled,omitempty"`
	Settings json.RawMessage `json:"settings,omitempty"`
}

// ModuleSettings is a module's switch and settings (core.Settings).
func (s *Store) ModuleSettings(id string) (*bool, json.RawMessage) {
	m := s.Get().Modules[id]
	return m.Enabled, m.Settings
}

// SaveModuleSettings stores a module's switch and settings (core.Settings).
func (s *Store) SaveModuleSettings(id string, enabled *bool, raw json.RawMessage) error {
	_, err := s.Update(func(c *Config) error {
		if c.Modules == nil {
			c.Modules = map[string]ModuleConfig{}
		}
		c.Modules[id] = ModuleConfig{Enabled: enabled, Settings: raw}
		return nil
	})
	return err
}

type SecurityConfig struct {
	// nil preserves the secure default for existing and new installations.
	AuraGuardEnabled *bool `json:"auraguard_enabled,omitempty"`
	// RequireTLS refuses Aura devices that talk to AuraCore over plain HTTP on the home network (HTTPS and
	// Tailscale, which is encrypted, keep working). Off until every app has been updated.
	RequireTLS bool `json:"require_tls,omitempty"`
}

func (s SecurityConfig) UsesAuraGuard() bool {
	return s.AuraGuardEnabled == nil || *s.AuraGuardEnabled
}

// BackupConfig is automatic nightly backups. Key is derived from the backup password (never stored); the
// password alone opens the files, so they can be restored on a new server.
type BackupConfig struct {
	Auto    bool   `json:"auto"`
	Dir     string `json:"dir,omitempty"` // empty: "backups" in AuraCore's data folder
	Keep    int    `json:"keep,omitempty"`
	Salt    string `json:"salt,omitempty"`
	Key     string `json:"key,omitempty" secret:"true"`
	LastAt  string `json:"last_at,omitempty"`
	LastErr string `json:"last_error,omitempty"`
}

// AuraSyncConfig controls the embedded AuraSync state event journal module.
type AuraSyncConfig struct {
	Enabled bool              `json:"enabled"`
	DBPath  string            `json:"db_path,omitempty"`
	Tokens  map[string]string `json:"tokens,omitempty"` // bearer token -> profile_id
}

// Device represents a paired client device (AuraAmp, AuraOS, AuraBox, AuraRemote).
type Device struct {
	Application       string    `json:"application,omitempty"` // validated product identity, distinct from hardware type
	ID                string    `json:"id"`
	Name              string    `json:"name"`
	Type              string    `json:"type"`               // PHONE, TABLET, TV, DESKTOP, AMP, REMOTE
	Platform          string    `json:"platform,omitempty"` // macOS, Linux, Windows, Android, iOS, Android TV, etc.
	TokenHash         string    `json:"token_hash"`         // SHA-256 of Bearer token
	CanInvite         bool      `json:"can_invite"`
	CanStream         bool      `json:"can_stream"`
	CanMaintain       bool      `json:"can_maintain,omitempty"`
	CanManageProfiles bool      `json:"can_manage_profiles,omitempty"`
	SyncProfiles      []string  `json:"sync_profiles"` // nil preserves the legacy main-profile grant; [] grants no profiles
	CanRemote         bool      `json:"can_remote"`
	CanDownload       bool      `json:"can_download"`
	PairedAt          time.Time `json:"paired_at"`
	PairedVia         string    `json:"paired_via"` // "admin" or device ID
	// Built-in Tailscale: the machine name AuraCore gave the device on the tailnet, and whether the
	// admin has blocked it from getting tailnet access.
	TailnetHost    string `json:"tailnet_host,omitempty"`
	TailnetOwner   string `json:"tailnet_owner,omitempty"`
	TailnetBlocked bool   `json:"tailnet_blocked,omitempty"`
}

// GrantedSyncProfiles returns the ordered grants. The first is the device's default.
func (d Device) GrantedSyncProfiles() []string {
	if d.SyncProfiles == nil {
		return []string{"p_admin"}
	}
	return d.SyncProfiles
}

// Admin represents the master administrator account.
type Admin struct {
	Username     string `json:"username"`
	PasswordHash string `json:"password_hash"`
	Salt         string `json:"salt"`
	Iterations   int    `json:"iterations"`

	// TOTP is the secret for two-factor login with an authenticator app; empty: two-factor is off.
	TOTP string `json:"totp,omitempty" secret:"true"`
	// RecoveryCodes are the hashes of the one-time codes left for when the phone is lost.
	RecoveryCodes []string `json:"recovery_codes,omitempty"`
}

// Tailscale controls embedded tsnet mesh VPN settings.
type Tailscale struct {
	Enabled  bool   `json:"enabled"`
	Hostname string `json:"hostname,omitempty"`               // default "auracore"
	AuthKey  string `json:"auth_key,omitempty" secret:"true"` // tskey-auth-...
	HTTPS    bool   `json:"https,omitempty"`
	// OAuth client (scope auth_keys) AuraCore uses to give each paired Aura device its own
	// single-use key, so the device's built-in Tailscale joins without the user handling keys.
	OAuthClientID     string `json:"oauth_client_id,omitempty"`
	OAuthClientSecret string `json:"oauth_client_secret,omitempty" secret:"true"`
	DeviceTag         string `json:"device_tag,omitempty"` // default "tag:desktop" for OAuth diagnostics
}

// SmartHome controls smart home integration. Address and APIKey are a Home Assistant
// base URL and long-lived access token.
type SmartHome struct {
	Scenes  []AuraScene `json:"scenes,omitempty"` // AuraCore's own scenes, across every system
	Enabled bool        `json:"enabled"`
	Address string      `json:"address,omitempty"`
	APIKey  string      `json:"api_key,omitempty" secret:"true"`
	Cinema  CinemaMode  `json:"cinema"`
	Hue     HueBridge   `json:"hue"`
	Matter  bool        `json:"matter"` // run AuraCore's Matter controller
	// Bridge makes AuraCore's devices available in Google Home, Apple Home and other Matter apps.
	Bridge MatterBridge `json:"bridge"`
	Nest   NestConfig   `json:"nest"`
	// IKEA Dirigera hub on the home network.
	Dirigera DirigeraHub `json:"dirigera"`
	// MQTT broker for zigbee2mqtt and Z-Wave JS UI (Home Assistant discovery format).
	MQTT MQTTConfig `json:"mqtt"`
	// Media on the home network: Sonos speakers (addresses) and Chromecast / Google TV devices.
	Sonos []string     `json:"sonos,omitempty"`
	Cast  []CastDevice `json:"cast,omitempty"`

	// Local Tuya LAN devices (e.g. Ledvance Smart+ Wi-Fi plugs).
	Tuya []TuyaDevice `json:"tuya,omitempty"`

	// Automations: "when this happens, do that" (a film starts on the TV → dim the living room).
	Automations []Automation `json:"automations,omitempty"`
}

// TuyaDevice is a local Tuya LAN device (e.g. Ledvance Smart+ plug).
type TuyaDevice struct {
	Name     string `json:"name"`
	DeviceID string `json:"device_id"`
	LocalKey string `json:"local_key" secret:"true"`
	IP       string `json:"ip,omitempty"`
	Version  string `json:"version,omitempty"` // "3.3" (default), "3.4", "3.5"
}

// CastDevice is a Chromecast or Google TV found with mDNS.
type CastDevice struct {
	ID    string `json:"id"`
	Name  string `json:"name"`
	Model string `json:"model,omitempty"`
	IP    string `json:"ip"`
}

// MQTTConfig is the broker AuraCore reads discovered devices from. Prefix defaults to "homeassistant".
type MQTTConfig struct {
	Broker   string `json:"broker,omitempty"` // mqtt://host:1883 or mqtts://host:8883
	User     string `json:"user,omitempty"`
	Password string `json:"password,omitempty" secret:"true"`
	Prefix   string `json:"prefix,omitempty"`
}

// DirigeraHub is a paired IKEA Dirigera hub: its address, access token and the pinned certificate fingerprint.
type DirigeraHub struct {
	IP          string `json:"ip,omitempty"`
	Token       string `json:"token,omitempty" secret:"true"`
	Fingerprint string `json:"fingerprint,omitempty"`
}

// InfoConfig is the weather place (Yr) and the departure boards (Entur).
type InfoConfig struct {
	Place string        `json:"place,omitempty"`
	Lat   float64       `json:"lat,omitempty"`
	Lon   float64       `json:"lon,omitempty"`
	Stops []TransitStop `json:"stops,omitempty"`
}

// TransitStop is an Entur stop place (NSR:StopPlace:<n>).
type TransitStop struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}

// EnergyConfig is power price, Tibber and EV chargers.
type EnergyConfig struct {
	Zone        string `json:"zone,omitempty"` // NO1–NO5 (Nord Pool price zone)
	IncludeVAT  bool   `json:"include_vat"`
	TibberToken string `json:"tibber_token,omitempty" secret:"true"`
	// Easee: the password is used once to log in; only the refresh token is kept.
	EaseeUser    string `json:"easee_user,omitempty"`
	EaseeRefresh string `json:"easee_refresh,omitempty" secret:"true"`
	// Zaptec has no refresh token, so its password is kept to log in again (like the other keys here).
	ZaptecUser     string                 `json:"zaptec_user,omitempty"`
	ZaptecPassword string                 `json:"zaptec_password,omitempty" secret:"true"`
	Smart          map[string]SmartCharge `json:"smart,omitempty"` // charger id -> plan
}

// SmartCharge charges a car in the Hours cheapest hours before ReadyBy (hour of day, 0–23).
type SmartCharge struct {
	Enabled bool `json:"enabled"`
	Hours   int  `json:"hours"`
	ReadyBy int  `json:"ready_by"`
}

// Dashboard is the admin page's home screen: which modules it shows, in which order, and its shortcuts.
// Empty Modules means the default set.
type Dashboard struct {
	Modules   []string   `json:"modules,omitempty"`
	Shortcuts []Shortcut `json:"shortcuts,omitempty"`
}

// Shortcut is one button on the home screen: a page, a scene or device, or an AuraCore action.
type Shortcut struct {
	ID     string `json:"id"`
	Label  string `json:"label"`
	Kind   string `json:"kind"`   // page, scene, device, action
	Target string `json:"target"` // page id, smart home id, or action name
}

// NestConfig is Google Nest through Google's Smart Device Management (SDM) API. ProjectID is the
// Device Access project; ClientID/ClientSecret the Google Cloud OAuth client; Subscription the
// Pub/Sub subscription (projects/<gcp>/subscriptions/<name>) that receives Nest events.
type NestConfig struct {
	ProjectID    string `json:"project_id,omitempty"`
	ClientID     string `json:"client_id,omitempty"`
	ClientSecret string `json:"client_secret,omitempty" secret:"true"`
	RefreshToken string `json:"refresh_token,omitempty" secret:"true"`
	Subscription string `json:"subscription,omitempty"`
}

// HueBridge is a Philips Hue bridge on the home network, used directly over its local API.
// Username is the key the bridge hands out after its link button is pressed.
type HueBridge struct {
	Address  string `json:"address,omitempty"` // IP or host name, no scheme
	Username string `json:"username,omitempty" secret:"true"`
	Name     string `json:"name,omitempty"`
}

// AuraScene is a scene made in AuraCore: steps on any device it knows (Matter, Hue, Zigbee,
// speakers, Home Assistant …), run together.
type AuraScene struct {
	ID    string      `json:"id"`
	Name  string      `json:"name"`
	Room  string      `json:"room,omitempty"`
	Steps []SceneStep `json:"steps"`
}

// SceneStep is one thing a scene does: an action on a device, as the home API takes it.
type SceneStep struct {
	EntityID string   `json:"entity_id"`
	Action   string   `json:"action"` // on, off, brightness, temperature, mode, volume, activate
	Value    *float64 `json:"value,omitempty"`
	Option   string   `json:"option,omitempty"`
}

// Automation runs steps when something happens in the home: a film starts on an Aura device, a device turns
// on or off, a time of day, the doorbell. Only narrows it down (a time window, days, another device's state).
type Automation struct {
	ID      string            `json:"id"`
	Name    string            `json:"name"`
	Enabled bool              `json:"enabled"`
	When    AutomationTrigger `json:"when"`
	Only    AutomationOnly    `json:"only"`
	Do      []AutomationStep  `json:"do"`
}

// AutomationTrigger is what starts an automation.
type AutomationTrigger struct {
	// media (playback on an Aura device), device (a device in the home), time, doorbell, person, motion, sound
	Type   string   `json:"type"`
	Device string   `json:"device,omitempty"` // the Aura device, entity or Nest device; empty: any (not for device)
	State  string   `json:"state,omitempty"`  // media: play, pause, stop. device: on, off or one of its states
	Above  *float64 `json:"above,omitempty"`  // device: its reading goes above this
	Below  *float64 `json:"below,omitempty"`  // device: its reading goes below this
	At     string   `json:"at,omitempty"`     // time: "HH:MM", AuraCore's local time
}

// AutomationOnly limits when an automation may run. Zero values mean "always".
type AutomationOnly struct {
	From   string `json:"from,omitempty"` // "HH:MM"; with To a window that may pass midnight
	To     string `json:"to,omitempty"`
	Days   []int  `json:"days,omitempty"`   // 0 Sunday … 6 Saturday; empty: every day
	Device string `json:"device,omitempty"` // only when this device …
	State  string `json:"state,omitempty"`  // … is on, off or in this state
}

// AutomationStep is one thing an automation does, after an optional delay.
type AutomationStep struct {
	SceneStep
	Delay int `json:"delay,omitempty"` // seconds after the trigger, at most an hour
}

// CinemaMode runs a Home Assistant scene or script when video playback on an
// Aura device starts, pauses or stops. Each field is a scene.* or script.* entity id.
type CinemaMode struct {
	Enabled  bool   `json:"enabled"`
	DeviceID string `json:"device_id,omitempty"` // empty: any playback device
	OnPlay   string `json:"on_play,omitempty"`
	OnPause  string `json:"on_pause,omitempty"`
	OnStop   string `json:"on_stop,omitempty"`
}

// Clone returns a deep copy of c.
func (c Config) Clone() Config {
	if c.Security.AuraGuardEnabled != nil {
		enabled := *c.Security.AuraGuardEnabled
		c.Security.AuraGuardEnabled = &enabled
	}
	c.Devices = maps.Clone(c.Devices)
	for id, d := range c.Devices {
		d.SyncProfiles = slices.Clone(d.SyncProfiles)
		c.Devices[id] = d
	}
	if c.Admin != nil {
		a := *c.Admin
		c.Admin = &a
	}
	c.AuraSync.Tokens = maps.Clone(c.AuraSync.Tokens)
	c.Modules = maps.Clone(c.Modules) // entries are replaced whole, never changed in place
	// Scenes and automations are replaced whole, never changed in place.
	c.SmartHome.Scenes = slices.Clone(c.SmartHome.Scenes)
	c.SmartHome.Automations = slices.Clone(c.SmartHome.Automations)
	c.SmartHome.Tuya = slices.Clone(c.SmartHome.Tuya)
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
	path   string
	sealer Sealer
	mu     sync.RWMutex
	cfg    Config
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
func Open(path string) (*Store, error) { return OpenSealed(path, nil) }

// OpenSealed is Open with secrets encrypted on disk by sealer (AuraGuard's vault). Secrets saved before
// encryption are read as they are and encrypted the next time the settings are saved.
func OpenSealed(path string, sealer Sealer) (*Store, error) {
	s := &Store{
		path:   path,
		sealer: sealer,
		cfg: Config{
			Tailscale: Tailscale{Hostname: "auracore"},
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
	if cfg.AuraBox.DisplayOutput == "" {
		cfg.AuraBox = AuraBoxSettings{
			DisplayOutput: "1080p",
			UIScale:       1.0,
			EnableUI:      true,
			DeviceID:      "AuraBox-LivingRoom",
			Version:       "1.1.2-beta",
		}
	}
	if cfg.MusicQuality == "" {
		cfg.MusicQuality = "High Quality"
	}
	if cfg.SyncFrequency == 0 {
		cfg.SyncFrequency = 30
	}
	plain := false
	if sealer != nil {
		plain = hasPlainSecrets(&cfg)
		openSecrets(&cfg, sealer)
		plain = hashSyncTokens(&cfg) || plain
	}
	s.cfg = cfg
	if plain { // secrets from before encryption: encrypt them on disk now, not at the next change
		if err := s.write(cfg); err != nil {
			log.Printf("Settings: could not encrypt the stored secrets: %v", err)
		}
	}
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
	if s.sealer != nil {
		var err error
		if cfg, err = sealedCopy(cfg, s.sealer); err != nil {
			return err
		}
	}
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

// MatterBridge is AuraCore as a Matter bridge. The pairing code is made once and kept.
type MatterBridge struct {
	Enabled       bool     `json:"enabled"`
	Passcode      uint32   `json:"passcode,omitempty"`
	Discriminator uint16   `json:"discriminator,omitempty"`
	Hidden        []string `json:"hidden,omitempty"` // device ids not to share
}
