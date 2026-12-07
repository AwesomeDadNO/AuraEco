package web

import (
	"testing"
	"time"
)

func TestFailedTailnetProvisioningDoesNotBlockTwoMinutesOrOverwriteNewerAttempt(t *testing.T) {
	reserved := time.Now()
	state := tailnetState{asked: map[string]time.Time{"phone": reserved, "tv": reserved}}
	state.failedAttempt("phone", reserved)
	wait := 2*time.Minute - time.Since(state.asked["phone"])
	if wait < 4*time.Second || wait > 5*time.Second {
		t.Fatalf("failed key retry wait %s", wait)
	}
	if !state.asked["tv"].Equal(reserved) {
		t.Fatal("other device changed")
	}
	newer := time.Now()
	state.asked["phone"] = newer
	state.failedAttempt("phone", reserved)
	if !state.asked["phone"].Equal(newer) {
		t.Fatal("older failure overwrote a newer request")
	}
}
