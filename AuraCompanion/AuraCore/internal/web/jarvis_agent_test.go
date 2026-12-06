package web

import (
	"bufio"
	"context"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/jarvis"
	"github.com/coder/websocket"
	"github.com/coder/websocket/wsjson"
)

func TestJarvisStreamAndTerminal(t *testing.T) {
	s, _ := securityServer(t)
	agent, err := jarvis.OpenAgent(filepath.Join(t.TempDir(), "agent"), t.TempDir(), "http://127.0.0.1:11434", "test")
	if err != nil {
		t.Fatal(err)
	}
	defer agent.Close()
	s.AttachJarvisAgent(agent)
	handler := s.Handler()
	for _, path := range []string{"/api/v1/jarvis/stream", "/api/v1/jarvis/terminal"} {
		w := send(handler, "GET", path, "192.168.1.8:5000", "192.168.1.2:8989", "")
		if w.Code != http.StatusUnauthorized {
			t.Fatalf("%s: expected 401, got %d", path, w.Code)
		}
	}
	srv := httptest.NewServer(handler)
	defer srv.Close()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	request, err := http.NewRequestWithContext(ctx, "GET", srv.URL+"/api/v1/jarvis/stream", nil)
	if err != nil {
		t.Fatal(err)
	}
	response, err := srv.Client().Do(request)
	if err != nil {
		t.Fatal(err)
	}
	defer response.Body.Close()
	line, err := bufio.NewReader(response.Body).ReadString('\n')
	if err != nil || !strings.Contains(line, `"state":"idle"`) {
		t.Fatalf("unexpected SSE: %q, %v", line, err)
	}
	endpoint := "ws" + strings.TrimPrefix(srv.URL, "http") + "/api/v1/jarvis/terminal"
	conn, _, err := websocket.Dial(ctx, endpoint, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.CloseNow()
	if err := wsjson.Write(ctx, conn, map[string]string{"message": "/rule Quiet after eight."}); err != nil {
		t.Fatal(err)
	}
	var result map[string]string
	if err := wsjson.Read(ctx, conn, &result); err != nil || result["reply"] != "Saved locally." {
		t.Fatalf("unexpected reply: %v, %v", result, err)
	}
}
