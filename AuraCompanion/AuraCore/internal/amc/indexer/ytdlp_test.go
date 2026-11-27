package indexer

import (
	"context"
	"testing"
)

func TestNewYtDlpDefaults(t *testing.T) {
	y := NewYtDlp("", "", "")
	if y.BinaryPath != "yt-dlp" {
		t.Errorf("expected default BinaryPath 'yt-dlp', got '%s'", y.BinaryPath)
	}
	if y.AudioFormat != "mp3" {
		t.Errorf("expected default AudioFormat 'mp3', got '%s'", y.AudioFormat)
	}
	if y.Name() != "YouTube" {
		t.Errorf("expected Name() 'YouTube', got '%s'", y.Name())
	}
}

func TestYtDlpMagnet(t *testing.T) {
	y := NewYtDlp("yt-dlp", "mp3", "")
	rel := Release{
		DownloadURL: "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
	}
	mag, err := y.Magnet(context.Background(), rel)
	if err != nil {
		t.Fatalf("unexpected Magnet error: %v", err)
	}
	if mag == "" {
		t.Error("expected non-empty magnet string")
	}
}

func TestYouTubeDownloadRealVEVO(t *testing.T) {
	y := NewYtDlp("", "mp3", "")
	tmpDir := t.TempDir()
	out, err := y.DownloadAudio(context.Background(), "https://www.youtube.com/watch?v=L3wKzyIN1yk", tmpDir)
	if err != nil {
		t.Fatalf("DownloadAudio error: %v", err)
	}
	if out != tmpDir {
		t.Errorf("expected out dir %s, got %s", tmpDir, out)
	}
}
