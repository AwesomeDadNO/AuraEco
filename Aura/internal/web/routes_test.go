package web

import (
	"path/filepath"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/amc"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auraconnect"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// Every module on at once, as on a real AuraCore: two parts registering the same address make Go's router
// panic at start, and AuraCore stops before it serves anything.
func TestAllRoutesTogether(t *testing.T) {
	s, _ := securityServer(t)
	_, _ = s.store.Update(func(c *config.Config) error {
		c.AMC.Enabled, c.MediaManager.Enabled = true, true
		return nil
	})
	acStore, err := auraconnect.Open(filepath.Join(t.TempDir(), "auraconnect.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { acStore.Close() })
	s.AuraConnect = auraconnect.NewHub(acStore)
	s.AMC = amc.New(s.store, t.TempDir(), "test")
	defer func() {
		if r := recover(); r != nil {
			t.Fatalf("AuraCore would stop at start: %v", r)
		}
	}()
	s.Handler()
}
