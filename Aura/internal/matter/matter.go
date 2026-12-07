// Package matter runs AuraCore's Matter controller helper (matter/aura-matter.mjs, built on matter.js)
// with the Node runtime bundled with AuraCore, keeps it running, and talks to it over
// loopback HTTP with a per-run token. It implements home.MatterBackend.
package matter

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"
)

// Helper supervises the helper process.
type Helper struct {
	logf   func(string, ...any)
	client *http.Client
	script string   // aura-matter.mjs (controller) or aura-bridge.mjs (bridge)
	data   string   // storage folder name under AuraCore's data folder
	env    []string // extra environment for the script

	mu      sync.Mutex
	state   string // off, not bundled, starting, running, error
	lastErr string
	port    int
	token   string
	cancel  context.CancelFunc
	done    chan struct{}
}

func New(logf func(string, ...any)) *Helper {
	if logf == nil {
		logf = func(string, ...any) {}
	}
	return &Helper{logf: logf, client: &http.Client{Timeout: 90 * time.Second}, state: "off", script: "aura-matter.mjs", data: "matter"}
}

// NewBridge makes the helper for AuraCore's Matter bridge (aura-bridge.mjs), which makes AuraCore's devices
// available in Google Home, Apple Home and other Matter apps.
func NewBridge(logf func(string, ...any)) *Helper {
	h := New(logf)
	h.script, h.data = "aura-bridge.mjs", "matter-bridge"
	return h
}

// Status reports the helper's state and last error.
func (h *Helper) Status() (string, string) {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.state, h.lastErr
}

// Start launches the helper (if it is bundled) and restarts it if it exits. Calling it again while it runs does nothing.
func (h *Helper) Start(appDataDir string) error {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.cancel != nil {
		return nil
	}
	nodePath, script, err := locate(h.script)
	if err != nil {
		h.state, h.lastErr = "not bundled", err.Error()
		return err
	}
	dataDir := filepath.Join(appDataDir, h.data)
	if err := os.MkdirAll(dataDir, 0o700); err != nil {
		h.state, h.lastErr = "error", err.Error()
		return err
	}
	ctx, cancel := context.WithCancel(context.Background())
	h.cancel, h.done, h.state, h.lastErr = cancel, make(chan struct{}), "starting", ""
	go h.supervise(ctx, nodePath, script, dataDir, h.done)
	return nil
}

// Stop ends the helper and waits for it to exit.
func (h *Helper) Stop() {
	h.mu.Lock()
	cancel, done := h.cancel, h.done
	h.cancel, h.done = nil, nil
	h.mu.Unlock()
	if cancel != nil {
		cancel()
		<-done
	}
	h.mu.Lock()
	h.state = "off"
	h.mu.Unlock()
}

func (h *Helper) supervise(ctx context.Context, nodePath, script, dataDir string, done chan struct{}) {
	defer close(done)
	backoff := time.Second
	for ctx.Err() == nil {
		port, err := freePort()
		if err != nil {
			h.fail(err)
			return
		}
		token := randomToken()
		cmd := exec.CommandContext(ctx, nodePath, script)
		cmd.Dir = filepath.Dir(script)
		cmd.Env = append(append(os.Environ(), h.env...), "AURA_MATTER_PORT="+fmt.Sprint(port), "AURA_MATTER_TOKEN="+token, "AURA_MATTER_DATA="+dataDir)
		cmd.Stdout, cmd.Stderr = logWriter{h.logf}, logWriter{h.logf}
		cmd.Cancel = func() error { return cmd.Process.Signal(os.Interrupt) }
		cmd.WaitDelay = 5 * time.Second
		h.mu.Lock()
		h.port, h.token, h.state = port, token, "starting"
		h.mu.Unlock()
		started := time.Now()
		if err := cmd.Start(); err != nil {
			h.fail(err)
			return
		}
		go h.watchReady(ctx, port, token)
		err = cmd.Wait()
		if ctx.Err() != nil {
			return
		}
		h.fail(fmt.Errorf("Matter helper stopped: %v", err))
		if time.Since(started) > time.Minute {
			backoff = time.Second
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(backoff):
		}
		backoff = min(backoff*2, time.Minute)
	}
}

func (h *Helper) watchReady(ctx context.Context, port int, token string) {
	for i := 0; i < 120 && ctx.Err() == nil; i++ {
		req, _ := http.NewRequestWithContext(ctx, http.MethodGet, fmt.Sprintf("http://127.0.0.1:%d/health", port), nil)
		req.Header.Set("Authorization", "Bearer "+token)
		if res, err := h.client.Do(req); err == nil {
			res.Body.Close()
			if res.StatusCode == http.StatusOK {
				h.mu.Lock()
				if h.port == port {
					h.state, h.lastErr = "running", ""
				}
				h.mu.Unlock()
				h.logf("Matter: %s ready", strings.TrimSuffix(h.script, ".mjs"))
				return
			}
		}
		time.Sleep(500 * time.Millisecond)
	}
}

func (h *Helper) fail(err error) {
	h.mu.Lock()
	h.state, h.lastErr = "error", err.Error()
	h.mu.Unlock()
	h.logf("Matter: %v", err)
}

// call sends one request to the running helper.
func (h *Helper) call(ctx context.Context, method, path string, body, out any) error {
	h.mu.Lock()
	state, port, token := h.state, h.port, h.token
	h.mu.Unlock()
	if state != "running" {
		return home.ErrMatterOff
	}
	var rd io.Reader
	if body != nil {
		b, err := json.Marshal(body)
		if err != nil {
			return err
		}
		rd = bytes.NewReader(b)
	}
	req, err := http.NewRequestWithContext(ctx, method, fmt.Sprintf("http://127.0.0.1:%d%s", port, path), rd)
	if err != nil {
		return err
	}
	req.Header.Set("Authorization", "Bearer "+token)
	req.Header.Set("Content-Type", "application/json")
	res, err := h.client.Do(req)
	if err != nil {
		return fmt.Errorf("Matter helper: %w", err)
	}
	defer res.Body.Close()
	data, _ := io.ReadAll(io.LimitReader(res.Body, 4<<20))
	if res.StatusCode != http.StatusOK {
		var e struct {
			Error string `json:"error"`
		}
		if json.Unmarshal(data, &e) == nil && e.Error != "" {
			return errors.New(e.Error)
		}
		return fmt.Errorf("Matter helper answered %d", res.StatusCode)
	}
	if out != nil {
		return json.Unmarshal(data, out)
	}
	return nil
}

func (h *Helper) Devices(ctx context.Context) ([]home.MatterDevice, error) {
	var out struct {
		Devices []home.MatterDevice `json:"devices"`
	}
	err := h.call(ctx, http.MethodGet, "/devices", nil, &out)
	return out.Devices, err
}

func (h *Helper) Commission(ctx context.Context, code string) (string, error) {
	var out struct {
		Node string `json:"node"`
	}
	err := h.call(ctx, http.MethodPost, "/commission", map[string]string{"code": code}, &out)
	return out.Node, err
}

func (h *Helper) Command(ctx context.Context, id, action string, value *float64) error {
	return h.call(ctx, http.MethodPost, "/command", map[string]any{"id": id, "action": action, "value": value}, nil)
}

func (h *Helper) Remove(ctx context.Context, node string) error {
	return h.call(ctx, http.MethodDelete, "/nodes/"+node, nil, nil)
}

// locate finds the bundled Node runtime (<root>/node/node) and the helper script. AURA_NODE and
// AURA_MATTER_DIR override both, for development.
func locate(name string) (nodePath, script string, err error) {
	exe, err := os.Executable()
	if err != nil {
		return "", "", err
	}
	dir, _ := filepath.Abs(filepath.Dir(exe))
	roots := []string{dir}
	if runtime.GOOS == "darwin" {
		roots = append(roots, filepath.Join(dir, "..", "Resources"))
	}
	if runtime.GOOS == "linux" {
		// <prefix>/bin/auracore with <prefix>/lib/auracore (the Flatpak puts it under /app), or a system install.
		roots = append(roots, filepath.Join(dir, "..", "lib", "auracore"), "/usr/lib/auracore", "/usr/local/lib/auracore")
	}
	nodeName := "node"
	if runtime.GOOS == "windows" {
		nodeName = "node.exe"
	}
	nodePath = os.Getenv("AURA_NODE")
	for _, r := range roots {
		if nodePath == "" && isFile(filepath.Join(r, "node", nodeName)) {
			nodePath = filepath.Join(r, "node", nodeName)
		}
	}
	if d := os.Getenv("AURA_MATTER_DIR"); d != "" {
		script = filepath.Join(d, name)
	}
	for _, r := range roots {
		if script == "" && isFile(filepath.Join(r, "matter", name)) {
			script = filepath.Join(r, "matter", name)
		}
	}
	switch {
	case nodePath == "" || !isFile(nodePath):
		return "", "", errors.New("the Node runtime is not bundled with this AuraCore")
	case script == "" || !isFile(script) || !isDir(filepath.Join(filepath.Dir(script), "node_modules", "@project-chip")):
		return "", "", errors.New("the Matter helper is not bundled with this AuraCore")
	}
	return filepath.Clean(nodePath), filepath.Clean(script), nil
}

func isFile(p string) bool { st, err := os.Stat(p); return err == nil && st.Mode().IsRegular() }
func isDir(p string) bool  { st, err := os.Stat(p); return err == nil && st.IsDir() }

func freePort() (int, error) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return 0, err
	}
	defer ln.Close()
	return ln.Addr().(*net.TCPAddr).Port, nil
}

func randomToken() string {
	b := make([]byte, 24)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

// logWriter forwards the helper's output to AuraCore's log, one line at a time.
type logWriter struct{ logf func(string, ...any) }

func (w logWriter) Write(p []byte) (int, error) {
	for _, line := range strings.Split(strings.TrimRight(string(p), "\n"), "\n") {
		if line = strings.TrimSpace(line); line != "" {
			w.logf("Matter: %s", line)
		}
	}
	return len(p), nil
}

// ---- Bridge ---------------------------------------------------------------------------------------------

// SetEnv sets extra environment for the next Start (the bridge's pairing code and name).
func (h *Helper) SetEnv(env ...string) {
	h.mu.Lock()
	h.env = env
	h.mu.Unlock()
}

// BridgeStatus is what the bridge reports: whether a Matter app has added it, the pairing codes, and
// which apps (fabrics) control it.
type BridgeStatus struct {
	Commissioned bool   `json:"commissioned"`
	Manual       string `json:"manual"`
	QR           string `json:"qr"`
	QRSVG        string `json:"qr_svg"`
	Fabrics      []struct {
		Label  string `json:"label"`
		Vendor int    `json:"vendor"`
	} `json:"fabrics"`
	Devices int `json:"devices"`
}

// BridgeDevice is one AuraCore device as the bridge sees it.
type BridgeDevice struct {
	ID          string   `json:"id"`
	Name        string   `json:"name"`
	Kind        string   `json:"kind"`
	On          bool     `json:"on"`
	Level       *int     `json:"level"`
	Value       *float64 `json:"value"`
	DeviceClass string   `json:"device_class,omitempty"`
	Available   bool     `json:"available"`
}

// BridgeCommand is what a Matter app asked for.
type BridgeCommand struct {
	ID     string   `json:"id"`
	Action string   `json:"action"`
	Value  *float64 `json:"value"`
}

func (h *Helper) BridgeStatus(ctx context.Context) (BridgeStatus, error) {
	var st BridgeStatus
	err := h.call(ctx, http.MethodGet, "/health", nil, &st)
	return st, err
}

// BridgeSync sends the device list and returns the commands that came in since the last sync.
func (h *Helper) BridgeSync(ctx context.Context, devices []BridgeDevice) ([]BridgeCommand, error) {
	var out struct {
		Commands []BridgeCommand `json:"commands"`
	}
	err := h.call(ctx, http.MethodPost, "/sync", map[string]any{"devices": devices}, &out)
	return out.Commands, err
}

// BridgeReset removes every Matter app from the bridge.
func (h *Helper) BridgeReset(ctx context.Context) error {
	return h.call(ctx, http.MethodDelete, "/fabrics", nil, nil)
}
