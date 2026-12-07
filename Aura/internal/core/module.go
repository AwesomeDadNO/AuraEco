package core

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
)

// Module is one part of AuraCore that can be switched on and off: AuraHome, AuraMediaEngine … It gets what it
// needs from the core through its Host and never reaches into another module.
type Module interface {
	ID() string   // short, lower case, used in addresses: "home" → /api/v1/home/…
	Name() string // shown to people: "AuraHome"
	// Register adds the module's routes and event listeners. It runs once, before the server starts.
	Register(h *Host) error
}

// Runner is a module with work of its own (polling, a connection to keep open). Run is started when the module is
// switched on and its context is cancelled when it is switched off or AuraCore stops.
type Runner interface {
	Run(ctx context.Context)
}

// Defaulter is a module that decides whether it starts on before the owner has switched it either way (a
// module only some homes want is off until it is set up).
type Defaulter interface {
	EnabledByDefault() bool
}

// Access says who may call a module's route.
type Access int

const (
	Public        Access = iota // anyone on the network (keep these few)
	Admin                       // the logged-in admin (or this machine)
	Device                      // a paired Aura device
	AdminOrDevice               // either
	AdminOrRemote               // the admin, or a paired device allowed to control the home (AuraBox, AuraAmp)
)

// Who is the caller of a module route, as the core checked it.
type Who struct {
	Admin      bool
	DeviceID   string
	DeviceName string
	DeviceType string
}

type whoKey struct{}

// WithWho is used by the core's gate to tell a module's handler who is calling.
func WithWho(ctx context.Context, w Who) context.Context { return context.WithValue(ctx, whoKey{}, w) }

// WhoFrom tells a module's handler who is calling.
func WhoFrom(r *http.Request) Who { w, _ := r.Context().Value(whoKey{}).(Who); return w }

// Gate checks access (login, device token, encrypted connection …) before a module's handler runs, and puts the
// caller in the request with WithWho. The web server supplies it, so modules never touch logins or tokens.
type Gate func(Access, http.HandlerFunc) http.Handler

// Settings keeps each module's on/off switch and its own settings (in AuraCore's config file).
type Settings interface {
	ModuleSettings(id string) (enabled *bool, raw json.RawMessage)
	SaveModuleSettings(id string, enabled *bool, raw json.RawMessage) error
}

// Kernel holds the modules and the parts of the core they share.
type Kernel struct {
	Events   *Log
	Home     *Home
	dataDir  string
	gate     Gate
	settings Settings

	mu      sync.Mutex
	ctx     context.Context
	modules []*entry
}

type entry struct {
	module Module
	host   *Host
	cancel context.CancelFunc // set while its Runner runs
}

type route struct {
	method, path string
	access       Access
	fn           http.HandlerFunc
}

// ModuleInfo describes a module for the admin page.
type ModuleInfo struct {
	ID      string `json:"id"`
	Name    string `json:"name"`
	Enabled bool   `json:"enabled"`
}

// NewKernel puts the core together. dataDir is AuraCore's data folder; each module gets dataDir/modules/<id>.
func NewKernel(events *Log, home *Home, dataDir string, gate Gate, settings Settings) *Kernel {
	return &Kernel{Events: events, Home: home, dataDir: dataDir, gate: gate, settings: settings}
}

var validID = regexp.MustCompile(`^[a-z][a-z0-9]{1,23}$`)

// reserved are addresses the core itself uses under /api/v1/.
var reserved = map[string]bool{"login": true, "logout": true, "setup": true, "state": true, "settings": true,
	"link": true, "sync": true, "security": true, "events": true, "model": true, "modules": true, "admin": true,
	"backup": true, "maintenance": true, "folders": true, "profiles": true, "remote": true, "tailnet": true, "connect": true, "eventlog": true, "photos": true}

// Add registers a module. Call it for every module before Mount.
func (k *Kernel) Add(m Module) error {
	id := m.ID()
	if !validID.MatchString(id) || reserved[id] {
		return fmt.Errorf("module id %q cannot be used", id)
	}
	k.mu.Lock()
	for _, e := range k.modules {
		if e.module.ID() == id {
			k.mu.Unlock()
			return fmt.Errorf("module %q is added twice", id)
		}
	}
	e := &entry{module: m, host: &Host{k: k, id: id}}
	k.modules = append(k.modules, e)
	k.mu.Unlock()
	if err := m.Register(e.host); err != nil {
		k.mu.Lock()
		k.modules = k.modules[:len(k.modules)-1]
		k.mu.Unlock()
		return fmt.Errorf("%s: %w", m.Name(), err)
	}
	return nil
}

// Enabled reports whether a module is switched on: the owner's choice, or else the module's default (on, unless
// it is a Defaulter that says otherwise).
func (k *Kernel) Enabled(id string) bool {
	if k.settings != nil {
		if on, _ := k.settings.ModuleSettings(id); on != nil {
			return *on
		}
	}
	k.mu.Lock()
	var m Module
	for _, e := range k.modules {
		if e.module.ID() == id {
			m = e.module
		}
	}
	k.mu.Unlock()
	if d, ok := m.(Defaulter); ok {
		return d.EnabledByDefault()
	}
	return true
}

// Mount puts every module's routes on mux, under /api/v1/<module id>/. A switched-off module answers 404.
func (k *Kernel) Mount(mux *http.ServeMux) {
	k.mu.Lock()
	defer k.mu.Unlock()
	for _, e := range k.modules {
		id := e.module.ID()
		for _, rt := range e.host.routes {
			fn := rt.fn
			guarded := k.gate(rt.access, fn)
			mux.Handle(rt.method+" /api/v1/"+id+rt.path, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				if !k.Enabled(id) {
					http.NotFound(w, r)
					return
				}
				guarded.ServeHTTP(w, r)
			}))
		}
	}
}

// Start runs the Runner of every switched-on module until ctx ends.
func (k *Kernel) Start(ctx context.Context) {
	k.mu.Lock()
	k.ctx = ctx
	list := append([]*entry(nil), k.modules...)
	k.mu.Unlock()
	for _, e := range list {
		if k.Enabled(e.module.ID()) {
			k.run(e)
		}
	}
}

func (k *Kernel) run(e *entry) {
	r, ok := e.module.(Runner)
	k.mu.Lock()
	defer k.mu.Unlock()
	if !ok || k.ctx == nil || e.cancel != nil {
		return
	}
	ctx, cancel := context.WithCancel(k.ctx)
	e.cancel = cancel
	go r.Run(ctx)
}

// SetEnabled switches a module on or off and starts or stops its Runner.
func (k *Kernel) SetEnabled(id string, on bool) error {
	k.mu.Lock()
	var e *entry
	for _, x := range k.modules {
		if x.module.ID() == id {
			e = x
		}
	}
	k.mu.Unlock()
	if e == nil {
		return errors.New("no such module")
	}
	if k.settings == nil {
		return errors.New("module settings are not available")
	}
	_, raw := k.settings.ModuleSettings(id)
	if err := k.settings.SaveModuleSettings(id, &on, raw); err != nil {
		return err
	}
	if on {
		k.run(e)
		return nil
	}
	k.mu.Lock()
	if e.cancel != nil {
		e.cancel()
		e.cancel = nil
	}
	k.mu.Unlock()
	return nil
}

// Modules lists the modules in the order they were added.
func (k *Kernel) Modules() []ModuleInfo {
	k.mu.Lock()
	list := append([]*entry(nil), k.modules...)
	k.mu.Unlock()
	out := make([]ModuleInfo, 0, len(list))
	for _, e := range list {
		out = append(out, ModuleInfo{ID: e.module.ID(), Name: e.module.Name(), Enabled: k.Enabled(e.module.ID())})
	}
	return out
}

// Host is what one module gets from the core.
type Host struct {
	k      *Kernel
	id     string
	routes []route
}

// Handle adds a route at /api/v1/<module id><path>, for example Handle("GET", "/status", Admin, fn). An empty
// path is the module's own address, /api/v1/<module id>.
func (h *Host) Handle(method, path string, access Access, fn http.HandlerFunc) {
	if path != "" && !strings.HasPrefix(path, "/") {
		path = "/" + path
	}
	h.routes = append(h.routes, route{method: strings.ToUpper(method), path: path, access: access, fn: fn})
}

// Emit writes an event to the core's log, with this module as its source unless the event names another.
func (h *Host) Emit(e Event) (Event, error) {
	if e.Source == "" {
		e.Source = h.id
	}
	return h.k.Events.Emit(e)
}

// Events is the core's event log (to read and subscribe to).
func (h *Host) Events() *Log { return h.k.Events }

// Home is the core's home model, which a module that knows about devices reports to.
func (h *Host) Home() *Home { return h.k.Home }

// DataDir is the module's own folder for files, made on first use.
func (h *Host) DataDir() (string, error) {
	dir := filepath.Join(h.k.dataDir, "modules", h.id)
	return dir, os.MkdirAll(dir, 0o700)
}

// LoadSettings reads the module's own settings into v (left as is when there are none).
func (h *Host) LoadSettings(v any) error {
	if h.k.settings == nil {
		return nil
	}
	_, raw := h.k.settings.ModuleSettings(h.id)
	if len(raw) == 0 {
		return nil
	}
	return json.Unmarshal(raw, v)
}

// SaveSettings stores the module's own settings.
func (h *Host) SaveSettings(v any) error {
	if h.k.settings == nil {
		return errors.New("module settings are not available")
	}
	raw, err := json.Marshal(v)
	if err != nil {
		return err
	}
	on, _ := h.k.settings.ModuleSettings(h.id)
	return h.k.settings.SaveModuleSettings(h.id, on, raw)
}
