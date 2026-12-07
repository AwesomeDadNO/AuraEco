package library

import (
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestIndexListsSearchesAndOpensMusicByOpaqueID(t *testing.T) {
	root := t.TempDir()
	trackPath := filepath.Join(root, "Nina Simone", "Pastel Blues", "01 - Sinnerman.mp3")
	if err := os.MkdirAll(filepath.Dir(trackPath), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(trackPath, []byte("0123456789"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(root, "notes.txt"), []byte("not music"), 0o644); err != nil {
		t.Fatal(err)
	}

	idx, err := Scan(root)
	if err != nil {
		t.Fatal(err)
	}
	tracks := idx.Tracks()
	if len(tracks) != 1 {
		t.Fatalf("tracks = %+v", tracks)
	}
	track := tracks[0]
	if track.ID == "" || strings.Contains(track.ID, "Nina") || strings.Contains(track.ID, "/") {
		t.Fatalf("ID is not opaque: %q", track.ID)
	}
	if track.Title != "Sinnerman" || track.Artist != "Nina Simone" || track.Album != "Pastel Blues" || track.Size != 10 {
		t.Fatalf("track = %+v", track)
	}
	if got := idx.Search("simone"); len(got) != 1 || got[0].ID != track.ID {
		t.Fatalf("search = %+v", got)
	}

	f, opened, err := idx.Open(track.ID)
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	body, _ := io.ReadAll(f)
	if opened.ID != track.ID || string(body) != "0123456789" {
		t.Fatalf("opened = %+v body = %q", opened, body)
	}
	if _, _, err := idx.Open("../../etc/passwd"); !os.IsNotExist(err) {
		t.Fatalf("arbitrary ID error = %v", err)
	}
}

func TestScanSkipsSymlinksThatCouldEscapeMusicDir(t *testing.T) {
	root := t.TempDir()
	outside := filepath.Join(t.TempDir(), "secret.mp3")
	if err := os.WriteFile(outside, []byte("secret"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(outside, filepath.Join(root, "escape.mp3")); err != nil {
		t.Fatal(err)
	}

	idx, err := Scan(root)
	if err != nil {
		t.Fatal(err)
	}
	if got := idx.Tracks(); len(got) != 0 {
		t.Fatalf("symlink was indexed: %+v", got)
	}
}
