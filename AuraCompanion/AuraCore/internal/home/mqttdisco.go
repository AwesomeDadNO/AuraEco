package home

// Zigbee (zigbee2mqtt) and Z-Wave (Z-Wave JS UI) through an MQTT broker. Both announce their devices with
// Home Assistant's MQTT discovery format (<prefix>/<component>/…/config), so AuraCore reads that: lights,
// switches, sensors, door/motion sensors, covers and thermostats, with their state and command topics.

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

const mqttPrefix = "mqtt:"

var (
	mqttIDChars   = regexp.MustCompile(`[^A-Za-z0-9_.-]+`)
	templatePath  = regexp.MustCompile(`value_json((?:\.[A-Za-z_][A-Za-z0-9_]*|\[['"][^'"]+['"]\])+)`)
	templatePart  = regexp.MustCompile(`\.([A-Za-z_][A-Za-z0-9_]*)|\[['"]([^'"]+)['"]\]`)
	mqttComponent = map[string]bool{"light": true, "switch": true, "sensor": true, "binary_sensor": true, "cover": true, "climate": true, "fan": true}
)

// MQTTStatus is the MQTT part of the snapshot, for the dashboard.
type MQTTStatus struct {
	Configured bool   `json:"configured"`
	Connected  bool   `json:"connected"`
	Broker     string `json:"broker,omitempty"`
	Devices    int    `json:"devices"`
	Error      string `json:"error,omitempty"`
}

// mqttEntity is one discovered entity, from its discovery config.
type mqttEntity struct {
	ID, Component, Name, Room, DeviceClass, Unit                      string
	StateTopic, StateTemplate, CommandTopic, Schema                   string
	PayloadOn, PayloadOff, StateOn, StateOff                          string
	BrightnessStateTopic, BrightnessTemplate, BrightnessCommandTopic  string
	BrightnessScale                                                   float64
	PositionTopic, PositionTemplate, PayloadOpen, PayloadClose        string
	TempStateTopic, TempStateTemplate, TempCommandTopic               string
	CurrentTempTopic, CurrentTempTemplate, ModeStateTopic, ModeCmd    string
	ModeTemplate, AvailabilityTopic, AvailabilityTemplate, PayloadAvl string
	Modes                                                             []string
}

type mqttState struct {
	mu         sync.Mutex
	client     *mqttClient
	entities   map[string]*mqttEntity // by discovery topic
	values     map[string][]byte      // latest payload per topic
	subscribed map[string]bool
	connected  bool
	err        string
}

// anyString turns a discovery value (string, bool or number) into the text a payload is compared with.
func anyString(v any, def string) string {
	switch x := v.(type) {
	case nil:
		return def
	case string:
		return x
	case bool:
		return strconv.FormatBool(x)
	case float64:
		return strconv.FormatFloat(x, 'f', -1, 64)
	}
	return def
}

// expandTopic resolves "~" (the discovery base topic) in a topic.
func expandTopic(t, base string) string {
	if strings.HasPrefix(t, "~") {
		return base + t[1:]
	}
	if strings.HasSuffix(t, "~") {
		return t[:len(t)-1] + base
	}
	return t
}

func parseDiscovery(topic string, payload []byte) (*mqttEntity, bool) {
	parts := strings.Split(topic, "/")
	if len(parts) < 4 || parts[len(parts)-1] != "config" || !mqttComponent[parts[1]] {
		return nil, false
	}
	var c map[string]any
	if json.Unmarshal(payload, &c) != nil {
		return nil, false
	}
	str := func(keys ...string) string {
		for _, k := range keys {
			if v, ok := c[k].(string); ok {
				return v
			}
		}
		return ""
	}
	base := str("~")
	t := func(keys ...string) string { return expandTopic(str(keys...), base) }
	e := &mqttEntity{Component: parts[1], DeviceClass: str("device_class", "dev_cla"), Unit: str("unit_of_measurement", "unit_of_meas"),
		StateTopic: t("state_topic", "stat_t"), StateTemplate: str("value_template", "val_tpl", "state_value_template", "stat_val_tpl"),
		CommandTopic: t("command_topic", "cmd_t"), Schema: str("schema"),
		PayloadOn: anyString(c["payload_on"], "ON"), PayloadOff: anyString(c["payload_off"], "OFF"),
		BrightnessStateTopic: t("brightness_state_topic", "bri_stat_t"), BrightnessTemplate: str("brightness_value_template", "bri_val_tpl"),
		BrightnessCommandTopic: t("brightness_command_topic", "bri_cmd_t"), BrightnessScale: 255,
		PositionTopic: t("position_topic", "pos_t"), PositionTemplate: str("position_template", "pos_tpl"),
		PayloadOpen: anyString(c["payload_open"], "OPEN"), PayloadClose: anyString(c["payload_close"], "CLOSE"),
		TempStateTopic: t("temperature_state_topic", "temp_stat_t"), TempStateTemplate: str("temperature_state_template", "temp_stat_tpl"),
		TempCommandTopic: t("temperature_command_topic", "temp_cmd_t"), CurrentTempTopic: t("current_temperature_topic", "curr_temp_t"),
		CurrentTempTemplate: str("current_temperature_template", "curr_temp_tpl"), ModeStateTopic: t("mode_state_topic", "mode_stat_t"),
		ModeTemplate: str("mode_state_template", "mode_stat_tpl"), ModeCmd: t("mode_command_topic", "mode_cmd_t"),
		AvailabilityTopic: t("availability_topic", "avty_t"), AvailabilityTemplate: str("availability_template", "avty_tpl"),
		PayloadAvl: anyString(c["payload_available"], "online")}
	e.StateOn, e.StateOff = anyString(c["state_on"], e.PayloadOn), anyString(c["state_off"], e.PayloadOff)
	if e.Component == "binary_sensor" {
		e.StateOn, e.StateOff = e.PayloadOn, e.PayloadOff
	}
	if v, ok := c["brightness_scale"].(float64); ok && v > 0 {
		e.BrightnessScale = v
	}
	if list, ok := c["availability"].([]any); ok && e.AvailabilityTopic == "" && len(list) > 0 {
		if a, ok := list[0].(map[string]any); ok {
			e.AvailabilityTopic = expandTopic(anyString(a["topic"], ""), base)
			e.AvailabilityTemplate = anyString(a["value_template"], "")
			e.PayloadAvl = anyString(a["payload_available"], "online")
		}
	}
	if modes, ok := c["modes"].([]any); ok {
		for _, m := range modes {
			e.Modes = append(e.Modes, anyString(m, ""))
		}
	}
	dev, _ := c["device"].(map[string]any)
	if dev == nil {
		dev, _ = c["dev"].(map[string]any)
	}
	devName := anyString(dev["name"], "")
	e.Room = anyString(dev["suggested_area"], anyString(dev["sa"], ""))
	name := anyString(c["name"], "")
	switch {
	case name == "" || name == devName:
		e.Name = devName
	case devName != "" && !strings.HasPrefix(name, devName):
		e.Name = devName + " " + name
	default:
		e.Name = name
	}
	if e.Name == "" {
		e.Name = parts[len(parts)-2]
	}
	uid := anyString(c["unique_id"], anyString(c["uniq_id"], strings.Join(parts[1:len(parts)-1], "_")))
	e.ID = mqttPrefix + strings.Trim(mqttIDChars.ReplaceAllString(uid, "_"), "_")
	return e, true
}

// applyTemplate reads value_json.a.b / value_json['a'] from a JSON payload; without a template it is the payload.
func applyTemplate(tpl string, payload []byte) (string, bool) {
	if tpl == "" || !strings.Contains(tpl, "value_json") {
		return strings.TrimSpace(string(payload)), len(payload) > 0
	}
	m := templatePath.FindStringSubmatch(tpl)
	if m == nil {
		return "", false
	}
	var v any
	if json.Unmarshal(payload, &v) != nil {
		return "", false
	}
	for _, p := range templatePart.FindAllStringSubmatch(m[1], -1) {
		key := p[1]
		if key == "" {
			key = p[2]
		}
		obj, ok := v.(map[string]any)
		if !ok {
			return "", false
		}
		if v, ok = obj[key]; !ok {
			return "", false
		}
	}
	return anyString(v, ""), v != nil
}

func (st *mqttState) value(topic, tpl string) (string, bool) {
	if topic == "" {
		return "", false
	}
	p, ok := st.values[topic]
	if !ok {
		return "", false
	}
	return applyTemplate(tpl, p)
}

func (st *mqttState) device(e *mqttEntity) Device {
	d := Device{ID: e.ID, Name: e.Name, Room: e.Room, DeviceClass: e.DeviceClass, Unit: e.Unit, Available: true}
	if e.AvailabilityTopic != "" {
		if v, ok := st.value(e.AvailabilityTopic, e.AvailabilityTemplate); ok {
			d.Available = v == e.PayloadAvl
		}
	}
	num := func(s string, ok bool) *float64 {
		if !ok {
			return nil
		}
		f, err := strconv.ParseFloat(strings.TrimSpace(s), 64)
		if err != nil {
			return nil
		}
		return &f
	}
	switch e.Component {
	case "light":
		d.Kind = "light"
		if e.Schema == "json" {
			if raw, ok := st.values[e.StateTopic]; ok {
				var j struct {
					State      string   `json:"state"`
					Brightness *float64 `json:"brightness"`
				}
				if json.Unmarshal(raw, &j) == nil {
					d.On = strings.EqualFold(j.State, "ON")
					if j.Brightness != nil {
						d.Dimmable = true
						if d.On {
							pct := int(math.Round(*j.Brightness / e.BrightnessScale * 100))
							d.Brightness = &pct
						}
					}
				}
			}
		} else {
			v, _ := st.value(e.StateTopic, e.StateTemplate)
			d.On = v == e.StateOn
			d.Dimmable = e.BrightnessCommandTopic != ""
			if b := num(st.value(e.BrightnessStateTopic, e.BrightnessTemplate)); b != nil && d.On {
				pct := int(math.Round(*b / e.BrightnessScale * 100))
				d.Brightness = &pct
			}
		}
	case "switch", "fan":
		d.Kind = e.Component
		v, _ := st.value(e.StateTopic, e.StateTemplate)
		d.On = v == e.StateOn
	case "sensor":
		d.Kind = "sensor"
		d.Value = num(st.value(e.StateTopic, e.StateTemplate))
		if d.Value == nil {
			d.State = "unknown"
		}
	case "binary_sensor":
		d.Kind = "sensor"
		v, _ := st.value(e.StateTopic, e.StateTemplate)
		d.On = v == e.StateOn
		if d.DeviceClass == "" {
			d.DeviceClass = "binary"
		}
	case "cover":
		d.Kind = "cover"
		if p := num(st.value(e.PositionTopic, e.PositionTemplate)); p != nil {
			d.On = *p > 0
		} else {
			v, _ := st.value(e.StateTopic, e.StateTemplate)
			d.On = !strings.EqualFold(v, "closed") && v != ""
		}
	case "climate":
		d.Kind, d.On = "climate", true
		d.Target = num(st.value(e.TempStateTopic, e.TempStateTemplate))
		d.Value = num(st.value(e.CurrentTempTopic, e.CurrentTempTemplate))
		if m, ok := st.value(e.ModeStateTopic, e.ModeTemplate); ok {
			d.On = m != "off"
		}
		if d.Unit == "" {
			d.Unit = "°C"
		}
	}
	if d.State == "" {
		d.State = map[bool]string{true: "on", false: "off"}[d.On]
	}
	return d
}

// handle stores a message: a discovery config adds (or, when empty, removes) an entity; anything else is state.
func (st *mqttState) handle(prefix string, m mqttMessage) {
	st.mu.Lock()
	defer st.mu.Unlock()
	if strings.HasPrefix(m.Topic, prefix+"/") && strings.HasSuffix(m.Topic, "/config") {
		if len(m.Payload) == 0 {
			delete(st.entities, m.Topic)
			return
		}
		// parseDiscovery reads "<prefix>/<component>/…/config"; the prefix itself may have several parts.
		e, ok := parseDiscovery("p/"+strings.TrimPrefix(m.Topic, prefix+"/"), m.Payload)
		if !ok {
			return
		}
		st.entities[m.Topic] = e
		var topics []string
		for _, t := range []string{e.StateTopic, e.BrightnessStateTopic, e.PositionTopic, e.TempStateTopic, e.CurrentTempTopic, e.ModeStateTopic, e.AvailabilityTopic} {
			if t != "" && !st.subscribed[t] {
				st.subscribed[t] = true
				topics = append(topics, t)
			}
		}
		if len(topics) > 0 && st.client != nil {
			go func(c *mqttClient) { _ = c.subscribe(topics...) }(st.client)
		}
		return
	}
	st.values[m.Topic] = append([]byte(nil), m.Payload...)
}

// RunMQTT keeps a connection to the configured broker, reconnecting when it drops or the settings change.
func (s *Service) RunMQTT(ctx context.Context) {
	backoff := 5 * time.Second
	for ctx.Err() == nil {
		c := s.settings().MQTT
		if c.Broker == "" {
			s.setMQTT(nil, false, "")
			select {
			case <-ctx.Done():
				return
			case <-time.After(5 * time.Second):
			}
			continue
		}
		run, cancel := context.WithCancel(ctx)
		// Reconnect when the settings change.
		go func(want config.MQTTConfig) {
			for run.Err() == nil {
				time.Sleep(3 * time.Second)
				if s.settings().MQTT != want {
					cancel()
				}
			}
		}(c)
		err := s.mqttSession(run, c)
		cancel()
		if ctx.Err() != nil {
			return
		}
		if err != nil {
			s.setMQTT(nil, false, err.Error())
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(backoff):
		}
		backoff = min(backoff*2, time.Minute)
	}
}

func (s *Service) setMQTT(c *mqttClient, connected bool, errText string) {
	st := s.mqttSt()
	st.mu.Lock()
	st.client, st.connected, st.err = c, connected, errText
	if c == nil && !connected {
		st.entities, st.values, st.subscribed = map[string]*mqttEntity{}, map[string][]byte{}, map[string]bool{}
	}
	st.mu.Unlock()
}

func (s *Service) mqttSt() *mqttState {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.mqtt == nil {
		s.mqtt = &mqttState{entities: map[string]*mqttEntity{}, values: map[string][]byte{}, subscribed: map[string]bool{}}
	}
	return s.mqtt
}

func mqttDiscoveryPrefix(c config.MQTTConfig) string {
	if c.Prefix != "" {
		return c.Prefix
	}
	return "homeassistant"
}

func (s *Service) mqttSession(ctx context.Context, c config.MQTTConfig) error {
	dial, cancel := context.WithTimeout(ctx, 10*time.Second)
	client, err := mqttDial(dial, c.Broker, c.User, c.Password)
	cancel()
	if err != nil {
		return err
	}
	defer client.close()
	s.setMQTT(nil, false, "")
	s.setMQTT(client, true, "")
	prefix := mqttDiscoveryPrefix(c)
	if err := client.subscribe(prefix + "/#"); err != nil {
		return err
	}
	st := s.mqttSt()
	err = client.run(ctx, func(m mqttMessage) { st.handle(prefix, m) })
	s.setMQTT(nil, false, "")
	if ctx.Err() != nil {
		return nil
	}
	return fmt.Errorf("the MQTT connection dropped: %w", err)
}

func (s *Service) mqttPart(c config.MQTTConfig, snap *Snapshot) {
	snap.MQTT = MQTTStatus{Configured: c.Broker != "", Broker: c.Broker}
	if c.Broker == "" {
		return
	}
	st := s.mqttSt()
	st.mu.Lock()
	defer st.mu.Unlock()
	snap.MQTT.Connected, snap.MQTT.Error = st.connected, st.err
	for _, e := range st.entities {
		snap.Devices = append(snap.Devices, st.device(e))
		snap.MQTT.Devices++
	}
}

// mqttDo publishes the command for an action on one entity.
func (s *Service) mqttDo(a Action) error {
	st := s.mqttSt()
	st.mu.Lock()
	var e *mqttEntity
	for _, x := range st.entities {
		if x.ID == a.EntityID {
			e = x
		}
	}
	client := st.client
	var cur Device
	if e != nil {
		cur = st.device(e)
	}
	st.mu.Unlock()
	if e == nil {
		return ErrBadArgs
	}
	if client == nil {
		return errors.New("the MQTT broker is not connected")
	}
	topic, payload := e.CommandTopic, ""
	switch a.Action {
	case "on", "off", "toggle":
		on := a.Action == "on" || (a.Action == "toggle" && !cur.On)
		switch e.Component {
		case "light":
			if e.Schema == "json" {
				payload = map[bool]string{true: `{"state":"ON"}`, false: `{"state":"OFF"}`}[on]
			} else {
				payload = map[bool]string{true: e.PayloadOn, false: e.PayloadOff}[on]
			}
		case "switch", "fan":
			payload = map[bool]string{true: e.PayloadOn, false: e.PayloadOff}[on]
		case "cover":
			payload = map[bool]string{true: e.PayloadOpen, false: e.PayloadClose}[on]
		case "climate":
			if e.ModeCmd == "" || len(e.Modes) == 0 {
				return ErrBadArgs
			}
			topic, payload = e.ModeCmd, "off"
			if on {
				payload = "heat"
				if !slices.Contains(e.Modes, "heat") {
					payload = e.Modes[0]
				}
			}
		default:
			return ErrBadArgs
		}
	case "brightness":
		if e.Component != "light" || a.Value == nil {
			return ErrBadArgs
		}
		pct := math.Max(0, math.Min(100, math.Round(*a.Value)))
		level := int(math.Round(pct / 100 * e.BrightnessScale))
		switch {
		case e.Schema == "json" && pct == 0:
			payload = `{"state":"OFF"}`
		case e.Schema == "json":
			payload = fmt.Sprintf(`{"state":"ON","brightness":%d}`, level)
		case e.BrightnessCommandTopic != "":
			topic, payload = e.BrightnessCommandTopic, strconv.Itoa(level)
		default:
			return ErrBadArgs
		}
	case "temperature":
		if e.Component != "climate" || e.TempCommandTopic == "" || a.Value == nil || *a.Value < 5 || *a.Value > 35 {
			return ErrBadArgs
		}
		topic, payload = e.TempCommandTopic, strconv.FormatFloat(*a.Value, 'f', -1, 64)
	default:
		return ErrBadArgs
	}
	if topic == "" {
		return ErrBadArgs
	}
	return client.publish(topic, []byte(payload))
}

// ConnectMQTT checks the broker and saves it; the background connection then picks it up.
func (s *Service) ConnectMQTT(ctx context.Context, c config.MQTTConfig) error {
	client, err := mqttDial(ctx, c.Broker, c.User, c.Password)
	if err != nil {
		return err
	}
	client.close()
	_, err = s.store.Update(func(cfg *config.Config) error {
		cfg.SmartHome.MQTT = c
		return nil
	})
	return err
}

// ForgetMQTT disconnects the broker.
func (s *Service) ForgetMQTT() error {
	_, err := s.store.Update(func(cfg *config.Config) error {
		cfg.SmartHome.MQTT = config.MQTTConfig{}
		return nil
	})
	return err
}
