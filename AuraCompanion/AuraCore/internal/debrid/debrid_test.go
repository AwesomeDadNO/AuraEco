package debrid

import (
	"testing"
)

func TestAllProvidersCount(t *testing.T) {
	providers := All(nil)
	if len(providers) != 4 {
		t.Errorf("expected 4 debrid providers, got %d", len(providers))
	}
	ids := map[string]bool{}
	for _, p := range providers {
		ids[p.ID()] = true
	}
	for _, expected := range []string{"torbox", "realdebrid", "alldebrid", "premiumize"} {
		if !ids[expected] {
			t.Errorf("missing debrid provider: %s", expected)
		}
	}
}
