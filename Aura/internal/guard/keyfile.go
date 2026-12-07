package guard

import (
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
)

// KeyFile is the name of AuraGuard's key in the data folder. On Windows it is protected with the Windows
// account AuraCore runs as (DPAPI), so a copy of the folder on another machine or account cannot use it.
// Elsewhere it is a file only that account may read.
const KeyFile = "guard.key"

const wrapNone = "none"

type keyRecord struct {
	V    int    `json:"v"`
	Wrap string `json:"wrap"` // "none", or how the key is protected ("dpapi")
	Key  string `json:"key"`
}

func encodeKeyFile(raw []byte, wrap string, stored []byte) ([]byte, error) {
	return json.MarshalIndent(keyRecord{V: 1, Wrap: wrap, Key: base64.StdEncoding.EncodeToString(stored)}, "", "  ")
}

// loadKey reads the key, or makes one on first start. A key restored from a backup (not protected) is
// protected again for this machine.
func loadKey(dataDir string) ([]byte, error) {
	path := filepath.Join(dataDir, KeyFile)
	b, err := os.ReadFile(path)
	if errors.Is(err, fs.ErrNotExist) {
		key := make([]byte, 32)
		if _, err := rand.Read(key); err != nil {
			return nil, err
		}
		return key, saveKey(path, key)
	}
	if err != nil {
		return nil, err
	}
	var rec keyRecord
	if err := json.Unmarshal(b, &rec); err != nil || rec.V != 1 {
		return nil, fmt.Errorf("AuraGuard: %s is damaged", path)
	}
	stored, err := base64.StdEncoding.DecodeString(rec.Key)
	if err != nil {
		return nil, fmt.Errorf("AuraGuard: %s is damaged", path)
	}
	key := stored
	switch {
	case rec.Wrap == protectName:
		if key, err = unprotect(stored); err != nil {
			return nil, fmt.Errorf("AuraGuard: the key cannot be opened by this Windows account: %w", err)
		}
	case rec.Wrap == wrapNone: // restored from a backup: protect it for this machine
		if err := saveKey(path, key); err != nil {
			return nil, err
		}
	default:
		return nil, fmt.Errorf("AuraGuard: %s is protected with %q, which this system cannot open", path, rec.Wrap)
	}
	if len(key) != 32 {
		return nil, fmt.Errorf("AuraGuard: %s is damaged", path)
	}
	return key, nil
}

func saveKey(path string, key []byte) error {
	stored, err := protect(key)
	if err != nil {
		return err
	}
	b, err := encodeKeyFile(key, protectName, stored)
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(filepath.Dir(path), ".guard-*.key")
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
	return os.Rename(tmp.Name(), path)
}

// KeyProtection says how the key is protected on this system: "dpapi" (the Windows account) or "file" (file
// permissions only, so anyone who can read AuraCore's data folder as that account can read it).
func KeyProtection() string {
	if protectName == wrapNone {
		return "file"
	}
	return protectName
}
