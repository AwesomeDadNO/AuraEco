// Package jarvis supervises the local Sentinel JVM module over inherited pipes.
// The worker never gets a network listener, device bearer token, or Core vault key.
package jarvis

import (
	"bufio"
	"context"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"time"

	"auraguard"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/tlscert"
)

type Status struct {
	Installed          bool   `json:"installed"`
	Available          bool   `json:"available"`
	Running            bool   `json:"running"`
	Mode               string `json:"mode"`
	ProtectedDevices   int    `json:"protected_devices"`
	QuarantinedDevices int    `json:"quarantined_devices"`
	BlockedThreats     int    `json:"blocked_threats"`
	EventCount         int64  `json:"event_count"`
	LastEvent          string `json:"last_event"`
	Page               string `json:"page,omitempty"`
	Error              string `json:"error,omitempty"`
}
type event struct {
	command string
	fields  []string
}
type Supervisor struct {
	mu         sync.Mutex
	home, data string
	vault      tlscert.Sealer
	cmd        *exec.Cmd
	input      io.WriteCloser
	output     *bufio.Scanner
	last       Status
	queue      chan event
	cancel     context.CancelFunc
}

func New(home, data string, vault tlscert.Sealer) *Supervisor {
	return &Supervisor{home: home, data: data, vault: vault, queue: make(chan event, 128), last: Status{Mode: "DRY_RUN"}}
}
func (s *Supervisor) Start(parent context.Context) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.cmd != nil {
		return errors.New("Jarvis already started")
	}
	jars, err := filepath.Glob(filepath.Join(s.home, "lib", "*.jar"))
	if err != nil || len(jars) == 0 {
		s.last.Error = "Jarvis module is not installed"
		return errors.New(s.last.Error)
	}
	s.last.Installed = true
	if s.vault == nil {
		return errors.New("Jarvis requires the AuraGuard vault")
	}
	if err := os.MkdirAll(s.data, 0700); err != nil {
		return err
	}
	if err := auraguard.ProtectPrivateDirectory(s.data); err != nil {
		return err
	}
	key, err := s.memoryKey()
	if err != nil {
		return err
	}
	defer clear(key)
	java := filepath.Join(s.home, "runtime", "bin", "java")
	if runtime.GOOS == "windows" {
		java += ".exe"
	}
	if _, err := os.Stat(java); err != nil {
		if jh := os.Getenv("JAVA_HOME"); jh != "" {
			java = filepath.Join(jh, "bin", "java")
		} else {
			java, err = exec.LookPath("java")
			if err != nil {
				return errors.New("Jarvis Java runtime is missing")
			}
		}
	}
	ctx, cancel := context.WithCancel(parent)
	cmd := exec.CommandContext(ctx, java, "--enable-native-access=ALL-UNNAMED", "-cp", filepath.Join(s.home, "lib", "*"), "core.security.sentinel.JarvisMainKt")
	cmd.Dir = s.home
	cmd.Stderr = io.Discard
	input, err := cmd.StdinPipe()
	if err != nil {
		cancel()
		return err
	}
	output, err := cmd.StdoutPipe()
	if err != nil {
		input.Close()
		cancel()
		return err
	}
	if err := cmd.Start(); err != nil {
		input.Close()
		cancel()
		return err
	}
	s.cmd, s.input, s.cancel = cmd, input, cancel
	go func() { _ = cmd.Wait() }()
	s.output = bufio.NewScanner(output)
	s.output.Buffer(make([]byte, 4096), 1<<20)
	startup, stop := context.WithTimeout(ctx, 15*time.Second)
	defer stop()
	if _, err := s.exchangeLocked(startup, "INIT", base64.StdEncoding.EncodeToString(key), filepath.Join(s.data, "memory.db")); err != nil {
		s.failLocked()
		return fmt.Errorf("Jarvis startup: %w", err)
	}
	go s.pump(ctx)
	return nil
}
func (s *Supervisor) memoryKey() ([]byte, error) {
	path := filepath.Join(s.data, "memory-key.sealed")
	if data, err := os.ReadFile(path); err == nil {
		if info, statErr := os.Lstat(path); statErr != nil || auraguard.PrivatePath(path, info) != nil {
			return nil, errors.New("Jarvis key permissions are unsafe")
		}
		key, err := s.vault.Open(string(data), "jarvis/memory/v1")
		if err != nil || len(key) != 32 {
			clear(key)
			return nil, errors.New("Jarvis memory key is invalid")
		}
		return key, nil
	} else if !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	key := make([]byte, 32)
	if _, err := rand.Read(key); err != nil {
		return nil, err
	}
	file, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
	if err != nil {
		clear(key)
		return nil, err
	}
	_, writeErr := io.WriteString(file, s.vault.Seal(key, "jarvis/memory/v1"))
	err = errors.Join(writeErr, file.Sync(), file.Close())
	if err != nil {
		clear(key)
		return nil, err
	}
	return key, nil
}
func (s *Supervisor) failLocked() {
	if s.cancel != nil {
		s.cancel()
	}
	if s.input != nil {
		s.input.Close()
	}
	s.cmd = nil
	s.last.Available = false
	s.last.Running = false
	s.last.Error = "Jarvis is unavailable; AuraGuard remains active"
}
func (s *Supervisor) exchangeLocked(ctx context.Context, command string, fields ...string) (Status, error) {
	if s.cmd == nil {
		return s.last, errors.New("Jarvis is unavailable")
	}
	process := s.cmd.Process
	stop := context.AfterFunc(ctx, func() { _ = process.Kill() })
	defer stop()
	line := command
	for _, f := range fields {
		if len(f) > 32768 {
			return s.last, errors.New("Jarvis event too large")
		}
		line += "\t" + base64.StdEncoding.EncodeToString([]byte(f))
	}
	if _, err := io.WriteString(s.input, line+"\n"); err != nil {
		return s.last, err
	}
	if !s.output.Scan() {
		return s.last, errors.New("Jarvis worker stopped")
	}
	var value Status
	if err := json.Unmarshal(s.output.Bytes(), &value); err != nil {
		return s.last, err
	}
	if value.Error != "" {
		return s.last, errors.New("Jarvis rejected the request")
	}
	value.Installed = true
	value.Available = true
	s.last = value
	return value, nil
}
func (s *Supervisor) Request(ctx context.Context, command string, fields ...string) (Status, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if err := ctx.Err(); err != nil {
		return s.last, err
	}
	// Once a command is written its response must be consumed to keep framing.
	// A browser disconnect must not terminate the security worker.
	bounded, cancel := context.WithTimeout(context.WithoutCancel(ctx), 5*time.Second)
	defer cancel()
	value, err := s.exchangeLocked(bounded, command, fields...)
	if err != nil && s.cmd != nil {
		s.failLocked()
		value = s.last
	}
	return value, err
}
func (s *Supervisor) Status(ctx context.Context) Status {
	value, _ := s.Request(ctx, "STATUS")
	return value
}
func (s *Supervisor) Observe(kind, from, detail string) {
	s.enqueue(event{"EVENT", []string{kind, from, detail}})
}
func (s *Supervisor) Paired(id, app, ip string, publicKey []byte) {
	s.enqueue(event{"PAIR", []string{id, app, ip, base64.StdEncoding.EncodeToString(publicKey)}})
}
func (s *Supervisor) RegisterLocalDevice(id, app, ip string, allowLAN, blockWAN bool) {
	detail := fmt.Sprintf("lan_allowed=%t;wan_blocked=%t", allowLAN, blockWAN)
	s.Observe("tuya_device_registered", ip, id+":"+detail)
}
func (s *Supervisor) enqueue(e event) {
	select {
	case s.queue <- e:
	default:
	}
}
func (s *Supervisor) pump(ctx context.Context) {
	for {
		select {
		case <-ctx.Done():
			return
		case e := <-s.queue:
			_, _ = s.Request(ctx, e.command, e.fields...)
		}
	}
}
func (s *Supervisor) Close() { s.mu.Lock(); defer s.mu.Unlock(); s.failLocked() }

// DefaultHome resolves the module packaged beside Core; source runs use the Gradle installation.
func DefaultHome() string {
	if home := os.Getenv("AURACORE_JARVIS_HOME"); home != "" {
		return home
	}
	if executable, err := os.Executable(); err == nil {
		resources := filepath.Join(filepath.Dir(filepath.Dir(executable)), "Resources", "jarvis")
		if stat, err := os.Stat(resources); err == nil && stat.IsDir() {
			return resources
		}
		home := filepath.Join(filepath.Dir(executable), "jarvis")
		if stat, err := os.Stat(home); err == nil && stat.IsDir() {
			return home
		}
	}
	cwd, _ := os.Getwd()
	return filepath.Join(strings.TrimSuffix(cwd, string(filepath.Separator)), "sentinel", "build", "install", "sentinel")
}
