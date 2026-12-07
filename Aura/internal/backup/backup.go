// Package backup makes and restores AuraCore backups: one password-protected file with the settings, paired
// devices, user profiles, AuraSync history, Matter pairings and media corrections. It is what moves AuraCore
// to a new machine and what brings it back after a reinstall or a crash.
//
// File: "AURABAK1" | salt (16) | nonce (12) | AES-256-GCM(zip), key = scrypt(password, salt).
// The zip holds manifest.json and the files at their place in AuraCore's data folder.
package backup

import (
	"archive/zip"
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"path"
	"path/filepath"
	"runtime"
	"strings"
	"time"

	"golang.org/x/crypto/scrypt"
)

const magic = "AURABAK1"

// MaxSize is the largest backup AuraCore makes or reads.
const MaxSize = 1 << 30

// ErrPassword means the password was wrong or the file is damaged.
var ErrPassword = errors.New("wrong password, or the file is not an AuraCore backup")

// Manifest describes a backup.
type Manifest struct {
	Format     int       `json:"format"`
	App        string    `json:"app"`
	Version    string    `json:"version"`
	Created    time.Time `json:"created"`
	ServerID   string    `json:"server_id"`
	ServerName string    `json:"server_name"`
	System     string    `json:"system"` // where it was made, e.g. "darwin/arm64"
	Devices    int       `json:"devices"`
	Profiles   int       `json:"profiles"`
	Files      []string  `json:"files"`
}

// Item is one thing to put in a backup.
type Item struct {
	Name string                 // path inside the backup, with "/" ("config.json", "matter/x")
	Data []byte                 // the content, or
	File string                 // a file to read, or
	Dir  string                 // a folder to add (recursively) under Name, or
	Make func(dst string) error // a function that writes the file (database snapshots)
}

// DeriveKey turns a password into the file key.
func DeriveKey(password string, salt []byte) ([]byte, error) {
	if len(password) < 8 {
		return nil, errors.New("the backup password needs at least 8 characters")
	}
	return scrypt.Key([]byte(password), salt, 1<<15, 8, 1, 32)
}

// NewSalt makes a salt for DeriveKey.
func NewSalt() []byte {
	b := make([]byte, 16)
	_, _ = rand.Read(b)
	return b
}

// Create writes a backup of items to w, encrypted with key (from DeriveKey with salt).
func Create(w io.Writer, m Manifest, items []Item, key, salt []byte) (Manifest, error) {
	tmp, err := os.MkdirTemp("", "aurabackup-*")
	if err != nil {
		return m, err
	}
	defer os.RemoveAll(tmp)

	var zbuf bytes.Buffer
	zw := zip.NewWriter(&zbuf)
	add := func(name string, r io.Reader, mod time.Time) error {
		hdr := &zip.FileHeader{Name: name, Method: zip.Deflate, Modified: mod}
		f, err := zw.CreateHeader(hdr)
		if err != nil {
			return err
		}
		if _, err := io.Copy(f, r); err != nil {
			return err
		}
		m.Files = append(m.Files, name)
		if zbuf.Len() > MaxSize {
			return errors.New("the backup is too large")
		}
		return nil
	}
	addFile := func(name, p string) error {
		f, err := os.Open(p)
		if err != nil {
			return err
		}
		defer f.Close()
		st, err := f.Stat()
		if err != nil {
			return err
		}
		return add(name, f, st.ModTime())
	}
	for i, it := range items {
		switch {
		case it.Data != nil:
			err = add(it.Name, bytes.NewReader(it.Data), time.Now())
		case it.File != "":
			if _, statErr := os.Stat(it.File); errors.Is(statErr, fs.ErrNotExist) {
				continue
			}
			err = addFile(it.Name, it.File)
		case it.Dir != "":
			if _, statErr := os.Stat(it.Dir); errors.Is(statErr, fs.ErrNotExist) {
				continue
			}
			err = filepath.WalkDir(it.Dir, func(p string, d fs.DirEntry, err error) error {
				if err != nil || d.IsDir() || !d.Type().IsRegular() {
					return err
				}
				rel, _ := filepath.Rel(it.Dir, p)
				return addFile(path.Join(it.Name, filepath.ToSlash(rel)), p)
			})
		case it.Make != nil:
			dst := filepath.Join(tmp, fmt.Sprintf("item-%d", i))
			if err = it.Make(dst); err == nil {
				err = addFile(it.Name, dst)
			}
		}
		if err != nil {
			return m, fmt.Errorf("%s: %w", it.Name, err)
		}
	}
	m.Format, m.App, m.System = 1, "AuraCore", runtime.GOOS+"/"+runtime.GOARCH
	if m.Created.IsZero() {
		m.Created = time.Now().UTC()
	}
	mj, _ := json.MarshalIndent(m, "", "  ")
	if err := add("manifest.json", bytes.NewReader(mj), m.Created); err != nil {
		return m, err
	}
	if err := zw.Close(); err != nil {
		return m, err
	}

	block, err := aes.NewCipher(key)
	if err != nil {
		return m, err
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		return m, err
	}
	nonce := make([]byte, gcm.NonceSize())
	if _, err := rand.Read(nonce); err != nil {
		return m, err
	}
	head := append(append([]byte(magic), salt...), nonce...)
	if _, err := w.Write(head); err != nil {
		return m, err
	}
	_, err = w.Write(gcm.Seal(nil, nonce, zbuf.Bytes(), []byte(magic)))
	return m, err
}

// Backup is an opened backup.
type Backup struct {
	Manifest Manifest
	zr       *zip.Reader
}

// Open decrypts and checks a backup file.
func Open(data []byte, password string) (*Backup, error) {
	if len(data) < len(magic)+16+12+16 || string(data[:len(magic)]) != magic {
		return nil, ErrPassword
	}
	salt := data[len(magic) : len(magic)+16]
	nonce := data[len(magic)+16 : len(magic)+28]
	key, err := DeriveKey(password, salt)
	if err != nil {
		return nil, ErrPassword
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		return nil, err
	}
	plain, err := gcm.Open(nil, nonce, data[len(magic)+28:], []byte(magic))
	if err != nil {
		return nil, ErrPassword
	}
	zr, err := zip.NewReader(bytes.NewReader(plain), int64(len(plain)))
	if err != nil {
		return nil, ErrPassword
	}
	b := &Backup{zr: zr}
	mj, err := b.Read("manifest.json")
	if err != nil || json.Unmarshal(mj, &b.Manifest) != nil || b.Manifest.App != "AuraCore" {
		return nil, errors.New("this is not an AuraCore backup")
	}
	if b.Manifest.Format > 1 {
		return nil, errors.New("this backup is from a newer AuraCore; update AuraCore first")
	}
	return b, nil
}

// Read returns one file from the backup.
func (b *Backup) Read(name string) ([]byte, error) {
	f, err := b.zr.Open(name)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	return io.ReadAll(io.LimitReader(f, MaxSize))
}

// safeName rejects paths that would leave the restore folder.
func safeName(name string) bool {
	clean := path.Clean(name)
	return clean == name && !path.IsAbs(name) && !strings.HasPrefix(clean, "../") && clean != ".." && !strings.Contains(name, "\\")
}

// Stage writes the backup into dir (the pending-restore folder), with config.json replaced by cfg.
// AuraCore moves it into place on its next start (ApplyPending).
func (b *Backup) Stage(dir string, cfg []byte) error {
	if err := os.RemoveAll(dir); err != nil {
		return err
	}
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	for _, f := range b.zr.File {
		if f.Name == "manifest.json" || f.FileInfo().IsDir() {
			continue
		}
		if !safeName(f.Name) {
			return fmt.Errorf("unsafe path in backup: %q", f.Name)
		}
		dst := filepath.Join(dir, filepath.FromSlash(f.Name))
		if err := os.MkdirAll(filepath.Dir(dst), 0o700); err != nil {
			return err
		}
		var data []byte
		if f.Name == "config.json" {
			data = cfg
		} else {
			var err error
			if data, err = b.Read(f.Name); err != nil {
				return err
			}
		}
		if err := os.WriteFile(dst, data, 0o600); err != nil {
			return err
		}
	}
	return os.WriteFile(filepath.Join(dir, ".complete"), []byte(time.Now().UTC().Format(time.RFC3339)), 0o600)
}

// PendingDir is where a staged restore waits for the next start.
func PendingDir(dataDir string) string { return filepath.Join(dataDir, "restore-pending") }

// Replaced lists what a restore replaces in the data folder (with the database side files).
var Replaced = []string{"config.json", "guard.key", "auracore.db", "auracore.db-wal", "auracore.db-shm", "auraconnect.db", "auraconnect.db-wal",
	"auraconnect.db-shm", "matter", "matter-bridge", "modules/home/rooms", "media/media-overrides.json", "media/media-moves.json", "media/tmdb-cache.json"}

// ApplyPending moves a staged restore into place. It runs at start, before anything opens the files. What it
// replaces is kept in "before-restore-<time>" so nothing is lost. It returns whether a restore was applied.
func ApplyPending(dataDir string) (bool, error) {
	pending := PendingDir(dataDir)
	if _, err := os.Stat(filepath.Join(pending, ".complete")); err != nil {
		if _, dirErr := os.Stat(pending); dirErr == nil {
			_ = os.RemoveAll(pending) // a half-written restore: drop it
		}
		return false, nil
	}
	keep := filepath.Join(dataDir, "before-restore-"+time.Now().Format("2006-01-02-150405"))
	for _, name := range Replaced {
		src := filepath.Join(dataDir, filepath.FromSlash(name))
		if _, err := os.Lstat(src); err != nil {
			continue
		}
		dst := filepath.Join(keep, filepath.FromSlash(name))
		if err := os.MkdirAll(filepath.Dir(dst), 0o700); err != nil {
			return false, err
		}
		if err := os.Rename(src, dst); err != nil {
			return false, err
		}
	}
	err := filepath.WalkDir(pending, func(p string, d fs.DirEntry, err error) error {
		if err != nil || d.IsDir() || d.Name() == ".complete" {
			return err
		}
		rel, _ := filepath.Rel(pending, p)
		dst := filepath.Join(dataDir, rel)
		if err := os.MkdirAll(filepath.Dir(dst), 0o700); err != nil {
			return err
		}
		return os.Rename(p, dst)
	})
	if err != nil {
		return false, err
	}
	return true, os.RemoveAll(pending)
}

// EncodeKey / DecodeKey store a derived key and salt in the settings (for automatic backups).
func EncodeKey(b []byte) string { return base64.StdEncoding.EncodeToString(b) }

func DecodeKey(s string) []byte { b, _ := base64.StdEncoding.DecodeString(s); return b }
