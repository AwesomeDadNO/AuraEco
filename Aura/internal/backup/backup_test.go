package backup

import (
	"bytes"
	"os"
	"path/filepath"
	"testing"
)

func TestRoundTrip(t *testing.T) {
	src := t.TempDir()
	_ = os.MkdirAll(filepath.Join(src, "matter", "a"), 0o700)
	_ = os.WriteFile(filepath.Join(src, "matter", "a", "fabric"), []byte("fabric"), 0o600)
	_ = os.WriteFile(filepath.Join(src, "notes.json"), []byte(`{"x":1}`), 0o600)
	salt := NewSalt()
	key, err := DeriveKey("correct horse", salt)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := DeriveKey("short", salt); err == nil {
		t.Fatal("short password accepted")
	}
	var buf bytes.Buffer
	items := []Item{
		{Name: "config.json", Data: []byte(`{"server_name":"Old"}`)},
		{Name: "media/notes.json", File: filepath.Join(src, "notes.json")},
		{Name: "missing.json", File: filepath.Join(src, "nope.json")},
		{Name: "matter", Dir: filepath.Join(src, "matter")},
		{Name: "auracore.db", Make: func(dst string) error { return os.WriteFile(dst, []byte("db"), 0o600) }},
	}
	m, err := Create(&buf, Manifest{ServerName: "Old"}, items, key, salt)
	if err != nil {
		t.Fatal(err)
	}
	if len(m.Files) != 5 { // config, notes, matter/a/fabric, db, manifest
		t.Fatalf("files: %v", m.Files)
	}
	if bytes.Contains(buf.Bytes(), []byte("server_name")) {
		t.Fatal("the backup is not encrypted")
	}
	if _, err := Open(buf.Bytes(), "wrong password"); err != ErrPassword {
		t.Fatalf("wrong password: %v", err)
	}
	damaged := bytes.Clone(buf.Bytes())
	damaged[len(damaged)-5] ^= 1
	if _, err := Open(damaged, "correct horse"); err != ErrPassword {
		t.Fatalf("damaged file: %v", err)
	}
	b, err := Open(buf.Bytes(), "correct horse")
	if err != nil || b.Manifest.ServerName != "Old" {
		t.Fatalf("open: %v %+v", err, b)
	}

	// Restore into a data folder that already has files: they are kept aside, the backup goes in place.
	data := t.TempDir()
	_ = os.WriteFile(filepath.Join(data, "config.json"), []byte(`{"server_name":"Current"}`), 0o600)
	_ = os.WriteFile(filepath.Join(data, "auracore.db-wal"), []byte("stale wal"), 0o600)
	_ = os.WriteFile(filepath.Join(data, "keep.txt"), []byte("untouched"), 0o600)
	if err := b.Stage(PendingDir(data), []byte(`{"server_name":"Restored"}`)); err != nil {
		t.Fatal(err)
	}
	applied, err := ApplyPending(data)
	if err != nil || !applied {
		t.Fatalf("apply: %v %v", applied, err)
	}
	read := func(p string) string { b, _ := os.ReadFile(filepath.Join(data, p)); return string(b) }
	if read("config.json") != `{"server_name":"Restored"}` || read("auracore.db") != "db" || read("matter/a/fabric") != "fabric" ||
		read("media/notes.json") != `{"x":1}` || read("keep.txt") != "untouched" || read("auracore.db-wal") != "" {
		t.Fatal("restored files are wrong")
	}
	kept, _ := filepath.Glob(filepath.Join(data, "before-restore-*", "config.json"))
	if len(kept) != 1 {
		t.Fatal("the replaced settings were not kept")
	}
	if b, _ := os.ReadFile(kept[0]); string(b) != `{"server_name":"Current"}` {
		t.Fatal("kept the wrong settings")
	}
	if again, _ := ApplyPending(data); again {
		t.Fatal("applied twice")
	}
}

func TestSafeNames(t *testing.T) {
	for _, n := range []string{"../x", "a/../../x", "/etc/passwd", `a\b`, ".."} {
		if safeName(n) {
			t.Errorf("%q accepted", n)
		}
	}
	for _, n := range []string{"config.json", "matter/a/b"} {
		if !safeName(n) {
			t.Errorf("%q rejected", n)
		}
	}
}
