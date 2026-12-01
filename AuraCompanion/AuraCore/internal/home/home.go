// Package home connects AuraCore to Home Assistant: it reads rooms and devices, sends
// actions (on/off, dimming, temperature, scenes) and runs cinema mode when video
// playback on an Aura device starts, pauses or stops.
//
// Only Home Assistant's REST API is used (states, services and one template call
// for room names), so no extra dependencies are needed.
package home

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"math"
	"net/http"
	"net/url"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// Device is one controllable or readable Home Assistant entity, simplified for Aura apps.
type Device struct {
	ID          string     `json:"id"`               // entity id, e.g. light.living_room
	Name        string     `json:"name"`             // friendly name
	Kind        string     `json:"kind"`             // light, switch, fan, cover, climate, lock, media, sensor, scene, script
	Custom      bool       `json:"custom,omitempty"` // an AuraCore scene (editable on the admin page)
	Room        string     `json:"room"`             // Home Assistant area name, empty if none
	State       string     `json:"state"`            // raw Home Assistant state
	On          bool       `json:"on"`               // lit, running, open, unlocked, playing
	Available   bool       `json:"available"`
	Brightness  *int       `json:"brightness,omitempty"` // 0–100 for dimmable lights that are on
	Dimmable    bool       `json:"dimmable,omitempty"`
	Value       *float64   `json:"value,omitempty"`  // sensor reading or current temperature
	Target      *float64   `json:"target,omitempty"` // climate target temperature
	Unit        string     `json:"unit,omitempty"`
	DeviceClass string     `json:"device_class,omitempty"`
	Live        bool       `json:"live,omitempty"`       // camera with a WebRTC live view
	LastEvent   *HomeEvent `json:"last_event,omitempty"` // newest doorbell/camera event
	Media       *MediaInfo `json:"media,omitempty"`      // speakers and TVs: what plays, volume
	// Heat pumps: the running mode and fan speed, and the choices for each (sent with action "mode"/"fan").
	Mode  string   `json:"mode,omitempty"`
	Modes []string `json:"modes,omitempty"`
	Fan   string   `json:"fan,omitempty"`
	Fans  []string `json:"fans,omitempty"`
}

// Snapshot is what the dashboard and apps get from GET /api/v1/home.
type Snapshot struct {
	Configured bool               `json:"configured"`
	Enabled    bool               `json:"enabled"`
	Connected  bool               `json:"connected"`
	Address    string             `json:"address,omitempty"`
	Version    string             `json:"version,omitempty"`
	Error      string             `json:"error,omitempty"`
	Rooms      []string           `json:"rooms"`
	Devices    []Device           `json:"devices"`
	Scenes     []Device           `json:"scenes"`
	AuraScenes []config.AuraScene `json:"aura_scenes"`
	Cinema     config.CinemaMode  `json:"cinema"`
	Hue        HueStatus          `json:"hue"`
	Matter     MatterStatus       `json:"matter"`
	Nest       NestStatus         `json:"nest"`
	Gree       GreeStatus         `json:"gree"`
	Tuya       TuyaStatus         `json:"tuya"`
	Nobo       NoboStatus         `json:"nobo"`
	Adax       CloudHeatStatus    `json:"adax"`
	Mill       CloudHeatStatus    `json:"mill"`
	Shelly     ShellyStatus       `json:"shelly"`
	Dirigera   DirigeraStatus     `json:"dirigera"`
	MQTT       MQTTStatus         `json:"mqtt"`
	Airthings  CloudHeatStatus    `json:"airthings"`
	Netatmo    CloudHeatStatus    `json:"netatmo"`
	Sonos      SonosStatus        `json:"sonos"`
	Cast       CastStatus         `json:"cast"`
	Events     []HomeEvent        `json:"events"`
	UpdatedAt  time.Time          `json:"updated_at"`
}

// Service talks to Home Assistant on behalf of AuraCore.
type Service struct {
	store  *config.Store
	client *http.Client

	mu           sync.Mutex
	areas        map[string]string // entity id -> area name
	areasAt      time.Time
	areasFor     string
	version      string
	playback     map[string]string // device id -> "play", "pause" or "stop"
	matter       MatterBackend
	tuya         tuyaState
	nobo         *noboHub
	adaxTok      cloudToken
	millTok      cloudToken
	dirigeraPair *dirigeraPairing
	mqtt         *mqttState
	indoor       indoorCache
	airthingsTok cloudToken
	netatmoTok   cloudToken

	// Google Nest
	nestAccess      string
	nestAccessFor   string // refresh token the access token belongs to
	nestAccessUntil time.Time
	nestNames       map[string]string // nest:<id> -> name, for events
	nestPullOK      bool
	nestPullErr     string
	events          []HomeEvent // newest last
	subs            map[chan HomeEvent]struct{}
}

// Logf writes to AuraCore's log.
func (s *Service) Logf(format string, args ...any) { log.Printf(format, args...) }

func New(store *config.Store) *Service {
	return &Service{
		store:    store,
		client:   &http.Client{Timeout: 10 * time.Second},
		playback: map[string]string{},
	}
}

var (
	entityID   = regexp.MustCompile(`^[a-z_]+\.[a-z0-9_]+$`)
	ErrSetup   = errors.New("Home Assistant is not set up")
	ErrBadArgs = errors.New("invalid request")
)

// NormalizeAddress checks a Home Assistant base URL and returns it without a trailing slash.
func NormalizeAddress(raw string) (string, error) {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return "", nil
	}
	if !strings.Contains(raw, "://") {
		raw = "http://" + raw
	}
	u, err := url.Parse(raw)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" {
		return "", errors.New("address must be an http(s) URL such as http://homeassistant.local:8123")
	}
	return strings.TrimRight(u.Scheme+"://"+u.Host+u.Path, "/"), nil
}

func (s *Service) settings() config.SmartHome { return s.store.Get().SmartHome }

// request calls Home Assistant's REST API. body is JSON-encoded when not nil.
func (s *Service) request(ctx context.Context, sh config.SmartHome, method, path string, body any) ([]byte, error) {
	if sh.Address == "" || sh.APIKey == "" {
		return nil, ErrSetup
	}
	var rd io.Reader
	if body != nil {
		b, err := json.Marshal(body)
		if err != nil {
			return nil, err
		}
		rd = bytes.NewReader(b)
	}
	req, err := http.NewRequestWithContext(ctx, method, sh.Address+path, rd)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Authorization", "Bearer "+sh.APIKey)
	req.Header.Set("Content-Type", "application/json")
	res, err := s.client.Do(req)
	if err != nil {
		return nil, fmt.Errorf("cannot reach Home Assistant: %w", err)
	}
	defer res.Body.Close()
	data, err := io.ReadAll(io.LimitReader(res.Body, 16<<20))
	if err != nil {
		return nil, err
	}
	switch {
	case res.StatusCode == http.StatusUnauthorized || res.StatusCode == http.StatusForbidden:
		return nil, errors.New("Home Assistant refused the access token")
	case res.StatusCode >= 300:
		return nil, fmt.Errorf("Home Assistant answered %s", res.Status)
	}
	return data, nil
}

// Test checks that Home Assistant answers with the given settings and returns its version.
func (s *Service) Test(ctx context.Context, sh config.SmartHome) (string, error) {
	data, err := s.request(ctx, sh, http.MethodGet, "/api/config", nil)
	if err != nil {
		return "", err
	}
	var cfg struct {
		Version string `json:"version"`
	}
	_ = json.Unmarshal(data, &cfg)
	return cfg.Version, nil
}

// Snapshot reads all states from Home Assistant.
func (s *Service) Snapshot(ctx context.Context) Snapshot {
	sh := s.settings()
	snap := Snapshot{
		Configured: sh.Address != "" && sh.APIKey != "",
		Enabled:    sh.Enabled,
		Address:    sh.Address,
		Rooms:      []string{},
		Devices:    []Device{},
		Scenes:     []Device{},
		Cinema:     sh.Cinema,
		UpdatedAt:  time.Now(),
	}
	if snap.Configured && sh.Enabled {
		s.homeAssistantPart(ctx, sh, &snap)
	}
	s.huePart(ctx, sh.Hue, &snap)
	s.matterPart(ctx, sh.Matter, &snap)
	s.nestPart(ctx, sh.Nest, &snap)
	s.greePart(ctx, sh.Gree, &snap)
	s.tuyaPart(ctx, sh.Tuya, &snap)
	s.noboPart(ctx, sh.Nobo, &snap)
	s.adaxPart(ctx, sh.Adax, &snap)
	s.millPart(ctx, sh.Mill, &snap)
	s.shellyPart(ctx, sh.Shelly, &snap)
	s.dirigeraPart(ctx, sh.Dirigera, &snap)
	s.mqttPart(sh.MQTT, &snap)
	s.indoorPart(ctx, sh, &snap)
	s.sonosPart(ctx, sh.Sonos, &snap)
	s.castPart(ctx, sh.Cast, &snap)
	scenePart(sh.Scenes, &snap)

	rooms := map[string]bool{}
	for _, d := range snap.Devices {
		if d.Room != "" {
			rooms[d.Room] = true
		}
	}
	for r := range rooms {
		snap.Rooms = append(snap.Rooms, r)
	}
	sort.Strings(snap.Rooms)
	byName := func(list []Device) {
		sort.Slice(list, func(i, j int) bool {
			if list[i].Room != list[j].Room {
				return list[i].Room < list[j].Room
			}
			return strings.ToLower(list[i].Name) < strings.ToLower(list[j].Name)
		})
	}
	byName(snap.Devices)
	byName(snap.Scenes)
	return snap
}

// homeAssistantPart adds Home Assistant's devices and scenes to snap.
func (s *Service) homeAssistantPart(ctx context.Context, sh config.SmartHome, snap *Snapshot) {
	data, err := s.request(ctx, sh, http.MethodGet, "/api/states", nil)
	if err != nil {
		snap.Error = err.Error()
		return
	}
	var states []haState
	if err := json.Unmarshal(data, &states); err != nil {
		snap.Error = "unexpected answer from Home Assistant"
		return
	}
	snap.Connected = true
	areas := s.areaNames(ctx, sh)
	s.mu.Lock()
	version := s.version
	s.mu.Unlock()
	if version == "" {
		if v, err := s.Test(ctx, sh); err == nil {
			version = v
			s.mu.Lock()
			s.version = v
			s.mu.Unlock()
		}
	}
	snap.Version = version
	for _, st := range states {
		d, ok := st.device()
		if !ok {
			continue
		}
		d.Room = areas[d.ID]
		if d.Kind == "scene" || d.Kind == "script" {
			snap.Scenes = append(snap.Scenes, d)
		} else {
			snap.Devices = append(snap.Devices, d)
		}
	}
}

// areaNames maps entity ids to Home Assistant area names with one template call, cached for five minutes.
func (s *Service) areaNames(ctx context.Context, sh config.SmartHome) map[string]string {
	s.mu.Lock()
	if s.areas != nil && s.areasFor == sh.Address && time.Since(s.areasAt) < 5*time.Minute {
		a := s.areas
		s.mu.Unlock()
		return a
	}
	s.mu.Unlock()
	const tpl = "{% for s in states %}{% set a = area_name(s.entity_id) %}{% if a %}{{ s.entity_id }}\t{{ a }}\n{% endif %}{% endfor %}"
	data, err := s.request(ctx, sh, http.MethodPost, "/api/template", map[string]string{"template": tpl})
	areas := map[string]string{}
	if err == nil {
		for _, line := range strings.Split(string(data), "\n") {
			if id, name, ok := strings.Cut(line, "\t"); ok && entityID.MatchString(strings.TrimSpace(id)) {
				areas[strings.TrimSpace(id)] = strings.TrimSpace(name)
			}
		}
	}
	s.mu.Lock()
	s.areas, s.areasAt, s.areasFor = areas, time.Now(), sh.Address
	s.mu.Unlock()
	return areas
}

// Forget drops cached data, for example after the address changed.
func (s *Service) Forget() {
	s.mu.Lock()
	s.areas, s.version = nil, ""
	s.mu.Unlock()
}

type haState struct {
	EntityID   string         `json:"entity_id"`
	State      string         `json:"state"`
	Attributes map[string]any `json:"attributes"`
}

func (st haState) attr(key string) string {
	if v, ok := st.Attributes[key].(string); ok {
		return v
	}
	return ""
}

func (st haState) number(key string) *float64 {
	switch v := st.Attributes[key].(type) {
	case float64:
		return &v
	case string:
		if f, err := strconv.ParseFloat(v, 64); err == nil {
			return &f
		}
	}
	return nil
}

func (st haState) device() (Device, bool) {
	domain, _, ok := strings.Cut(st.EntityID, ".")
	if !ok || !entityID.MatchString(st.EntityID) {
		return Device{}, false
	}
	if hidden, _ := st.Attributes["hidden"].(bool); hidden {
		return Device{}, false
	}
	d := Device{
		ID:          st.EntityID,
		Name:        st.attr("friendly_name"),
		State:       st.State,
		Available:   st.State != "unavailable" && st.State != "unknown",
		Unit:        st.attr("unit_of_measurement"),
		DeviceClass: st.attr("device_class"),
	}
	if d.Name == "" {
		d.Name = st.EntityID
	}
	switch domain {
	case "light":
		d.Kind, d.On = "light", st.State == "on"
		modes, _ := st.Attributes["supported_color_modes"].([]any)
		for _, m := range modes {
			if m != "onoff" {
				d.Dimmable = true
			}
		}
		if b := st.number("brightness"); b != nil && d.On {
			pct := int(math.Round(*b / 255 * 100))
			d.Brightness = &pct
		}
	case "switch", "input_boolean":
		d.Kind, d.On = "switch", st.State == "on"
	case "fan":
		d.Kind, d.On = "fan", st.State == "on"
	case "cover":
		d.Kind, d.On = "cover", st.State == "open" || st.State == "opening"
	case "lock":
		d.Kind, d.On = "lock", st.State == "unlocked"
	case "climate":
		d.Kind, d.On = "climate", st.State != "off"
		d.Value, d.Target = st.number("current_temperature"), st.number("temperature")
	case "media_player":
		d.Kind, d.On = "media", st.State == "playing"
	case "sensor":
		if d.DeviceClass != "temperature" && d.DeviceClass != "humidity" {
			return Device{}, false
		}
		d.Kind = "sensor"
		if f, err := strconv.ParseFloat(st.State, 64); err == nil {
			d.Value = &f
		}
	case "scene":
		d.Kind = "scene"
	case "script":
		d.Kind, d.On = "script", st.State == "on"
	default:
		return Device{}, false
	}
	return d, true
}

// Action is a request from the dashboard or an app to change one entity.
type Action struct {
	EntityID string   `json:"entity_id"`
	Action   string   `json:"action"` // toggle, on, off, brightness, temperature, activate, mode, fan
	Value    *float64 `json:"value,omitempty"`
	Option   string   `json:"option,omitempty"` // for mode and fan: one of the device's Modes or Fans
}

// Do runs an action in Home Assistant.
func (s *Service) Do(ctx context.Context, a Action) error {
	if strings.HasPrefix(a.EntityID, huePrefix) {
		return s.hueDo(ctx, a)
	}
	if strings.HasPrefix(a.EntityID, nestPrefix) {
		return s.nestDo(ctx, a)
	}
	if strings.HasPrefix(a.EntityID, matterPrefix) {
		return s.matterDo(ctx, a)
	}
	if strings.HasPrefix(a.EntityID, greePrefix) {
		return s.greeDo(ctx, a)
	}
	if strings.HasPrefix(a.EntityID, tuyaPrefix) {
		return s.tuyaDo(ctx, a)
	}
	switch {
	case strings.HasPrefix(a.EntityID, ScenePrefix):
		return s.sceneDo(ctx, a)
	case strings.HasPrefix(a.EntityID, noboPrefix):
		return s.noboDo(ctx, a)
	case strings.HasPrefix(a.EntityID, adaxPrefix):
		return s.adaxDo(ctx, a)
	case strings.HasPrefix(a.EntityID, millPrefix):
		return s.millDo(ctx, a)
	case strings.HasPrefix(a.EntityID, shellyPrefix):
		return s.shellyDo(ctx, a)
	case strings.HasPrefix(a.EntityID, dirigeraPrefix):
		return s.dirigeraDo(ctx, a)
	case strings.HasPrefix(a.EntityID, mqttPrefix):
		return s.mqttDo(a)
	case strings.HasPrefix(a.EntityID, netatmoPrefix):
		return s.netatmoDo(ctx, a)
	case strings.HasPrefix(a.EntityID, airthingsPrefix):
		return ErrBadArgs // sensors only
	case strings.HasPrefix(a.EntityID, sonosPrefix):
		return s.sonosDo(ctx, a)
	case strings.HasPrefix(a.EntityID, castPrefix):
		return s.castDo(ctx, a)
	}
	if !entityID.MatchString(a.EntityID) {
		return ErrBadArgs
	}
	domain, _, _ := strings.Cut(a.EntityID, ".")
	service, extra := "", map[string]any{}
	switch a.Action {
	case "toggle":
		switch domain {
		case "light", "switch", "input_boolean", "fan", "cover":
			service = "toggle"
		case "media_player":
			service = "media_play_pause"
		case "lock":
			// Locks are never toggled blindly: unlocking needs an explicit "on" (unlock).
			service = "lock"
		case "scene", "script":
			service = "turn_on"
		}
	case "on":
		switch domain {
		case "lock":
			service = "unlock"
		case "cover":
			service = "open_cover"
		case "light", "switch", "input_boolean", "fan", "scene", "script", "climate", "media_player":
			service = "turn_on"
		}
	case "off":
		switch domain {
		case "lock":
			service = "lock"
		case "cover":
			service = "close_cover"
		case "light", "switch", "input_boolean", "fan", "climate", "media_player", "script":
			service = "turn_off"
		}
	case "activate":
		if domain == "scene" || domain == "script" {
			service = "turn_on"
		}
	case "brightness":
		if domain == "light" && a.Value != nil {
			pct := math.Max(0, math.Min(100, math.Round(*a.Value)))
			if pct == 0 {
				service = "turn_off"
			} else {
				service, extra["brightness_pct"] = "turn_on", pct
			}
		}
	case "temperature":
		if domain == "climate" && a.Value != nil && *a.Value >= 5 && *a.Value <= 35 {
			service, extra["temperature"] = "set_temperature", *a.Value
		}
	}
	if service == "" {
		return ErrBadArgs
	}
	extra["entity_id"] = a.EntityID
	_, err := s.request(ctx, s.settings(), http.MethodPost, "/api/services/"+domain+"/"+service, extra)
	return err
}

// OnPlayback is called for every session state an Aura playback device publishes.
// It runs the cinema-mode scene that matches a change between playing, paused and stopped.
func (s *Service) OnPlayback(deviceID string, playing, hasMedia bool) {
	sh := s.settings()
	c := sh.Cinema
	if !c.Enabled || (c.DeviceID != "" && c.DeviceID != deviceID) {
		return
	}
	now := "stop"
	if hasMedia && playing {
		now = "play"
	} else if hasMedia {
		now = "pause"
	}
	s.mu.Lock()
	before := s.playback[deviceID]
	s.playback[deviceID] = now
	s.mu.Unlock()
	if before == now || (before == "" && now == "stop") {
		return
	}
	target := map[string]string{"play": c.OnPlay, "pause": c.OnPause, "stop": c.OnStop}[now]
	if target == "" {
		return
	}
	go func() {
		ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		if err := s.Do(ctx, Action{EntityID: target, Action: "activate"}); err != nil {
			log.Printf("home: cinema mode (%s) could not run %s: %v", now, target, err)
			return
		}
		log.Printf("home: cinema mode (%s) ran %s", now, target)
	}()
}
