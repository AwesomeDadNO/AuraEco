package home

import (
	"bufio"
	"context"
	"net"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// fakeBroker speaks just enough MQTT: CONNACK, SUBACK with the retained messages that match, and it records PUBLISHes.
type fakeBroker struct {
	ln        net.Listener
	retained  map[string]string
	mu        sync.Mutex
	published []string
	password  string
}

func startFakeBroker(t *testing.T, retained map[string]string) *fakeBroker {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	b := &fakeBroker{ln: ln, retained: retained, password: "secret"}
	t.Cleanup(func() { ln.Close() })
	go func() {
		for {
			conn, err := ln.Accept()
			if err != nil {
				return
			}
			go b.serve(conn)
		}
	}()
	return b
}

func (b *fakeBroker) serve(conn net.Conn) {
	defer conn.Close()
	c := &mqttClient{conn: conn, r: bufio.NewReader(conn)}
	for {
		kind, body, err := c.readPacket()
		if err != nil {
			return
		}
		switch kind & 0xF0 {
		case 0x10: // CONNECT: accept only the right password
			code := byte(5)
			if strings.Contains(string(body), b.password) {
				code = 0
			}
			_ = c.write([]byte{0x20, 2, 0, code})
		case 0x80: // SUBSCRIBE
			_ = c.write(mqttPacket(0x90, []byte{body[0], body[1], 0}))
			rest := body[2:]
			for len(rest) > 2 {
				n := int(rest[0])<<8 | int(rest[1])
				filter := string(rest[2 : 2+n])
				rest = rest[3+n:]
				for topic, payload := range b.retained {
					if filter == topic || (strings.HasSuffix(filter, "/#") && strings.HasPrefix(topic, strings.TrimSuffix(filter, "#"))) {
						_ = c.write(mqttPacket(0x31, append(mqttString(topic), payload...)))
					}
				}
			}
		case 0x30: // PUBLISH from AuraCore
			n := int(body[0])<<8 | int(body[1])
			b.mu.Lock()
			b.published = append(b.published, string(body[2:2+n])+" "+string(body[2+n:]))
			b.mu.Unlock()
		case 0xC0:
			_ = c.write([]byte{0xD0, 0})
		}
	}
}

func TestMQTTDiscoveryZigbee(t *testing.T) {
	broker := startFakeBroker(t, map[string]string{
		// zigbee2mqtt: a JSON-schema light, a contact sensor, a temperature sensor and a thermostat.
		"homeassistant/light/0x00158d0001/light/config": `{"name":null,"unique_id":"0x00158d0001_light_zigbee2mqtt","schema":"json",
			"state_topic":"zigbee2mqtt/Taklampe","command_topic":"zigbee2mqtt/Taklampe/set","brightness":true,"brightness_scale":254,
			"availability":[{"topic":"zigbee2mqtt/bridge/state","value_template":"{{ value_json.state }}"}],
			"device":{"name":"Taklampe","suggested_area":"Stue"}}`,
		"homeassistant/binary_sensor/0x00158d0002/contact/config": `{"name":"Contact","unique_id":"0x00158d0002_contact_zigbee2mqtt",
			"state_topic":"zigbee2mqtt/Ytterdør","value_template":"{{ value_json.contact }}","payload_on":false,"payload_off":true,"device_class":"door",
			"device":{"name":"Ytterdør"}}`,
		"homeassistant/sensor/0x00158d0003/temperature/config": `{"name":"Temperature","unique_id":"0x00158d0003_temperature_zigbee2mqtt",
			"state_topic":"zigbee2mqtt/Bad","value_template":"{{ value_json['temperature'] }}","unit_of_measurement":"°C","device_class":"temperature",
			"device":{"name":"Bad"}}`,
		"homeassistant/climate/zwave_7/thermostat/config": `{"~":"zwave/Gulvvarme","name":"Thermostat","unique_id":"zwavejs2mqtt_7_thermostat",
			"current_temperature_topic":"~/sensor","current_temperature_template":"{{ value_json.value }}",
			"temperature_state_topic":"~/setpoint","temperature_state_template":"{{ value_json.value }}","temperature_command_topic":"~/setpoint/set",
			"mode_state_topic":"~/mode","mode_command_topic":"~/mode/set","modes":["off","heat"],"device":{"name":"Gulvvarme","suggested_area":"Bad"}}`,
		"zigbee2mqtt/bridge/state": `{"state":"online"}`,
		"zigbee2mqtt/Taklampe":     `{"state":"ON","brightness":127,"linkquality":80}`,
		"zigbee2mqtt/Ytterdør":     `{"contact":false,"battery":90}`,
		"zigbee2mqtt/Bad":          `{"temperature":22.4,"humidity":51}`,
		"zwave/Gulvvarme/sensor":   `{"value":21.5}`,
		"zwave/Gulvvarme/setpoint": `{"value":23}`,
		"zwave/Gulvvarme/mode":     `heat`,
	})
	store, err := config.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	s := New(store)
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	addr := "mqtt://" + broker.ln.Addr().String()
	if err := s.ConnectMQTT(ctx, config.MQTTConfig{Broker: addr, User: "aura", Password: "wrong"}); err == nil || !strings.Contains(err.Error(), "password") {
		t.Fatalf("wrong password: %v", err)
	}
	if err := s.ConnectMQTT(ctx, config.MQTTConfig{Broker: addr, User: "aura", Password: "secret"}); err != nil {
		t.Fatal(err)
	}
	go s.RunMQTT(ctx)

	var by map[string]Device
	for i := 0; i < 50; i++ {
		snap := Snapshot{}
		s.mqttPart(store.Get().SmartHome.MQTT, &snap)
		by = map[string]Device{}
		for _, d := range snap.Devices {
			by[d.ID] = d
		}
		if d, ok := by["mqtt:zwavejs2mqtt_7_thermostat"]; ok && d.Value != nil && by["mqtt:0x00158d0001_light_zigbee2mqtt"].Brightness != nil {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	lamp := by["mqtt:0x00158d0001_light_zigbee2mqtt"]
	if lamp.Name != "Taklampe" || lamp.Room != "Stue" || !lamp.On || lamp.Brightness == nil || *lamp.Brightness != 50 || !lamp.Available {
		t.Fatalf("lamp: %+v", lamp)
	}
	if door := by["mqtt:0x00158d0002_contact_zigbee2mqtt"]; door.Name != "Ytterdør Contact" || !door.On || door.DeviceClass != "door" {
		t.Fatalf("door (contact false = open): %+v", door)
	}
	if temp := by["mqtt:0x00158d0003_temperature_zigbee2mqtt"]; temp.Value == nil || *temp.Value != 22.4 || temp.Unit != "°C" {
		t.Fatalf("temperature: %+v", temp)
	}
	th := by["mqtt:zwavejs2mqtt_7_thermostat"]
	if th.Kind != "climate" || *th.Target != 23 || *th.Value != 21.5 || !th.On || th.Room != "Bad" {
		t.Fatalf("thermostat: %+v", th)
	}

	pct, deg := 100.0, 21.0
	for _, a := range []Action{{EntityID: lamp.ID, Action: "brightness", Value: &pct}, {EntityID: lamp.ID, Action: "toggle"},
		{EntityID: th.ID, Action: "temperature", Value: &deg}, {EntityID: th.ID, Action: "off"}} {
		if err := s.Do(ctx, a); err != nil {
			t.Fatalf("%+v: %v", a, err)
		}
	}
	if err := s.Do(ctx, Action{EntityID: "mqtt:0x00158d0003_temperature_zigbee2mqtt", Action: "on"}); err != ErrBadArgs {
		t.Fatalf("a sensor cannot be switched: %v", err)
	}
	time.Sleep(200 * time.Millisecond)
	broker.mu.Lock()
	got := strings.Join(broker.published, " | ")
	broker.mu.Unlock()
	want := `zigbee2mqtt/Taklampe/set {"state":"ON","brightness":254} | zigbee2mqtt/Taklampe/set {"state":"OFF"} | zwave/Gulvvarme/setpoint/set 21 | zwave/Gulvvarme/mode/set off`
	if got != want {
		t.Fatalf("published:\n%s\nwant\n%s", got, want)
	}
}

func TestApplyTemplate(t *testing.T) {
	for _, c := range []struct{ tpl, payload, want string }{
		{"{{ value_json.state }}", `{"state":"ON"}`, "ON"},
		{"{{ value_json['temperature'] | round(1) }}", `{"temperature":21.25}`, "21.25"},
		{"{{ value_json.a.b }}", `{"a":{"b":true}}`, "true"},
		{"", "closed", "closed"},
	} {
		if got, _ := applyTemplate(c.tpl, []byte(c.payload)); got != c.want {
			t.Errorf("%s: %q, want %q", c.tpl, got, c.want)
		}
	}
}
