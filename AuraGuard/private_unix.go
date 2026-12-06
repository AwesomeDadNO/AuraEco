//go:build !windows

package auraguard

import (
	"errors"
	"os"
	"path/filepath"
)

func PrivatePath(path string, info os.FileInfo) error {
	if info.Mode().Perm()&0077 != 0 {
		return errors.New("AuraGuard path must be private")
	}
	return nil
}

func ProtectPrivateDirectory(path string) error {
	info, err := os.Lstat(path)
	if err != nil {
		return err
	}
	if !info.IsDir() {
		return errors.New("AuraGuard expected a private directory")
	}
	return PrivatePath(path, info)
}

func ReplacePrivateFile(staged, target string) error {
	if err := os.Rename(staged, target); err != nil {
		return err
	}
	dir, err := os.Open(filepath.Dir(target))
	if err != nil {
		return err
	}
	defer dir.Close()
	return dir.Sync()
}
