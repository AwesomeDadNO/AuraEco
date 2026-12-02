package aurasync

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
)

const ProfileArchiveKey = "aurabox.profile-backup.v1"
const sharedSettingsKey = "aurabox.shared-settings.v1"

var ErrProfileConflict = errors.New("profile has already been retired")

var profileTables = []string{
	"sync_events", "sync_watchlist", "sync_progress", "sync_likes",
	"sync_playlists", "sync_playlist_items", "sync_profile_prefs",
}

func (s *Service) ProfileAliases(ctx context.Context) (map[string]string, error) {
	rows, err := s.store.db.QueryContext(ctx, "SELECT profile_id, canonical_id FROM sync_profile_aliases")
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	aliases := make(map[string]string)
	for rows.Next() {
		var id, target string
		if err := rows.Scan(&id, &target); err != nil {
			return nil, err
		}
		aliases[id] = target
	}
	return aliases, rows.Err()
}

func (s *Service) ProfileArchives(ctx context.Context) (map[string]string, error) {
	rows, err := s.store.db.QueryContext(ctx, "SELECT profile_id, pref_value FROM sync_profile_prefs WHERE pref_key=?", ProfileArchiveKey)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	items := make(map[string]string)
	for rows.Next() {
		var id, archive string
		if err := rows.Scan(&id, &archive); err != nil {
			return nil, err
		}
		items[id] = archive
	}
	return items, rows.Err()
}

func (s *Service) DeleteProfileArchive(ctx context.Context, id string) error {
	s.store.writes.Lock()
	defer s.store.writes.Unlock()
	tx, err := s.store.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := tx.ExecContext(ctx, "DELETE FROM sync_profile_prefs WHERE profile_id=? AND pref_key=?", id, ProfileArchiveKey); err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, "DELETE FROM sync_events WHERE profile_id=? AND entity IN ('profile-pref','preference') AND entity_id=?", id, ProfileArchiveKey); err != nil {
		return err
	}
	return tx.Commit()
}

// RestoreDeletedProfile permits that exact profile ID to receive backups again.
func (s *Service) RestoreDeletedProfile(ctx context.Context, id string) error {
	s.store.writes.Lock()
	defer s.store.writes.Unlock()
	result, err := s.store.db.ExecContext(ctx, "DELETE FROM sync_profile_aliases WHERE profile_id=? AND canonical_id=''", id)
	if err != nil {
		return err
	}
	changed, err := result.RowsAffected()
	if err == nil && changed != 1 {
		return ErrProfileConflict
	}
	return err
}

// RetireProfile keeps an ID from being registered again by an older device.
// For a merge the losing data is retained outside the active profile catalog.
func (s *Service) RetireProfile(ctx context.Context, keep, remove, canonical string) error {
	s.store.writes.Lock()
	defer s.store.writes.Unlock()
	tx, err := s.store.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	for _, id := range []string{keep, remove} {
		if id == "" {
			continue
		}
		var existing string
		err := tx.QueryRowContext(ctx, "SELECT canonical_id FROM sync_profile_aliases WHERE profile_id=?", id).Scan(&existing)
		if err == nil {
			return ErrProfileConflict
		}
		if !errors.Is(err, sql.ErrNoRows) {
			return err
		}
	}
	retired := remove
	if keep != "" && keep != canonical {
		retired = keep
		temporary := "archive_" + randHex(24)
		for _, table := range profileTables {
			query := "UPDATE " + table + " SET profile_id=? WHERE profile_id=?"
			if table == "sync_profile_prefs" {
				query += " AND pref_key <> '" + sharedSettingsKey + "'"
			}
			if table == "sync_events" {
				query += " AND NOT (entity IN ('profile-pref','preference') AND entity_id='" + sharedSettingsKey + "')"
			}
			for _, pair := range [][2]string{{temporary, canonical}, {canonical, keep}, {keep, temporary}} {
				if _, err := tx.ExecContext(ctx, query, pair[0], pair[1]); err != nil {
					return err
				}
			}
		}
		var value string
		err := tx.QueryRowContext(ctx, "SELECT pref_value FROM sync_profile_prefs WHERE profile_id=? AND pref_key=?", canonical, ProfileArchiveKey).Scan(&value)
		if err != nil && !errors.Is(err, sql.ErrNoRows) {
			return err
		}
		if err == nil {
			var archive map[string]any
			if json.Unmarshal([]byte(value), &archive) == nil && archive != nil {
				archive["profile_id"] = canonical
				encoded, err := json.Marshal(archive)
				if err != nil {
					return err
				}
				if _, err := tx.ExecContext(ctx, "UPDATE sync_profile_prefs SET pref_value=? WHERE profile_id=? AND pref_key=?", string(encoded), canonical, ProfileArchiveKey); err != nil {
					return err
				}
			}
		}

	} else if keep == "" {
		for _, table := range profileTables {
			if _, err := tx.ExecContext(ctx, "DELETE FROM "+table+" WHERE profile_id=?", remove); err != nil {
				return err
			}
		}
	}
	if _, err := tx.ExecContext(ctx, "UPDATE sync_profile_aliases SET canonical_id=? WHERE canonical_id=?", canonical, retired); err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, "INSERT INTO sync_profile_aliases(profile_id,canonical_id) VALUES (?,?)", retired, canonical); err != nil {
		return err
	}
	return tx.Commit()
}

// mainMergeKeys are each table's key (besides the profile) and the column that says which copy is newer.
var mainMergeKeys = map[string]struct {
	keys    []string
	updated string
}{
	"sync_events":         {[]string{"event_id"}, ""},
	"sync_watchlist":      {[]string{"media_id"}, "updated_at_ms"},
	"sync_progress":       {[]string{"media_id"}, "updated_at_ms"},
	"sync_likes":          {[]string{"entity_type", "entity_id"}, "updated_at_ms"},
	"sync_playlists":      {[]string{"playlist_id"}, "updated_at_ms"},
	"sync_playlist_items": {[]string{"playlist_id", "item_id"}, "added_at_ms"},
	"sync_profile_prefs":  {[]string{"pref_key"}, "updated_at_ms"},
}

// mergeIntoMain moves what was synced as "default" or "main" into the main profile. Where both have the same
// item, the newer copy stays. It does nothing once there is nothing left to move.
func (s *Store) mergeIntoMain(ctx context.Context) error {
	s.writes.Lock()
	defer s.writes.Unlock()
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	for _, old := range []string{"default", "main"} {
		for _, table := range profileTables {
			spec := mainMergeKeys[table]
			if spec.updated != "" {
				match := ""
				for _, k := range spec.keys {
					match += " AND d." + k + "=" + table + "." + k
				}
				if _, err := tx.ExecContext(ctx, "DELETE FROM "+table+" WHERE profile_id=? AND EXISTS (SELECT 1 FROM "+table+
					" d WHERE d.profile_id=?"+match+" AND d."+spec.updated+" > "+table+"."+spec.updated+")", MainProfile, old); err != nil {
					return err
				}
			}
			if _, err := tx.ExecContext(ctx, "UPDATE OR IGNORE "+table+" SET profile_id=? WHERE profile_id=?", MainProfile, old); err != nil {
				return err
			}
			if _, err := tx.ExecContext(ctx, "DELETE FROM "+table+" WHERE profile_id=?", old); err != nil {
				return err
			}
		}
		if _, err := tx.ExecContext(ctx, "DELETE FROM sync_profile_aliases WHERE profile_id=?", old); err != nil {
			return err
		}
	}
	return tx.Commit()
}
