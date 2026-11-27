package stream

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"fmt"
	"log"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"time"
)

// Runtime owns the bundled AuraStreams process. The runtime lives beside the
// AuraCore executable (or in the macOS app's Resources directory), so admins
// do not need to install Node, Docker, or a separate server.
type Runtime struct {
	mu      sync.RWMutex
	cmd     *exec.Cmd
	baseURL string
	state   string
	logf    func(string, ...any)
}

func NewRuntime(logf func(string, ...any)) *Runtime {
	if logf == nil {
		logf = log.Printf
	}
	return &Runtime{state: "not bundled", logf: logf}
}

func (r *Runtime) Start(ctx context.Context, appDataDir string) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.cmd != nil {
		return nil
	}

	root, err := runtimeRoot()
	if err != nil {
		r.state = "not bundled"
		return nil
	}
	nodeName := "node"
	if runtime.GOOS == "windows" {
		nodeName = "node.exe"
	}
	nodePath := filepath.Join(root, nodeName)
	serverPath := filepath.Join(root, "packages", "server", "dist", "server.js")
	if !isFile(nodePath) || !isFile(serverPath) {
		r.state = "not bundled"
		return nil
	}

	port, err := unusedLoopbackPort()
	if err != nil {
		return fmt.Errorf("AuraStreams local port: %w", err)
	}
	dataDir := filepath.Join(appDataDir, "aurastreams")
	if err := os.MkdirAll(filepath.Join(dataDir, "data"), 0o700); err != nil {
		return fmt.Errorf("AuraStreams data directory: %w", err)
	}
	secret, err := runtimeSecret(filepath.Join(dataDir, "runtime-secret"))
	if err != nil {
		return fmt.Errorf("AuraStreams secret: %w", err)
	}

	cmd := exec.CommandContext(ctx, nodePath, "--max-semi-space-size=8", serverPath)
	cmd.Dir = dataDir
	cmd.Env = replaceEnv(os.Environ(), map[string]string{
		"NODE_ENV":       "production",
		"PORT":           fmt.Sprint(port),
		"BASE_URL":       fmt.Sprintf("http://127.0.0.1:%d", port),
		"INTERNAL_URL":   fmt.Sprintf("http://127.0.0.1:%d", port),
		"DATABASE_URI":   "sqlite://./aiostreams.db",
		"DISK_CACHE_DIR": "./cache",
		"SECRET_KEY":     secret,
	})
	cmd.Stdout = logWriter{logf: r.logf, prefix: "AuraStreams: "}
	cmd.Stderr = logWriter{logf: r.logf, prefix: "AuraStreams: "}
	if err := cmd.Start(); err != nil {
		return fmt.Errorf("start AuraStreams: %w", err)
	}
	r.cmd = cmd
	r.baseURL = fmt.Sprintf("http://127.0.0.1:%d", port)
	r.state = "starting"
	go func() {
		waitErr := cmd.Wait()
		r.mu.Lock()
		defer r.mu.Unlock()
		if r.cmd == cmd {
			r.cmd = nil
			r.baseURL = ""
			if waitErr != nil {
				r.state = "stopped"
				r.logf("AuraStreams stopped: %v", waitErr)
			} else {
				r.state = "stopped"
			}
		}
	}()

	go r.awaitHealth(ctx, cmd)
	return nil
}

func (r *Runtime) Stop() {
	r.mu.Lock()
	cmd := r.cmd
	r.state = "stopping"
	r.mu.Unlock()
	if cmd == nil || cmd.Process == nil {
		return
	}
	_ = cmd.Process.Kill()
}

func (r *Runtime) URL() string {
	r.mu.RLock()
	defer r.mu.RUnlock()
	return r.baseURL
}

func (r *Runtime) Status() (string, string) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	return r.state, r.baseURL
}

func (r *Runtime) awaitHealth(ctx context.Context, cmd *exec.Cmd) {
	client := &http.Client{Timeout: 800 * time.Millisecond}
	ticker := time.NewTicker(500 * time.Millisecond)
	defer ticker.Stop()
	deadline := time.NewTimer(45 * time.Second)
	defer deadline.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-deadline.C:
			r.logf("AuraStreams did not become ready within 45 seconds")
			return
		case <-ticker.C:
			r.mu.RLock()
			base := r.baseURL
			alive := r.cmd == cmd
			r.mu.RUnlock()
			if !alive {
				return
			}
			resp, err := client.Get(base + "/api/v1/health")
			if err == nil {
				resp.Body.Close()
				if resp.StatusCode < 500 {
					r.mu.Lock()
					if r.cmd == cmd {
						r.state = "ready"
					}
					r.mu.Unlock()
					return
				}
			}
		}
	}
}

func runtimeRoot() (string, error) {
	exe, err := os.Executable()
	if err != nil {
		return "", err
	}
	dir, _ := filepath.Abs(filepath.Dir(exe))
	candidates := []string{filepath.Join(dir, "aurastreams")}
	if runtime.GOOS == "darwin" {
		candidates = append(candidates, filepath.Join(dir, "..", "Resources", "aurastreams"))
	}
	if runtime.GOOS == "linux" {
		candidates = append(candidates, "/usr/lib/auracore/aurastreams", "/usr/local/lib/auracore/aurastreams")
	}
	for _, candidate := range candidates {
		if isFile(filepath.Join(candidate, "packages", "server", "dist", "server.js")) {
			return filepath.Clean(candidate), nil
		}
	}
	return "", fmt.Errorf("bundled AuraStreams runtime not found")
}

func runtimeSecret(path string) (string, error) {
	if b, err := os.ReadFile(path); err == nil {
		secret := strings.TrimSpace(string(b))
		if len(secret) == 64 {
			return secret, nil
		}
	}
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		return "", err
	}
	secret := hex.EncodeToString(b)
	if err := os.WriteFile(path, []byte(secret+"\n"), 0o600); err != nil {
		return "", err
	}
	return secret, nil
}

func unusedLoopbackPort() (int, error) {
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return 0, err
	}
	defer listener.Close()
	return listener.Addr().(*net.TCPAddr).Port, nil
}

func isFile(path string) bool {
	info, err := os.Stat(path)
	return err == nil && !info.IsDir()
}

func replaceEnv(env []string, updates map[string]string) []string {
	result := make([]string, 0, len(env)+len(updates))
	for _, entry := range env {
		key, _, _ := strings.Cut(entry, "=")
		if _, replaced := updates[key]; !replaced {
			result = append(result, entry)
		}
	}
	for key, value := range updates {
		result = append(result, key+"="+value)
	}
	return result
}

type logWriter struct {
	logf   func(string, ...any)
	prefix string
}

func (w logWriter) Write(p []byte) (int, error) {
	line := strings.TrimSpace(string(p))
	if line != "" {
		w.logf("%s%s", w.prefix, line)
	}
	return len(p), nil
}
