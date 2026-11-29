package home

// Tuya (Smart Life / Tuya Smart) through Tuya's cloud API. The admin creates a free cloud project on
// iot.tuya.com, links the Smart Life account to it, and gives AuraCore the project's access ID and secret.
// AuraCore then lists the account's devices (with rooms) and controls them. Requests are signed with
// HMAC-SHA256 as Tuya requires; answers are cached for a minute so the free plan's call quota lasts.

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"net/http"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

const tuyaPrefix = "tuya:"

// TuyaRegions are Tuya's cloud data centres; the project must be in the same one as the Smart Life account.
var TuyaRegions = map[string]string{
	"eu":      "https://openapi.tuyaeu.com",
	"eu-west": "https://openapi-weaz.tuyaeu.com",
	"us":      "https://openapi.tuyaus.com",
	"us-east": "https://openapi-ueaz.tuyaus.com",
	"cn":      "https://openapi.tuyacn.com",
	"in":      "https://openapi.tuyain.com",
}

// tuyaBaseForTest replaces the region's address in tests.
var tuyaBaseForTest string

var (
	tuyaDeviceID = regexp.MustCompile(`^[A-Za-z0-9]{6,40}$`)
	tuyaCode     = regexp.MustCompile(`^[a-z0-9_]{1,40}$`)
	errTuyaSetup = errors.New("Tuya is not set up")
)

// TuyaStatus is the Tuya part of the snapshot, for the dashboard.
type TuyaStatus struct {
	Configured bool   `json:"configured"`
	Connected  bool   `json:"connected"`
	Region     string `json:"region,omitempty"`
	AccessID   string `json:"access_id,omitempty"`
	Devices    int    `json:"devices"`
	Error      string `json:"error,omitempty"`
}

type tuyaDP struct {
	Code  string `json:"code"`
	Value any    `json:"value"`
}

type tuyaDevice struct {
	ID       string   `json:"id"`
	Name     string   `json:"name"`
	Category string   `json:"category"`
	Online   bool     `json:"online"`
	OwnerID  string   `json:"owner_id"` // home id
	Status   []tuyaDP `json:"status"`
}

// tuyaRange is a numeric data point's range from the product specification.
type tuyaRange struct {
	Min   float64 `json:"min"`
	Max   float64 `json:"max"`
	Scale int     `json:"scale"`
}

type tuyaState struct {
	mu       sync.Mutex
	token    string
	tokenFor string
	until    time.Time
	devices  []tuyaDevice
	listAt   time.Time
	listFor  string
	rooms    map[string]string // device id -> room name
	roomsAt  time.Time
	ranges   map[string]map[string]tuyaRange // device id -> code -> range
}

func tuyaBase(c config.TuyaConfig) string {
	if tuyaBaseForTest != "" {
		return tuyaBaseForTest
	}
	return TuyaRegions[c.Region]
}

// tuyaSign is Tuya's request signature: HMAC-SHA256(secret, id + token + t + nonce + stringToSign), upper hex.
func tuyaSign(id, secret, token, t, nonce, method, pathQuery string, body []byte) string {
	sum := sha256.Sum256(body)
	str := method + "\n" + hex.EncodeToString(sum[:]) + "\n\n" + pathQuery
	mac := hmac.New(sha256.New, []byte(secret))
	mac.Write([]byte(id + token + t + nonce + str))
	return strings.ToUpper(hex.EncodeToString(mac.Sum(nil)))
}

// tuyaPath joins a path and its query with the keys sorted, as the signature needs.
func tuyaPath(path string, query map[string]string) string {
	if len(query) == 0 {
		return path
	}
	keys := make([]string, 0, len(query))
	for k := range query {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	parts := make([]string, len(keys))
	for i, k := range keys {
		parts[i] = k + "=" + query[k]
	}
	return path + "?" + strings.Join(parts, "&")
}

func (s *Service) tuyaRaw(ctx context.Context, c config.TuyaConfig, method, pathQuery, token string, body any, out any) error {
	base := tuyaBase(c)
	if base == "" || c.AccessID == "" || c.AccessSecret == "" {
		return errTuyaSetup
	}
	var payload []byte
	if body != nil {
		payload, _ = json.Marshal(body)
	}
	t := strconv.FormatInt(time.Now().UnixMilli(), 10)
	nb := make([]byte, 16)
	_, _ = rand.Read(nb)
	nonce := hex.EncodeToString(nb)
	req, err := http.NewRequestWithContext(ctx, method, base+pathQuery, bytes.NewReader(payload))
	if err != nil {
		return err
	}
	req.Header.Set("client_id", c.AccessID)
	req.Header.Set("t", t)
	req.Header.Set("nonce", nonce)
	req.Header.Set("sign_method", "HMAC-SHA256")
	req.Header.Set("sign", tuyaSign(c.AccessID, c.AccessSecret, token, t, nonce, method, pathQuery, payload))
	if token != "" {
		req.Header.Set("access_token", token)
	}
	if payload != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	res, err := s.client.Do(req)
	if err != nil {
		return fmt.Errorf("Tuya: %w", err)
	}
	defer res.Body.Close()
	var env struct {
		Success bool            `json:"success"`
		Code    int             `json:"code"`
		Msg     string          `json:"msg"`
		Result  json.RawMessage `json:"result"`
	}
	if err := json.NewDecoder(io.LimitReader(res.Body, 8<<20)).Decode(&env); err != nil {
		return fmt.Errorf("Tuya answered HTTP %d", res.StatusCode)
	}
	if !env.Success {
		return &tuyaError{Code: env.Code, Msg: env.Msg}
	}
	if out != nil {
		return json.Unmarshal(env.Result, out)
	}
	return nil
}

type tuyaError struct {
	Code int
	Msg  string
}

func (e *tuyaError) Error() string {
	switch e.Code {
	case 1004:
		return "Tuya refused the signature: check the access secret"
	case 1106, 2017:
		return "Tuya refused access: check that the cloud project has the IoT Core service and the Smart Life account linked"
	case 28841105:
		return "the Tuya project is not in this data centre: pick the region your Smart Life account uses"
	}
	if e.Msg != "" {
		return "Tuya: " + e.Msg
	}
	return fmt.Sprintf("Tuya error %d", e.Code)
}

// tuyaCall signs with a cached access token, getting a new one when needed or when Tuya says it expired.
func (s *Service) tuyaCall(ctx context.Context, c config.TuyaConfig, method, pathQuery string, body any, out any) error {
	for attempt := 0; attempt < 2; attempt++ {
		token, err := s.tuyaToken(ctx, c, attempt > 0)
		if err != nil {
			return err
		}
		err = s.tuyaRaw(ctx, c, method, pathQuery, token, body, out)
		var te *tuyaError
		if errors.As(err, &te) && (te.Code == 1010 || te.Code == 1011) {
			continue // token invalid or expired: try once with a new one
		}
		return err
	}
	return errors.New("Tuya: could not get a valid token")
}

func (s *Service) tuyaToken(ctx context.Context, c config.TuyaConfig, fresh bool) (string, error) {
	s.tuya.mu.Lock()
	defer s.tuya.mu.Unlock()
	for_ := c.Region + "|" + c.AccessID + "|" + c.AccessSecret
	if !fresh && s.tuya.token != "" && s.tuya.tokenFor == for_ && time.Until(s.tuya.until) > time.Minute {
		return s.tuya.token, nil
	}
	var out struct {
		AccessToken string `json:"access_token"`
		ExpireTime  int    `json:"expire_time"`
	}
	if err := s.tuyaRaw(ctx, c, http.MethodGet, "/v1.0/token?grant_type=1", "", nil, &out); err != nil {
		return "", err
	}
	if out.AccessToken == "" {
		return "", errors.New("Tuya sent no access token")
	}
	if out.ExpireTime <= 0 {
		out.ExpireTime = 3600
	}
	s.tuya.token, s.tuya.tokenFor, s.tuya.until = out.AccessToken, for_, time.Now().Add(time.Duration(out.ExpireTime)*time.Second)
	return s.tuya.token, nil
}

// tuyaDevices lists the linked accounts' devices, cached for a minute.
func (s *Service) tuyaDevices(ctx context.Context, c config.TuyaConfig, fresh bool) ([]tuyaDevice, error) {
	key := c.Region + "|" + c.AccessID
	s.tuya.mu.Lock()
	if !fresh && s.tuya.listFor == key && time.Since(s.tuya.listAt) < time.Minute {
		list := s.tuya.devices
		s.tuya.mu.Unlock()
		return list, nil
	}
	s.tuya.mu.Unlock()
	var all []tuyaDevice
	last := ""
	for page := 0; page < 10; page++ {
		q := map[string]string{"size": "100"}
		if last != "" {
			q["last_row_key"] = last
		}
		var out struct {
			Devices    []tuyaDevice `json:"devices"`
			HasMore    bool         `json:"has_more"`
			LastRowKey string       `json:"last_row_key"`
		}
		if err := s.tuyaCall(ctx, c, http.MethodGet, tuyaPath("/v1.0/iot-01/associated-users/devices", q), nil, &out); err != nil {
			return nil, err
		}
		all = append(all, out.Devices...)
		if !out.HasMore || out.LastRowKey == "" {
			break
		}
		last = out.LastRowKey
	}
	s.tuya.mu.Lock()
	s.tuya.devices, s.tuya.listAt, s.tuya.listFor = all, time.Now(), key
	s.tuya.mu.Unlock()
	return all, nil
}

// tuyaRanges reads a device's numeric ranges (brightness, temperature scale) once and keeps them.
func (s *Service) tuyaRanges(ctx context.Context, c config.TuyaConfig, id string) map[string]tuyaRange {
	s.tuya.mu.Lock()
	if r, ok := s.tuya.ranges[id]; ok {
		s.tuya.mu.Unlock()
		return r
	}
	s.tuya.mu.Unlock()
	var spec struct {
		Functions []struct {
			Code   string `json:"code"`
			Values string `json:"values"`
		} `json:"functions"`
		Status []struct {
			Code   string `json:"code"`
			Values string `json:"values"`
		} `json:"status"`
	}
	out := map[string]tuyaRange{}
	// A refused or failed lookup is kept too (empty, so defaults are used): asking again on every refresh
	// would use up the free plan's calls. Reconnecting Tuya clears it.
	if err := s.tuyaCall(ctx, c, http.MethodGet, "/v1.0/iot-03/devices/"+id+"/specification", nil, &spec); err == nil {
		for _, f := range append(spec.Functions, spec.Status...) {
			var r tuyaRange
			if json.Unmarshal([]byte(f.Values), &r) == nil && r.Max > r.Min {
				out[f.Code] = r
			}
		}
	}
	s.tuya.mu.Lock()
	if s.tuya.ranges == nil {
		s.tuya.ranges = map[string]map[string]tuyaRange{}
	}
	s.tuya.ranges[id] = out
	s.tuya.mu.Unlock()
	return out
}

// tuyaRooms maps device ids to room names from the accounts' homes, refreshed every ten minutes.
func (s *Service) tuyaRooms(ctx context.Context, c config.TuyaConfig, devices []tuyaDevice) map[string]string {
	s.tuya.mu.Lock()
	if s.tuya.rooms != nil && time.Since(s.tuya.roomsAt) < 10*time.Minute {
		r := s.tuya.rooms
		s.tuya.mu.Unlock()
		return r
	}
	s.tuya.mu.Unlock()
	rooms := map[string]string{}
	homes := map[string]bool{}
	for _, d := range devices {
		if d.OwnerID != "" && tuyaDeviceID.MatchString(d.OwnerID) {
			homes[d.OwnerID] = true
		}
	}
	for home := range homes {
		var hr struct {
			Rooms []struct {
				RoomID int64  `json:"room_id"`
				Name   string `json:"name"`
			} `json:"rooms"`
		}
		if s.tuyaCall(ctx, c, http.MethodGet, "/v1.0/homes/"+home+"/rooms", nil, &hr) != nil {
			continue
		}
		for _, r := range hr.Rooms {
			var list []struct {
				ID string `json:"id"`
			}
			if s.tuyaCall(ctx, c, http.MethodGet, fmt.Sprintf("/v1.0/homes/%s/rooms/%d/devices", home, r.RoomID), nil, &list) != nil {
				continue
			}
			for _, d := range list {
				rooms[d.ID] = r.Name
			}
		}
	}
	s.tuya.mu.Lock()
	s.tuya.rooms, s.tuya.roomsAt = rooms, time.Now()
	s.tuya.mu.Unlock()
	return rooms
}

// tuyaPart adds the Tuya devices to snap.
func (s *Service) tuyaPart(ctx context.Context, c config.TuyaConfig, snap *Snapshot) {
	snap.Tuya = TuyaStatus{Configured: c.AccessID != "" && c.AccessSecret != "" && c.Region != "", Region: c.Region, AccessID: c.AccessID}
	if !snap.Tuya.Configured {
		return
	}
	list, err := s.tuyaDevices(ctx, c, false)
	if err != nil {
		snap.Tuya.Error = err.Error()
		return
	}
	snap.Tuya.Connected = true
	rooms := s.tuyaRooms(ctx, c, list)
	for _, d := range list {
		for _, dev := range tuyaToDevices(d, s.tuyaRanges(ctx, c, d.ID), rooms[d.ID]) {
			snap.Devices = append(snap.Devices, dev)
			snap.Tuya.Devices++
		}
	}
}

var (
	tuyaLights   = map[string]bool{"dj": true, "dd": true, "xdd": true, "fwd": true, "dc": true, "tgq": true, "tgkg": true, "fsd": false}
	tuyaSwitches = map[string]bool{"kg": true, "cz": true, "pc": true, "tdq": true, "wkcz": true, "dlq": true}
)

func dpMap(d tuyaDevice) map[string]any {
	m := map[string]any{}
	for _, p := range d.Status {
		m[p.Code] = p.Value
	}
	return m
}

func firstCode(m map[string]any, codes ...string) string {
	for _, c := range codes {
		if _, ok := m[c]; ok {
			return c
		}
	}
	return ""
}

func number(v any) (float64, bool) {
	switch x := v.(type) {
	case float64:
		return x, true
	case string:
		f, err := strconv.ParseFloat(x, 64)
		return f, err == nil
	}
	return 0, false
}

// scaled turns a raw integer reading into its real value (Tuya stores 21.5 °C as 215 with scale 1).
func scaled(raw float64, r tuyaRange) float64 { return raw / math.Pow(10, float64(r.Scale)) }

// tuyaToDevices maps one Tuya device to AuraCore devices. A multi-gang switch becomes one device per gang,
// a temperature and humidity sensor one device per reading.
func tuyaToDevices(d tuyaDevice, ranges map[string]tuyaRange, room string) []Device {
	dp := dpMap(d)
	base := Device{ID: tuyaPrefix + d.ID, Name: d.Name, Room: room, Available: d.Online, State: "unknown"}
	on := func(code string) bool { b, _ := dp[code].(bool); return b }
	switch {
	case tuyaLights[d.Category]:
		code := firstCode(dp, "switch_led", "switch_led_1", "switch", "switch_1")
		if code == "" {
			return nil
		}
		dev := base
		dev.Kind, dev.On = "light", on(code)
		dev.State = map[bool]string{true: "on", false: "off"}[dev.On]
		if bc := firstCode(dp, "bright_value_v2", "bright_value", "bright_value_1"); bc != "" {
			r := ranges[bc]
			if r.Max == 0 {
				r = tuyaRange{Min: 10, Max: 1000}
				if bc == "bright_value" {
					r = tuyaRange{Min: 25, Max: 255}
				}
			}
			dev.Dimmable = true
			if v, ok := number(dp[bc]); ok && dev.On {
				pct := int(math.Round((v - r.Min) / (r.Max - r.Min) * 100))
				pct = max(1, min(100, pct))
				dev.Brightness = &pct
			}
		}
		return []Device{dev}
	case d.Category == "wsdcg" || firstCode(dp, "va_temperature", "temp_current") != "" && firstCode(dp, "switch", "switch_1", "temp_set") == "":
		var out []Device
		if tc := firstCode(dp, "va_temperature", "temp_current"); tc != "" {
			if v, ok := number(dp[tc]); ok {
				r, has := ranges[tc]
				if !has && tc == "va_temperature" {
					r.Scale = 1 // most Tuya climate sensors report tenths
				}
				val := scaled(v, r)
				dev := base
				dev.ID, dev.Kind, dev.Value, dev.Unit, dev.DeviceClass = base.ID+":"+tc, "sensor", &val, "°C", "temperature"
				dev.State = strconv.FormatFloat(val, 'f', -1, 64)
				out = append(out, dev)
			}
		}
		if hc := firstCode(dp, "va_humidity", "humidity_value"); hc != "" {
			if v, ok := number(dp[hc]); ok {
				val := scaled(v, ranges[hc])
				dev := base
				dev.ID, dev.Kind, dev.Value, dev.Unit, dev.DeviceClass = base.ID+":"+hc, "sensor", &val, "%", "humidity"
				dev.Name = d.Name + " (humidity)"
				dev.State = strconv.FormatFloat(val, 'f', -1, 64)
				out = append(out, dev)
			}
		}
		return out
	case d.Category == "mcs":
		open, _ := dp["doorcontact_state"].(bool)
		dev := base
		dev.Kind, dev.DeviceClass, dev.On = "sensor", "door", open
		dev.State = map[bool]string{true: "open", false: "closed"}[open]
		return []Device{dev}
	case d.Category == "cl":
		if _, ok := dp["control"]; !ok {
			return nil
		}
		dev := base
		dev.Kind = "cover"
		if p, ok := number(dp["percent_state"]); ok {
			dev.On = p > 0
		} else {
			dev.On = dp["control"] != "close"
		}
		dev.State = map[bool]string{true: "open", false: "closed"}[dev.On]
		return []Device{dev}
	case d.Category == "wk" || d.Category == "kt" || d.Category == "wkf":
		code := firstCode(dp, "switch", "switch_1")
		dev := base
		dev.Kind, dev.Unit, dev.On = "climate", "°C", code == "" || on(code)
		dev.State = map[bool]string{true: "heat", false: "off"}[dev.On]
		if tc := firstCode(dp, "temp_current"); tc != "" {
			if v, ok := number(dp[tc]); ok {
				val := scaled(v, ranges[tc])
				dev.Value = &val
			}
		}
		if ts := firstCode(dp, "temp_set"); ts != "" {
			if v, ok := number(dp[ts]); ok {
				val := scaled(v, ranges[ts])
				dev.Target = &val
			}
		}
		return []Device{dev}
	case d.Category == "fs":
		code := firstCode(dp, "switch", "switch_1")
		if code == "" {
			return nil
		}
		dev := base
		dev.Kind, dev.On = "fan", on(code)
		dev.State = map[bool]string{true: "on", false: "off"}[dev.On]
		return []Device{dev}
	default:
		// Switches, sockets, power strips and anything else with on/off: one device per gang.
		var gangs []string
		for i := 1; i <= 8; i++ {
			if _, ok := dp["switch_"+strconv.Itoa(i)].(bool); ok {
				gangs = append(gangs, "switch_"+strconv.Itoa(i))
			}
		}
		if len(gangs) == 0 {
			if _, ok := dp["switch"].(bool); ok {
				gangs = []string{"switch"}
			}
		}
		if len(gangs) == 0 && !tuyaSwitches[d.Category] {
			return nil
		}
		var out []Device
		for i, g := range gangs {
			dev := base
			dev.Kind, dev.On = "switch", on(g)
			dev.State = map[bool]string{true: "on", false: "off"}[dev.On]
			if len(gangs) > 1 {
				dev.ID, dev.Name = base.ID+":"+g, fmt.Sprintf("%s %d", d.Name, i+1)
			}
			out = append(out, dev)
		}
		return out
	}
}

// tuyaDo sends a command to a Tuya device: on, off, toggle, brightness (0–100) or temperature.
func (s *Service) tuyaDo(ctx context.Context, a Action) error {
	rest := strings.TrimPrefix(a.EntityID, tuyaPrefix)
	id, gang, _ := strings.Cut(rest, ":")
	if !tuyaDeviceID.MatchString(id) || (gang != "" && !tuyaCode.MatchString(gang)) {
		return ErrBadArgs
	}
	c := s.settings().Tuya
	list, err := s.tuyaDevices(ctx, c, false)
	if err != nil {
		return err
	}
	var d *tuyaDevice
	for i := range list {
		if list[i].ID == id {
			d = &list[i]
		}
	}
	if d == nil {
		return ErrBadArgs
	}
	dp := dpMap(*d)
	ranges := s.tuyaRanges(ctx, c, id)
	var cmds []tuyaDP
	onCode := gang
	if onCode == "" || !strings.HasPrefix(onCode, "switch") {
		onCode = firstCode(dp, "switch_led", "switch_led_1", "switch", "switch_1")
	}
	switch a.Action {
	case "on", "off", "toggle":
		want := a.Action == "on"
		if d.Category == "cl" {
			if a.Action == "toggle" {
				want = dp["control"] == "close"
				if p, ok := number(dp["percent_state"]); ok {
					want = p == 0
				}
			}
			cmds = []tuyaDP{{"control", map[bool]string{true: "open", false: "close"}[want]}}
			break
		}
		if onCode == "" {
			return ErrBadArgs
		}
		if a.Action == "toggle" {
			cur, _ := dp[onCode].(bool)
			want = !cur
		}
		cmds = []tuyaDP{{onCode, want}}
	case "brightness":
		bc := firstCode(dp, "bright_value_v2", "bright_value", "bright_value_1")
		if bc == "" || a.Value == nil || onCode == "" {
			return ErrBadArgs
		}
		pct := math.Max(0, math.Min(100, math.Round(*a.Value)))
		if pct == 0 {
			cmds = []tuyaDP{{onCode, false}}
			break
		}
		r := ranges[bc]
		if r.Max == 0 {
			r = tuyaRange{Min: 10, Max: 1000}
			if bc == "bright_value" {
				r = tuyaRange{Min: 25, Max: 255}
			}
		}
		cmds = []tuyaDP{{onCode, true}, {bc, int(math.Round(r.Min + (r.Max-r.Min)*pct/100))}}
	case "temperature":
		if _, ok := dp["temp_set"]; !ok || a.Value == nil || *a.Value < 5 || *a.Value > 35 {
			return ErrBadArgs
		}
		r := ranges["temp_set"]
		cmds = []tuyaDP{{"temp_set", int(math.Round(*a.Value * math.Pow(10, float64(r.Scale))))}}
	default:
		return ErrBadArgs
	}
	var ok bool
	if err := s.tuyaCall(ctx, c, http.MethodPost, "/v1.0/iot-03/devices/"+id+"/commands", map[string]any{"commands": cmds}, &ok); err != nil {
		return err
	}
	// Show the change at once: update the cached state, and read fresh on the next snapshot.
	s.tuya.mu.Lock()
	for i := range s.tuya.devices {
		if s.tuya.devices[i].ID == id {
			for _, cmd := range cmds {
				for k := range s.tuya.devices[i].Status {
					if s.tuya.devices[i].Status[k].Code == cmd.Code {
						s.tuya.devices[i].Status[k].Value = toJSONValue(cmd.Value)
					}
				}
			}
		}
	}
	s.tuya.mu.Unlock()
	return nil
}

// toJSONValue makes a command value look like one decoded from JSON (ints become float64).
func toJSONValue(v any) any {
	if i, ok := v.(int); ok {
		return float64(i)
	}
	return v
}

// resetTuya forgets the cached token, devices, rooms and ranges (new keys, or Tuya turned off).
func (s *Service) resetTuya() {
	s.tuya.mu.Lock()
	defer s.tuya.mu.Unlock()
	s.tuya.token, s.tuya.tokenFor, s.tuya.until = "", "", time.Time{}
	s.tuya.devices, s.tuya.listFor, s.tuya.listAt = nil, "", time.Time{}
	s.tuya.rooms, s.tuya.ranges = nil, nil
}

// ConnectTuya checks the project's keys by listing the devices, then saves them. Returns how many devices it saw.
func (s *Service) ConnectTuya(ctx context.Context, c config.TuyaConfig) (int, error) {
	if _, ok := TuyaRegions[c.Region]; !ok && tuyaBaseForTest == "" {
		return 0, errors.New("pick the Tuya data centre (region)")
	}
	if c.AccessID == "" || c.AccessSecret == "" {
		return 0, errors.New("enter the access ID and secret")
	}
	s.resetTuya()
	list, err := s.tuyaDevices(ctx, c, true)
	if err != nil {
		s.resetTuya()
		return 0, err
	}
	if _, err := s.store.Update(func(cfg *config.Config) error {
		cfg.SmartHome.Tuya = c
		return nil
	}); err != nil {
		return 0, err
	}
	return len(list), nil
}

// ForgetTuya disconnects Tuya from AuraCore (the devices keep working in Smart Life).
func (s *Service) ForgetTuya() error {
	s.resetTuya()
	_, err := s.store.Update(func(cfg *config.Config) error {
		cfg.SmartHome.Tuya = config.TuyaConfig{}
		return nil
	})
	return err
}
