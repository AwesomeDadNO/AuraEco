package database

import (
	"database/sql"
	"fmt"
	"os"
	"path/filepath"
	"sync"

	_ "github.com/glebarez/go-sqlite"
)

// DB manages the SQLite database for AuraCore.
type DB struct {
	db *sql.DB
	mu sync.RWMutex
}

// Open initializes SQLite at dbPath and runs schema migrations.
func Open(dbPath string) (*DB, error) {
	if err := os.MkdirAll(filepath.Dir(dbPath), 0o700); err != nil {
		return nil, fmt.Errorf("database dir: %w", err)
	}

	sqlDB, err := sql.Open("sqlite", dbPath+"?_pragma=busy_timeout(5000)&_pragma=journal_mode(WAL)")
	if err != nil {
		return nil, fmt.Errorf("sqlite open: %w", err)
	}

	if _, err := sqlDB.Exec(schemaSQL); err != nil {
		sqlDB.Close()
		return nil, fmt.Errorf("sqlite schema: %w", err)
	}
	// Streams and debrid were removed from AuraCore; drop what older builds stored (debrid keys included).
	for _, table := range []string{"debrid_accounts", "aiostreams_config", "profile_aiostreams_prefs"} {
		if _, err := sqlDB.Exec("DROP TABLE IF EXISTS " + table); err != nil {
			sqlDB.Close()
			return nil, fmt.Errorf("sqlite drop %s: %w", table, err)
		}
	}

	if err := ensureColumn(sqlDB, "user_profiles", "age_group", "TEXT NOT NULL DEFAULT ''"); err != nil {
		sqlDB.Close()
		return nil, fmt.Errorf("sqlite migration age_group: %w", err)
	}

	return &DB{db: sqlDB}, nil
}

func ensureColumn(db *sql.DB, table, column, definition string) error {
	rows, err := db.Query("PRAGMA table_info(" + table + ")")
	if err != nil {
		return err
	}
	defer rows.Close()
	for rows.Next() {
		var cid, notNull, primaryKey int
		var name, dataType string
		var defaultValue any
		if err := rows.Scan(&cid, &name, &dataType, &notNull, &defaultValue, &primaryKey); err != nil {
			return err
		}
		if name == column {
			return rows.Err()
		}
	}
	if err := rows.Err(); err != nil {
		return err
	}
	_, err = db.Exec("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition)
	return err
}

// BackupTo writes a consistent copy of the database to path (which must not exist) while it is in use.
func (d *DB) BackupTo(path string) error {
	d.mu.Lock()
	defer d.mu.Unlock()
	_, err := d.db.Exec("VACUUM INTO ?", path)
	return err
}

func (d *DB) Close() error {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.db != nil {
		return d.db.Close()
	}
	return nil
}

func (d *DB) SQL() *sql.DB {
	return d.db
}
