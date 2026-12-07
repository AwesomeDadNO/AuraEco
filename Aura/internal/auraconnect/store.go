package auraconnect

import (
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	_ "github.com/glebarez/go-sqlite"
)

type Store struct {
	db     *sql.DB
	ownsDB bool
	mu     sync.Mutex
}

// Open opens a dedicated SQLite database for AuraConnect at dbPath and migrates its schema.
func Open(dbPath string) (*Store, error) {
	if err := os.MkdirAll(filepath.Dir(dbPath), 0o700); err != nil {
		return nil, fmt.Errorf("auraconnect dir: %w", err)
	}
	dsn := sqliteDSN(dbPath)
	db, err := sql.Open("sqlite", dsn)
	if err != nil {
		return nil, fmt.Errorf("auraconnect sqlite open: %w", err)
	}
	db.SetMaxOpenConns(1)
	st, err := NewStore(db)
	if err != nil {
		db.Close()
		return nil, err
	}
	st.ownsDB = true
	return st, nil
}

// NewStore wraps an existing *sql.DB and ensures the AuraConnect schema is migrated.
func NewStore(db *sql.DB) (*Store, error) {
	s := &Store{db: db}
	if err := s.migrate(); err != nil {
		return nil, err
	}
	return s, nil
}

func (s *Store) Close() error {
	if s.ownsDB && s.db != nil {
		return s.db.Close()
	}
	return nil
}

// BackupTo writes a consistent snapshot of the AuraConnect database to path (which must not exist).
func (s *Store) BackupTo(path string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	_, err := s.db.Exec("VACUUM INTO ?", path)
	return err
}

func (s *Store) migrate() error {
	query := `
	CREATE TABLE IF NOT EXISTS aura_state (
		id INTEGER PRIMARY KEY CHECK (id = 1),
		snapshot_json TEXT NOT NULL,
		updated_at INTEGER NOT NULL
	);
	CREATE TABLE IF NOT EXISTS aura_paired_devices (
		device_id TEXT PRIMARY KEY,
		name TEXT NOT NULL,
		platform TEXT NOT NULL,
		public_key TEXT NOT NULL,
		capabilities_json TEXT NOT NULL,
		paired_at INTEGER NOT NULL
	);`
	_, err := s.db.Exec(query)
	return err
}

// GetSnapshot returns the current authoritative AuraSnapshot from AuraCore.
func (s *Store) GetSnapshot() (*AuraSnapshot, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.loadUnlocked()
}

// MergeAndSave performs an atomic Smart Merge of incoming into current state:
//   - Core.GlobalPreferences merged with Last-Write-Wins (UpdatedAt)
//   - Core.Profiles merged per profile ID with independent LWW on Credentials.UpdatedAt
//   - Core.TrustedPeers merged without duplicates
//   - Modules merged per isolated namespace key ("amp", "box", "home", "sports") so no app overwrites another's pocket
func (s *Store) MergeAndSave(incoming AuraSnapshot) (*AuraSnapshot, error) {
	return s.mergeAndSave(incoming, true)
}
func (s *Store) mergeAndSave(incoming AuraSnapshot, globalPreferences bool) (*AuraSnapshot, error) {
	s.mu.Lock()
	defer s.mu.Unlock()

	current, err := s.loadUnlocked()
	if err != nil {
		return nil, err
	}

	// 1. Merge GlobalPreferences (Last-Write-Wins)
	if globalPreferences && incoming.Core.GlobalPreferences.UpdatedAt >= current.Core.GlobalPreferences.UpdatedAt {
		current.Core.GlobalPreferences = incoming.Core.GlobalPreferences
	}
	if incoming.Core.ActiveProfileID != "" {
		current.Core.ActiveProfileID = incoming.Core.ActiveProfileID
	}
	if incoming.Core.PairedCore != nil {
		current.Core.PairedCore = incoming.Core.PairedCore
	}

	// 2. Merge Profiles + independent Credentials LWW per profileId
	profileMap := make(map[string]AuraProfile, len(current.Core.Profiles)+len(incoming.Core.Profiles))
	order := make([]string, 0, len(current.Core.Profiles)+len(incoming.Core.Profiles))
	for _, p := range current.Core.Profiles {
		profileMap[p.ID] = p
		order = append(order, p.ID)
	}
	for _, incP := range incoming.Core.Profiles {
		if incP.ID == "" {
			continue
		}
		existing, exists := profileMap[incP.ID]
		if !exists {
			profileMap[incP.ID] = incP
			order = append(order, incP.ID)
			continue
		}
		if incP.UpdatedAt >= existing.UpdatedAt {
			existing.Name = incP.Name
			existing.Role = incP.Role
			if incP.AvatarKey != nil {
				existing.AvatarKey = incP.AvatarKey
			}
			if incP.CustomAvatarBase64 != nil {
				existing.CustomAvatarBase64 = incP.CustomAvatarBase64
			}
			existing.UpdatedAt = incP.UpdatedAt
		}
		if incP.Credentials.UpdatedAt >= existing.Credentials.UpdatedAt {
			existing.Credentials = incP.Credentials
		}
		profileMap[incP.ID] = existing
	}

	mergedProfiles := make([]AuraProfile, 0, len(order))
	for _, id := range order {
		mergedProfiles = append(mergedProfiles, profileMap[id])
	}
	current.Core.Profiles = mergedProfiles

	// 3. Merge TrustedPeers without duplicates
	peerMap := make(map[string]TrustedPeerDevice)
	peerOrder := make([]string, 0, len(current.Core.TrustedPeers)+len(incoming.Core.TrustedPeers))
	for _, peer := range current.Core.TrustedPeers {
		peerMap[peer.DeviceID] = peer
		peerOrder = append(peerOrder, peer.DeviceID)
	}
	for _, peer := range incoming.Core.TrustedPeers {
		if prev, exists := peerMap[peer.DeviceID]; !exists {
			peerOrder = append(peerOrder, peer.DeviceID)
		} else {
			if peer.Host == "" {
				peer.Host = prev.Host
			}
			if peer.Port == 0 {
				peer.Port = prev.Port
			}
		}
		peerMap[peer.DeviceID] = peer
	}
	mergedPeers := make([]TrustedPeerDevice, 0, len(peerOrder))
	for _, id := range peerOrder {
		mergedPeers = append(mergedPeers, peerMap[id])
	}
	current.Core.TrustedPeers = mergedPeers

	// 4. Isolated per-module pocket merge ("amp", "box", "home", "sports", ...)
	if current.Modules == nil {
		current.Modules = make(map[string]json.RawMessage)
	}
	for modKey, modPayload := range incoming.Modules {
		// Server-owned projections cannot be overwritten by snapshot uploads.
		if strings.HasPrefix(modKey, "profile_state_") {
			continue
		}
		if len(modPayload) > 0 && string(modPayload) != "null" {
			current.Modules[modKey] = modPayload
		}
	}

	now := time.Now().UnixMilli()
	current.SchemaVersion = 1
	current.CreatedAt = now
	if incoming.SourceApp != "" {
		current.SourceApp = incoming.SourceApp
	}
	if incoming.SourceDeviceID != "" {
		current.SourceDeviceID = incoming.SourceDeviceID
	}
	current.SnapshotID = fmt.Sprintf("snap_%d", now)

	encoded, err := json.Marshal(current)
	if err != nil {
		return nil, err
	}

	_, err = s.db.Exec(`
		INSERT INTO aura_state (id, snapshot_json, updated_at)
		VALUES (1, ?, ?)
		ON CONFLICT(id) DO UPDATE SET
			snapshot_json = excluded.snapshot_json,
			updated_at = excluded.updated_at
	`, string(encoded), now)
	if err != nil {
		return nil, err
	}

	return current, nil
}

func (s *Store) loadUnlocked() (*AuraSnapshot, error) {
	var raw string
	err := s.db.QueryRow(`SELECT snapshot_json FROM aura_state WHERE id = 1`).Scan(&raw)
	if errors.Is(err, sql.ErrNoRows) {
		return defaultSnapshot(), nil
	}
	if err != nil {
		return nil, err
	}
	var snap AuraSnapshot
	if err := json.Unmarshal([]byte(raw), &snap); err != nil {
		return nil, err
	}
	if snap.Modules == nil {
		snap.Modules = make(map[string]json.RawMessage)
	}
	if snap.Core.TrustedPeers == nil {
		snap.Core.TrustedPeers = []TrustedPeerDevice{}
	}
	return &snap, nil
}

func defaultSnapshot() *AuraSnapshot {
	now := time.Now().UnixMilli()
	return &AuraSnapshot{
		SchemaVersion:  1,
		SnapshotID:     fmt.Sprintf("snap_%d", now),
		CreatedAt:      now,
		SourceApp:      "no.aura.core",
		SourceDeviceID: "auracore-master",
		Core: CoreBundle{
			ActiveProfileID: MainProfile,
			Profiles: []AuraProfile{
				{
					ID:        MainProfile,
					Name:      "Main Profile",
					Role:      "ADMIN",
					UpdatedAt: 0,
				},
			},
			TrustedPeers: []TrustedPeerDevice{},
			GlobalPreferences: GlobalPreferences{
				ThemeID:                "nordic_pine_orange",
				Language:               "en",
				ScreensaverIdleSeconds: 300,
				UpdatedAt:              0,
			},
		},
		Modules: make(map[string]json.RawMessage),
	}
}

func sqliteDSN(path string) string {
	slashed := filepath.ToSlash(path)
	if len(slashed) >= 2 && slashed[1] == ':' {
		slashed = "/" + slashed
	}
	u := &url.URL{Scheme: "file", Path: slashed}
	q := u.Query()
	q.Add("_pragma", "busy_timeout(5000)")
	q.Add("_pragma", "journal_mode(WAL)")
	u.RawQuery = q.Encode()
	return u.String()
}
