package config

import "strings"

// DeviceApplication selects only supported client products. The Core node tag is reserved for the server.
func DeviceApplication(d Device) (string, bool) {
	app := strings.ToLower(strings.TrimSpace(d.Application))
	app = strings.TrimPrefix(app, "tag:") // Accept app-specific Tailscale tags from older clients during migration.
	if app == "" {
		id := strings.ToLower(d.ID)
		switch {
		case strings.HasPrefix(id, "auraamp_"), strings.HasPrefix(id, "auraamp-"), d.Type == "AMP":
			app = "auraamp"
		case strings.HasPrefix(id, "auraremote_"), d.Type == "REMOTE":
			app = "auraremote"
		case strings.HasPrefix(id, "aurahome_"), d.Type == "HOME":
			app = "aurahome"
		default:
			app = "aurabox"
		}
	}
	switch app {
	case "aurabox", "auraamp", "aurahome", "auraremote":
		return app, true
	}
	return "", false
}

// TailnetDeviceTag prefers the paired hardware class, then the client's platform.
// Older records without usable hardware data require a new verified platform classification.
func TailnetDeviceTag(device Device) (string, bool) {
	kind := strings.ToUpper(strings.TrimSpace(device.Type))
	switch kind {
	case "DESKTOP", "DESKTOP_MACOS", "DESKTOP_LINUX", "DESKTOP_WINDOWS":
		return "tag:desktop", true
	case "PHONE", "MOBILE", "ANDROID", "IOS", "IPHONE":
		return "tag:mobile", true
	case "TABLET", "TV", "ANDROID_TV", "GOOGLE_TV", "TVOS":
		return "tag:tablet", true
	}
	if tag, ok := platformTailnetTag(device.Platform); ok {
		return tag, true
	}
	if kind == "" {
		return "tag:mobile", true // Explicit fallback for clients that omit device type and platform.
	}
	return "", false
}

func platformTailnetTag(platform string) (string, bool) {
	switch strings.ToUpper(strings.TrimSpace(platform)) {
	case "MAC", "MACOS", "MACOSX", "DARWIN", "LINUX", "WINDOWS", "DESKTOP":
		return "tag:desktop", true
	case "ANDROID_PHONE", "PHONE", "MOBILE", "ANDROID", "IOS", "IPHONE", "IPHONEOS":
		return "tag:mobile", true
	case "ANDROID_TABLET", "TABLET", "IPAD", "IPADOS", "ANDROID_TV", "GOOGLE_TV", "TV", "TVOS", "TELEVISION":
		return "tag:tablet", true
	}
	return "", false
}

func ManagedTailnetDeviceTags() []string {
	return []string{"tag:desktop", "tag:mobile", "tag:tablet"}
}
