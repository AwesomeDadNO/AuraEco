package main

import (
	"os"
	"path/filepath"
	"runtime"
	"testing"

	"auraguard"
)

func TestOpenIntelDBCreatesPrivateDatabase(t *testing.T) {
	data := filepath.Join(t.TempDir(), "jarvis")
	db, err := openIntelDB(data)
	if err != nil {
		t.Fatal(err)
	}
	if err := db.Close(); err != nil {
		t.Fatal(err)
	}
	info, err := os.Stat(filepath.Join(data, "assistant.sqlite"))
	if err != nil {
		t.Fatal(err)
	}
	if runtime.GOOS == "windows" {
		if err := auraguard.PrivatePath(filepath.Join(data, "assistant.sqlite"), info); err != nil {
			t.Fatalf("database ACL is not private: %v", err)
		}
		dirInfo, err := os.Stat(data)
		if err != nil {
			t.Fatal(err)
		}
		if err := auraguard.PrivatePath(data, dirInfo); err != nil {
			t.Fatalf("database directory ACL is not private: %v", err)
		}
	} else if info.Mode().Perm()&0077 != 0 {
		t.Fatalf("database is accessible to other users: %v", info.Mode().Perm())
	}
}

func TestOpenIntelDBRejectsSymlinkDatabase(t *testing.T) {
	data := filepath.Join(t.TempDir(), "jarvis")
	if err := os.Mkdir(data, 0700); err != nil {
		t.Fatal(err)
	}
	external := filepath.Join(t.TempDir(), "outside.sqlite")
	if err := os.WriteFile(external, []byte("private"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(external, filepath.Join(data, "assistant.sqlite")); err != nil {
		t.Skipf("symlink unavailable: %v", err)
	}
	if db, err := openIntelDB(data); err == nil {
		db.Close()
		t.Fatal("symlink database accepted")
	}
}
