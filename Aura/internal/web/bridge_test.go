package web

import (
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"
)

func TestBridgeDevices(t *testing.T) {
	b, v := 30, 21.5
	list := bridgeDevices([]home.Device{
		{ID: "hue:1", Name: "Lamp", Kind: "light", Dimmable: true, Brightness: &b, On: true},
		{ID: "hue:2", Name: "Off lamp", Kind: "light", Dimmable: true},
		{ID: "mqtt:plug", Name: "Plug", Kind: "switch"},
		{ID: "mqtt:hall", Name: "Hall", Kind: "sensor", Unit: "°C", Value: &v},
		{ID: "matter:1:2", Name: "Already Matter", Kind: "light"},
		{ID: "sonos:x", Name: "Speaker", Kind: "media"},
		{ID: "hue:hidden", Name: "Hidden", Kind: "switch"},
	}, []string{"hue:hidden"})
	if len(list) != 4 || *list[0].Level != 30 || *list[1].Level != 100 || list[3].DeviceClass != "temperature" {
		t.Fatalf("%+v", list)
	}
	for _, p := range []uint32{0, 11111111, 12345678, 87654321, 99999999} {
		if validPasscode(p) {
			t.Fatalf("%d accepted", p)
		}
	}
	if !validPasscode(20202021) {
		t.Fatal("good passcode refused")
	}
}
