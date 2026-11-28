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
	// Upgrade databases created by early AuraCore builds without losing settings.
	for _, column := range []struct{ name, definition string }{
		{"upstream_url", "TEXT NOT NULL DEFAULT ''"},
		{"upstream_user_data", "TEXT NOT NULL DEFAULT ''"},
	} {
		if err := ensureColumn(sqlDB, "aiostreams_config", column.name, column.definition); err != nil {
			sqlDB.Close()
			return nil, fmt.Errorf("sqlite migration %s: %w", column.name, err)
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
