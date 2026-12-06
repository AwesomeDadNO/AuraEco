package web

import (
	"net/http"
	"testing"
)

func TestJarvisAdministrationIsNotExposedToUnpairedClients(t *testing.T) {
	s, _ := securityServer(t)
	mux := http.NewServeMux()
	mux.Handle("GET /api/v1/jarvis", s.requireAdmin(s.getJarvis))
	mux.Handle("POST /api/v1/jarvis", s.requireAdmin(s.controlJarvis))
	for _, method := range []string{"GET", "POST"} {
		w := send(mux, method, "/api/v1/jarvis", "192.168.1.50:1000", "core.local", "{}")
		if w.Code != http.StatusUnauthorized {
			t.Fatalf("%s leaked Jarvis: %d", method, w.Code)
		}
	}
	w := send(mux, "GET", "/api/v1/jarvis", "127.0.0.1:1000", "localhost", "")
	if w.Code != http.StatusOK {
		t.Fatalf("local status unavailable: %d", w.Code)
	}
}
