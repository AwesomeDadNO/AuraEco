package liveguard

import "testing"

func TestSupportedBoxRoutesKeepExplicitBoundaries(t *testing.T) {
	allowed := [][2]string{
		{"GET", "/api/v1/link/me"}, {"DELETE", "/api/v1/link/me"}, {"GET", "/api/v1/link/devices"},
		{"POST", "/api/v1/link/invite"}, {"POST", "/api/v1/link/apps"}, {"POST", "/api/v1/tailnet/join"},
		{"GET", "/api/v1/link/maintenance"}, {"GET", "/api/v1/link/maintenance/errors"}, {"POST", "/api/v1/link/maintenance/backup"}, {"POST", "/api/v1/link/maintenance/restart"},
		{"GET", "/api/auraconnect/snapshot"}, {"POST", "/api/auraconnect/snapshot"}, {"POST", "/api/auraconnect/dispatch"}, {"GET", "/api/auraconnect/stream"},
		{"GET", "/api/v1/home"}, {"GET", "/api/v1/home/events"}, {"POST", "/api/v1/home/action"},
		{"GET", "/api/v1/profiles"}, {"POST", "/api/v1/profiles"}, {"PUT", "/api/v1/profiles/child"}, {"PUT", "/api/v1/profiles/child/tmdb_rules"},
		{"GET", "/api/v1/media/movies"}, {"HEAD", "/api/v1/media/stream/movie-1"},
	}
	for _, route := range allowed {
		if !deviceRouteAllowed(route[0], route[1]) {
			t.Errorf("unsupported Box route: %s %s", route[0], route[1])
		}
	}
	denied := [][2]string{{"GET", "/api/v1/settings"}, {"POST", "/api/v1/admin/server/restart"}, {"PUT", "/api/v1/home/config"}, {"PUT", "/api/v1/profiles/%63hild"}, {"PUT", "/api/v1/profiles/child/tmdb_rules/extra"}, {"POST", "/api/v1/photos"}, {"DELETE", "/api/v1/link/devices/other"}, {"HEAD", "/api/v1/profiles"}}
	for _, route := range denied {
		if deviceRouteAllowed(route[0], route[1]) {
			t.Errorf("unexpected route: %s %s", route[0], route[1])
		}
	}
}

func TestLibraryFileDetailsAreReadOnlyAndConfined(t *testing.T) {
	if !deviceRouteAllowed("GET", "/api/v1/media/files/file-123") {
		t.Fatal("paired library clients must be able to fetch a playable file")
	}
	for _, r := range [][2]string{{"PUT", "/api/v1/media/files/file-123"}, {"DELETE", "/api/v1/media/files/file-123/correction"}, {"GET", "/api/v1/media/files/../settings"}, {"GET", "/api/v1/media/files/file-123/extra"}, {"GET", "/api/v1/media/files/%2e%2e"}} {
		if deviceRouteAllowed(r[0], r[1]) {
			t.Errorf("unexpected access: %s %s", r[0], r[1])
		}
	}
}
