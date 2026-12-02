package web

import (
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestMusicRoutesFollowTheModuleSwitch(t *testing.T) {
	on := true
	mux := http.NewServeMux()
	g := gatedMux{mux, func() bool { return on }}
	g.HandleFunc("GET /api/library", func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(http.StatusOK) })
	get := func() int {
		rec := httptest.NewRecorder()
		mux.ServeHTTP(rec, httptest.NewRequest("GET", "/api/library", nil))
		return rec.Code
	}
	if c := get(); c != http.StatusOK {
		t.Fatalf("module on: %d", c)
	}
	on = false
	if c := get(); c != http.StatusNotFound {
		t.Fatalf("module off: %d, want 404", c)
	}
}
