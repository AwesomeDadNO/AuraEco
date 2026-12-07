package config

import "testing"

func TestTailnetDeviceTagFollowsDeviceTypeAndPlatform(t *testing.T) {
	tests := []struct {
		name   string
		device Device
		want   string
	}{
		{"desktop app", Device{Application: "auraamp", Type: "DESKTOP_MACOS"}, "tag:desktop"},
		{"phone app", Device{Application: "auraremote", Type: "PHONE"}, "tag:mobile"},
		{"tablet app", Device{Application: "aurabox", Type: "TABLET"}, "tag:tablet"},
		{"television", Device{Application: "aurabox", Type: "ANDROID_TV"}, "tag:tablet"},
		{"AMP platform desktop", Device{Application: "auraamp", Type: "AMP", Platform: "Windows"}, "tag:desktop"},
		{"REMOTE platform tablet", Device{Application: "auraremote", Type: "REMOTE", Platform: "iPadOS"}, "tag:tablet"},
		{"missing type fallback", Device{Application: "auraremote"}, "tag:mobile"},
	}
	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			got, ok := TailnetDeviceTag(test.device)
			if !ok || got != test.want {
				t.Fatalf("TailnetDeviceTag(%+v) = %q, %v; want %q", test.device, got, ok, test.want)
			}
		})
	}
	if _, ok := TailnetDeviceTag(Device{Type: "unknown"}); ok {
		t.Fatal("unsupported explicit device type must not be guessed")
	}
}

func TestManagedTailnetDeviceTagsOnlyIncludeDeviceTypes(t *testing.T) {
	got := ManagedTailnetDeviceTags()
	want := []string{"tag:desktop", "tag:mobile", "tag:tablet"}
	if len(got) != len(want) {
		t.Fatalf("managed tags: %v", got)
	}
	for i := range want {
		if got[i] != want[i] {
			t.Fatalf("managed tags: %v, want %v", got, want)
		}
	}
}
