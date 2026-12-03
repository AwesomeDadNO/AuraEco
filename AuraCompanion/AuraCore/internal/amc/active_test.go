package amc

import (
	"context"
	"sync/atomic"
	"testing"
	"time"
)

func TestLibraryFollowsTheModuleSwitch(t *testing.T) {
	var on atomic.Bool
	var running, starts atomic.Int32
	s := &Service{Active: on.Load, activeCheck: 5 * time.Millisecond}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() {
		s.followActive(ctx, func(c context.Context) {
			starts.Add(1)
			running.Add(1)
			<-c.Done()
			running.Add(-1)
		})
		close(done)
	}()
	wait := func(what string, ok func() bool) {
		t.Helper()
		for end := time.Now().Add(2 * time.Second); !ok(); {
			if time.Now().After(end) {
				t.Fatal(what)
			}
			time.Sleep(2 * time.Millisecond)
		}
	}
	time.Sleep(30 * time.Millisecond)
	if starts.Load() != 0 {
		t.Fatal("the library ran while music was off")
	}
	on.Store(true)
	wait("did not start when switched on", func() bool { return running.Load() == 1 })
	on.Store(false)
	wait("did not stop when switched off", func() bool { return running.Load() == 0 })
	on.Store(true)
	wait("did not start again", func() bool { return running.Load() == 1 && starts.Load() == 2 })
	cancel()
	<-done
	wait("still running after AuraCore stopped", func() bool { return running.Load() == 0 })
}
