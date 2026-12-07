package web

import (
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"testing"
	"time"
)

func TestGuardedMediaContinuationIsBoundToDeviceProfilePathAndExpiry(t *testing.T) {
	s, _ := securityServer(t)
	if _, err := s.store.Update(func(c *config.Config) error { c.URLSecret = "test-media-continuation-secret"; return nil }); err != nil {
		t.Fatal(err)
	}
	path := "/api/v1/media/stream/file-1"
	lease := s.mediaContinuation(path, "device-1", "child", time.Now().Add(time.Hour).Unix())
	if !s.verifyMediaContinuation(lease, path, "device-1", "child") {
		t.Fatal("valid continuation rejected")
	}
	for _, scope := range [][3]string{{path, "device-2", "child"}, {path, "device-1", "adult"}, {"/api/v1/media/stream/file-2", "device-1", "child"}} {
		if s.verifyMediaContinuation(lease, scope[0], scope[1], scope[2]) {
			t.Fatal("continuation escaped its scope")
		}
	}
	expired := s.mediaContinuation(path, "device-1", "child", time.Now().Add(-time.Second).Unix())
	if s.verifyMediaContinuation(expired, path, "device-1", "child") {
		t.Fatal("expired continuation accepted")
	}
}
