package web

import (
	"path/filepath"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/aurasync"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// Every module on at once, as on a real AuraCore: two parts registering the same address make Go's router
// panic at start, and AuraCore stops before it serves anything (1.0.40: the event log and AMC's events).
func TestAllRoutesTogether(t *testing.T) {
	s, _ := securityServer(t)
	_, _ = s.store.Update(func(c *config.Config) error {
		c.AMC.Enabled, c.AuraSync.Enabled, c.MediaManager.Enabled = true, true, true
		return nil
	})
	sync, err := aurasync.New(filepath.Join(t.TempDir(), "sync.db"), func() aurasync.Config { return aurasync.Config{Enabled: true} },
		func(string) (string, bool) { return "", false })
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { sync.Close() })
	s.AuraSync = sync
	s.AMC = amc.New(s.store, t.TempDir(), "test")
	defer func() {
		if r := recover(); r != nil {
			t.Fatalf("AuraCore would stop at start: %v", r)
		}
	}()
	s.Handler()
}
