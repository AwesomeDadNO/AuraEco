package config

import "strings"

// DeviceApplication selects only supported client products. The Core node tag is reserved for the server.
func DeviceApplication(d Device) (string, bool) {
	app := strings.ToLower(strings.TrimSpace(d.Application))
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
func ClientApplicationTags() []string {
	return []string{"tag:aurabox", "tag:auraamp", "tag:aurahome", "tag:auraremote"}
}
