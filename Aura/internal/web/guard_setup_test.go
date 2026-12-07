package web

import (
	"net/http/httptest"
	"strings"
	"testing"
)

func TestAutomaticGuardSetupIsDeviceScopedAndProtected(t *testing.T) {
	_, h, _, token := connectServer(t)
	cases := []struct {
		name, method, scheme, path, body, token string
		want                                    int
	}{
		{"no credential", "POST", "https", "/api/v1/link/auraguard/enroll", "{}", "", 401},
		{"plaintext offer", "POST", "http", "/api/v1/link/auraguard/enroll", "{}", token, 426},
		{"service not ready", "POST", "https", "/api/v1/link/auraguard/enroll", "{}", token, 503},
		{"cannot select another device", "POST", "https", "/api/v1/link/auraguard/enroll", `{"device_id":"tv-1"}`, token, 400},
		{"bearer cannot disable Guard", "PUT", "https", "/api/v1/link/auraguard", `{"enabled":false}`, token, 403},
		{"security status", "GET", "https", "/api/v1/link/auraguard", "", token, 200},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			r := httptest.NewRequest(tc.method, tc.scheme+"://core.local"+tc.path, strings.NewReader(tc.body))
			r.RemoteAddr = "192.168.1.20:5000"
			if tc.token != "" {
				r.Header.Set("Authorization", "Bearer "+tc.token)
			}
			w := httptest.NewRecorder()
			h.ServeHTTP(w, r)
			if w.Code != tc.want {
				t.Fatalf("got %d, want %d: %s", w.Code, tc.want, w.Body.String())
			}
		})
	}
}
