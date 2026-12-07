package jarvis

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"os"
	"sort"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/jarvisintel"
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
 CREATE TABLE IF NOT EXISTS jarvis_reviews (id INTEGER PRIMARY KEY, started_at TEXT NOT NULL, completed_at TEXT NOT NULL, model TEXT NOT NULL, source_files INTEGER NOT NULL, findings_json TEXT NOT NULL, index_json TEXT NOT NULL, test_result TEXT NOT NULL);
 CREATE TABLE IF NOT EXISTS jarvis_patches (id INTEGER PRIMARY KEY, path TEXT NOT NULL, explanation TEXT NOT NULL, diff TEXT NOT NULL UNIQUE, tests TEXT NOT NULL, source_hash TEXT NOT NULL DEFAULT '', decision TEXT NOT NULL DEFAULT 'pending');
 `)
	if err != nil {
		db.Close()
		return nil, err
	}
	if _, err := jarvisintel.NewStore(db); err != nil {
		db.Close()
		return nil, err
	}
	var patchHashColumn string
	if err := db.QueryRow("SELECT name FROM pragma_table_info('jarvis_patches') WHERE name='source_hash'").Scan(&patchHashColumn); err != nil {
		if _, err := db.Exec("ALTER TABLE jarvis_patches ADD COLUMN source_hash TEXT NOT NULL DEFAULT ''"); err != nil {
			db.Close()
			return nil, err
		}
	}
	return &memory{db}, nil
}

func (m *memory) addRule(ctx context.Context, content string) error {
	_, err := m.ExecContext(ctx, "INSERT OR IGNORE INTO household_rules(content) VALUES(?)", content)
	return err
}

type MemoryNote struct {
	ID      int64  `json:"id"`
	Content string `json:"content"`
}

func (m *memory) memoryNotes(ctx context.Context) ([]MemoryNote, error) {
	rows, err := m.QueryContext(ctx, "SELECT id,content FROM jarvis_memory ORDER BY id DESC LIMIT 100")
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	notes := []MemoryNote{}
	for rows.Next() {
		var item MemoryNote
		if err := rows.Scan(&item.ID, &item.Content); err != nil {
			return nil, err
		}
		notes = append(notes, item)
	}
	return notes, rows.Err()
}

func (m *memory) editMemory(ctx context.Context, id int64, content string) error {
	result, err := m.ExecContext(ctx, "UPDATE jarvis_memory SET content=? WHERE id=?", content, id)
	if err != nil {
		return err
	}
	n, err := result.RowsAffected()
	if err != nil {
		return err
	}
	if n != 1 {
		return errors.New("memory note not found")
	}
	return nil
}

func (m *memory) forgetMemory(ctx context.Context, id int64) error {
	result, err := m.ExecContext(ctx, "DELETE FROM jarvis_memory WHERE id=?", id)
	if err != nil {
		return err
	}
	n, err := result.RowsAffected()
	if err != nil {
		return err
	}
	if n != 1 {
		return errors.New("memory note not found")
	}
	return nil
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

func (m *memory) saveReview(ctx context.Context, started time.Time, model string, index reviewIndex, testResult string) (int64, error) {
	findings, err := json.Marshal(index.Evidence)
	if err != nil {
		return 0, err
	}
	snapshot, err := json.Marshal(index)
	if err != nil {
		return 0, err
	}
	result, err := m.ExecContext(ctx, "INSERT INTO jarvis_reviews(started_at,completed_at,model,source_files,findings_json,index_json,test_result) VALUES(?,?,?,?,?,?,?)", started.UTC().Format(time.RFC3339Nano), time.Now().UTC().Format(time.RFC3339Nano), model, len(index.Files), string(findings), string(snapshot), testResult)
	if err != nil {
		return 0, err
	}
	return result.LastInsertId()
}

type ReviewDelta struct {
	Compared     bool     `json:"compared"`
	AddedFiles   []string `json:"added_files"`
	ChangedFiles []string `json:"changed_files"`
	RemovedFiles []string `json:"removed_files"`
}

type ReviewSummary struct {
	ID               int64                   `json:"id"`
	PreviousReviewID int64                   `json:"previous_review_id,omitempty"`
	Changes          ReviewDelta             `json:"changes"`
	StartedAt        string                  `json:"started_at"`
	CompletedAt      string                  `json:"completed_at"`
	Model            string                  `json:"model"`
	SourceFiles      int                     `json:"source_files"`
	Findings         []Evidence              `json:"findings"`
	ModuleTags       []moduleTagRecord       `json:"module_tags"`
	NetworkEndpoints []networkEndpointRecord `json:"network_endpoints"`
	TestResult       string                  `json:"test_result"`
}

func (m *memory) recentReviews(ctx context.Context, limit int) ([]ReviewSummary, error) {
	if limit < 1 || limit > 50 {
		return nil, errors.New("review limit out of range")
	}
	rows, err := m.QueryContext(ctx, "SELECT id,started_at,completed_at,model,source_files,findings_json,index_json,test_result FROM jarvis_reviews ORDER BY id DESC LIMIT ?", limit+1)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	result := []ReviewSummary{}
	fileSnapshots := [][]indexedFile{}
	for rows.Next() {
		var item ReviewSummary
		var rawFindings, rawIndex string
		if err := rows.Scan(&item.ID, &item.StartedAt, &item.CompletedAt, &item.Model, &item.SourceFiles, &rawFindings, &rawIndex, &item.TestResult); err != nil {
			return nil, err
		}
		if err := json.Unmarshal([]byte(rawFindings), &item.Findings); err != nil {
			return nil, err
		}
		var indexed struct {
			Files            []indexedFile           `json:"files"`
			ModuleTags       []moduleTagRecord       `json:"module_tags"`
			NetworkEndpoints []networkEndpointRecord `json:"network_endpoints"`
		}
		if err := json.Unmarshal([]byte(rawIndex), &indexed); err != nil {
			return nil, err
		}
		item.ModuleTags = indexed.ModuleTags
		item.NetworkEndpoints = indexed.NetworkEndpoints
		result = append(result, item)
		fileSnapshots = append(fileSnapshots, indexed.Files)
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}
	for i := range result {
		if i+1 < len(result) {
			result[i].PreviousReviewID = result[i+1].ID
			result[i].Changes = reviewFileDelta(fileSnapshots[i], fileSnapshots[i+1])
		}
	}
	if len(result) > limit {
		result = result[:limit]
	}
	return result, nil
}

func reviewFileDelta(current, previous []indexedFile) ReviewDelta {
	prior := make(map[string]string, len(previous))
	currentByPath := make(map[string]string, len(current))
	for _, file := range previous {
		prior[file.Path] = file.SHA256
	}
	for _, file := range current {
		currentByPath[file.Path] = file.SHA256
	}
	delta := ReviewDelta{Compared: true, AddedFiles: []string{}, ChangedFiles: []string{}, RemovedFiles: []string{}}
	for path, digest := range currentByPath {
		previousDigest, exists := prior[path]
		if !exists {
			delta.AddedFiles = append(delta.AddedFiles, path)
		} else if digest != previousDigest {
			delta.ChangedFiles = append(delta.ChangedFiles, path)
		}
	}
	for path := range prior {
		if _, exists := currentByPath[path]; !exists {
			delta.RemovedFiles = append(delta.RemovedFiles, path)
		}
	}
	sort.Strings(delta.AddedFiles)
	sort.Strings(delta.ChangedFiles)
	sort.Strings(delta.RemovedFiles)
	return delta
}

func (m *memory) latestReviewIndex(ctx context.Context) (int64, reviewIndex, bool, error) {
	var id int64
	var raw string
	err := m.QueryRowContext(ctx, "SELECT id,index_json FROM jarvis_reviews ORDER BY id DESC LIMIT 1").Scan(&id, &raw)
	if errors.Is(err, sql.ErrNoRows) {
		return 0, reviewIndex{}, false, nil
	}
	if err != nil {
		return 0, reviewIndex{}, false, err
	}
	var index reviewIndex
	if err := json.Unmarshal([]byte(raw), &index); err != nil {
		return 0, reviewIndex{}, false, err
	}
	return id, index, true, nil
}
