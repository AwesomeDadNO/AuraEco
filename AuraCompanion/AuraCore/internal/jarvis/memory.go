package jarvis

import (
	"context"
	"database/sql"
	"os"
	"strings"

	_ "github.com/glebarez/go-sqlite"
)

type memory struct{ *sql.DB }

func openMemory(path string) (*memory, error) {
	file, err := os.OpenFile(path, os.O_CREATE|os.O_RDWR, 0600)
	if err != nil {
		return nil, err
	}
	if err := file.Close(); err != nil {
		return nil, err
	}
	db, err := sql.Open("sqlite", path)
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1)
	_, err = db.Exec(`
 CREATE TABLE IF NOT EXISTS household_profile (id INTEGER PRIMARY KEY CHECK(id=1), content TEXT NOT NULL);
 CREATE TABLE IF NOT EXISTS household_rules (id INTEGER PRIMARY KEY, content TEXT NOT NULL UNIQUE);
 CREATE TABLE IF NOT EXISTS jarvis_memory (id INTEGER PRIMARY KEY, content TEXT NOT NULL);
 CREATE TABLE IF NOT EXISTS jarvis_audit_log (id INTEGER PRIMARY KEY, at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, event TEXT NOT NULL);
 CREATE TABLE IF NOT EXISTS jarvis_patches (id INTEGER PRIMARY KEY, path TEXT NOT NULL, explanation TEXT NOT NULL, diff TEXT NOT NULL UNIQUE, tests TEXT NOT NULL, decision TEXT NOT NULL DEFAULT 'pending');
 `)
	if err != nil {
		db.Close()
		return nil, err
	}
	return &memory{db}, nil
}

func (m *memory) addRule(ctx context.Context, content string) error {
	_, err := m.ExecContext(ctx, "INSERT OR IGNORE INTO household_rules(content) VALUES(?)", content)
	return err
}

func (m *memory) householdContext(ctx context.Context) (string, error) {
	rows, err := m.QueryContext(ctx, `
 SELECT 'Profile', content FROM household_profile
 UNION ALL SELECT 'Rule', content FROM (SELECT content FROM household_rules ORDER BY id DESC LIMIT 24)
 UNION ALL SELECT 'Memory', content FROM (SELECT content FROM jarvis_memory ORDER BY id DESC LIMIT 12)`)
	if err != nil {
		return "", err
	}
	defer rows.Close()
	var result strings.Builder
	for rows.Next() {
		var section, content string
		if err := rows.Scan(&section, &content); err != nil {
			return "", err
		}
		result.WriteString(section + ": " + content + "\n")
	}
	return result.String(), rows.Err()
}
