package auraconnect

import (
	"context"
	"encoding/json"
	"net/http"
	"strings"
)

type deviceScopeKey struct{}

// DeviceScope represents the authoritative grants for an authenticated device.
// Resolving it again before sending a live event honors later grant changes.
type DeviceScope struct {
	ID              string
	Profiles        []string
	ManageProfiles  bool
	SelectedProfile string
}

func WithDeviceScope(r *http.Request, resolve func() (DeviceScope, bool)) *http.Request {
	return r.WithContext(context.WithValue(r.Context(), deviceScopeKey{}, resolve))
}

func currentDeviceScope(r *http.Request) (DeviceScope, bool, bool) {
	resolve, guarded := r.Context().Value(deviceScopeKey{}).(func() (DeviceScope, bool))
	if !guarded {
		return DeviceScope{}, false, true
	}
	scope, ok := resolve()
	if !ok || len(scope.Profiles) == 0 {
		return scope, true, false
	}
	if scope.SelectedProfile == "" {
		scope.SelectedProfile = scope.Profiles[0]
	}
	scope.SelectedProfile = CanonicalProfile(scope.SelectedProfile)
	return scope, true, scope.SelectedProfile != "*" && AllowsProfile(scope.Profiles, scope.SelectedProfile)
}

func (s DeviceScope) canUsePocket(key string) bool {
	if profile, ok := strings.CutPrefix(key, "box_archive_"); ok {
		return profile != "" && AllowsProfile(s.Profiles, profile)
	}
	return key == "box" && s.ManageProfiles && AllowsProfile(s.Profiles, MainProfile)
}

func (s DeviceScope) snapshot(snapshot *AuraSnapshot) AuraSnapshot {
	view := *snapshot
	view.Core = CoreBundle{ActiveProfileID: snapshot.Core.ActiveProfileID, Profiles: []AuraProfile{}, TrustedPeers: []TrustedPeerDevice{}}
	if !AllowsProfile(s.Profiles, view.Core.ActiveProfileID) {
		view.Core.ActiveProfileID = CanonicalProfile(s.Profiles[0])
	}
	for _, profile := range snapshot.Core.Profiles {
		if AllowsProfile(s.Profiles, profile.ID) {
			view.Core.Profiles = append(view.Core.Profiles, profile)
		}
	}
	view.Modules = make(map[string]json.RawMessage)
	for key, value := range snapshot.Modules {
		if s.canUsePocket(key) {
			view.Modules[key] = value
		}
	}
	if value := snapshot.Modules["amp_profile_"+s.SelectedProfile]; value != nil {
		view.Modules["amp"] = value
	}
	if value := snapshot.Modules["amp_library_profile_"+s.SelectedProfile]; value != nil {
		view.Modules["amp_library"], _ = json.Marshal(map[string]any{"byProfile": map[string]json.RawMessage{s.SelectedProfile: value}})
	}
	view.SourceDeviceID = ""
	return view
}

func (s DeviceScope) incoming(snapshot *AuraSnapshot) bool {
	modules := make(map[string]json.RawMessage, len(snapshot.Modules))
	for key, value := range snapshot.Modules {
		switch key {
		case "amp":
			modules["amp_profile_"+s.SelectedProfile] = value
		case "amp_library":
			var library struct{ ByProfile map[string]json.RawMessage }
			if json.Unmarshal(value, &library) != nil {
				return false
			}
			if pocket := library.ByProfile[s.SelectedProfile]; pocket != nil {
				modules["amp_library_profile_"+s.SelectedProfile] = pocket
			}
		default:
			if !s.canUsePocket(key) {
				return false
			}
			modules[key] = value
		}
	}
	snapshot.Modules = modules
	if snapshot.Core.ActiveProfileID != "" && CanonicalProfile(snapshot.Core.ActiveProfileID) != s.SelectedProfile {
		return false
	}
	for _, profile := range snapshot.Core.Profiles {
		if !AllowsProfile(s.Profiles, profile.ID) {
			return false
		}
	}
	snapshot.Core = CoreBundle{} // Profile metadata uses the dedicated profile-management routes.
	snapshot.SourceDeviceID = s.ID
	snapshot.SourceApp = ""
	return true
}

// authorizeEvent limits verified device broadcasts to profile-scoped state.
// Remote control and cast commands use separate permission-aware routes.
func (s DeviceScope) authorizeEvent(env *Envelope) bool {
	if env.TargetID != "core" || len(env.Payload) > 16<<10 {
		return false
	}
	var permitted []string
	switch env.Module + "." + env.Action {
	case "media.progress":
		permitted = []string{"mediaId", "mediaType", "title", "season", "episode", "positionMs", "durationMs", "status", "updatedAtMs"}
	case "media.watchlist":
		permitted = []string{"mediaId", "mediaType", "saved"}
	case "sync.like":
		permitted = []string{"entityType", "entityId", "liked", "title", "artist"}
	default:
		return false
	}
	var payload map[string]json.RawMessage
	if json.Unmarshal(env.Payload, &payload) != nil || payload == nil {
		return false
	}
	var profile string
	if encoded, found := payload["profileId"]; found {
		if json.Unmarshal(encoded, &profile) != nil || profile == "" {
			return false
		}
	} else {
		profile = s.Profiles[0]
	}
	profile = CanonicalProfile(profile)
	if !AllowsProfile(s.Profiles, profile) {
		return false
	}
	clean := make(map[string]json.RawMessage, len(permitted)+1)
	clean["profileId"], _ = json.Marshal(profile)
	for _, key := range permitted {
		if value, ok := payload[key]; ok {
			if len(value) == 0 || value[0] == '{' || value[0] == '[' {
				return false
			}
			clean[key] = value
		}
	}
	env.Payload, _ = json.Marshal(clean)
	env.SenderID = s.ID
	env.guardedProfile = profile
	env.ID, env.Timestamp, env.ReplyTo = "", 0, nil
	return true
}

// profileEventScopeKey adds profile authorization to legacy dispatch without
// changing the existing authorization of casting or remote-control messages.
type profileEventScopeKey struct{}

func WithProfileEventScope(r *http.Request, resolve func() (DeviceScope, bool)) *http.Request {
	return r.WithContext(context.WithValue(r.Context(), profileEventScopeKey{}, resolve))
}
