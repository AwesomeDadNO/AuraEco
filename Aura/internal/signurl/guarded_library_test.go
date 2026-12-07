package signurl

import (
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

func TestGuardedLibraryLinkIsBoundToDeviceAndResource(t *testing.T) {
	store, err := config.Open(filepath.Join(t.TempDir(), "core.json"))
	if err != nil {
		t.Fatal(err)
	}
	signer := For(store, "first")
	const track = "/api/library/stream/example"
	link := signer.GuardedLibraryURL(track)
	for _, tc := range []struct {
		name, path, device string
		want               bool
	}{
		{"same-device", link, "first", true},
		{"alias", strings.Replace(link, "/api/", "/api/v1/", 1), "first", true},
		{"other-device", link, "second", false},
		{"other-track", strings.Replace(link, "example", "different", 1), "first", false},
		{"legacy-link", signer.URL(track), "first", false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			request := httptest.NewRequest("GET", tc.path, nil)
			if VerifyGuardedLibrary(store, request, tc.device) != tc.want {
				t.Fatal("unexpected guarded access result")
			}
		})
	}
	if _, ok := Verify(store, httptest.NewRequest("GET", link, nil)); ok {
		t.Fatal("AuraGuard link was accepted on the standard transport")
	}
}
