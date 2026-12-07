package web

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestSiblingRegistrationRejectsOrdinaryTransport(t *testing.T) {
	request := httptest.NewRequest(http.MethodPost, "https://100.90.80.70/api/v1/link/apps", strings.NewReader(`{"application":"auraamp","device_id":"amp","name":"Amp"}`))
	request.Header.Set("Authorization", "Bearer unverified")
	request.RemoteAddr = "100.64.10.20:12345"
	response := httptest.NewRecorder()
	(&Server{}).registerSiblingApp(response, request)
	if response.Code != http.StatusForbidden {
		t.Fatalf("ordinary HTTPS/tailnet identity returned %d, want 403", response.Code)
	}
}
