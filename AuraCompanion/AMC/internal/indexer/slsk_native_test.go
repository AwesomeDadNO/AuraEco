package indexer

import (
	"testing"
)

func TestSoulseekNativeName(t *testing.T) {
	s := NewSoulseekNative()
	if s.Name() != "Soulseek" {
		t.Errorf("expected Name() 'Soulseek', got '%s'", s.Name())
	}
}
