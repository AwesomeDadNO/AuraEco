package config

import (
	"os"
	"path/filepath"
	"testing"
)

func TestAuraGuardDefaultAndOptOut(t *testing.T) {
	for _, fixture := range []struct {
		name, json string
		want       bool
	}{
		{"fresh", "", true}, {"legacy", "{}", true}, {"disabled", `{"security":{"auraguard_enabled":false}}`, false},
	} {
		t.Run(fixture.name, func(t *testing.T) {
			path := filepath.Join(t.TempDir(), "settings.json")
			if fixture.json != "" {
				if err := os.WriteFile(path, []byte(fixture.json), 0600); err != nil {
					t.Fatal(err)
				}
			}
			store, err := Open(path)
			if err != nil {
				t.Fatal(err)
			}
			if store.Get().Security.UsesAuraGuard() != fixture.want {
				t.Fatal("unexpected AuraGuard preference")
			}
		})
	}
}
