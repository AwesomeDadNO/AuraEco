package web

import (
	"encoding/json"
	"net/http"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auraconnect"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/liveguard"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/remote"
)

func remoteDeviceProfile(device config.Device, requested string) (string, bool) {
	profiles := device.GrantedSyncProfiles()
	if len(profiles) == 0 {
		return "", false
	}
	if requested == "" {
		requested = profiles[0]
	}
	profile := auraconnect.CanonicalProfile(requested)
	return profile, profile != "*" && auraconnect.AllowsProfile(profiles, profile)
}

func (s *Server) guardedRemoteCommandAllowed(sender config.Device, cmd remote.RemoteCommand) bool {
	if !sender.CanRemote || cmd.Type != remote.TypeRemoteCommand {
		return false
	}
	switch cmd.Action {
	case "PLAY_TARGET", "QUEUE_VIDEO", "REMOTE_KEY", "PAUSE", "RESUME", "SEEK", "PLAY_NEXT_EPISODE", "CHANGE_TRACK", "HANDOFF":
	default:
		return false
	}
	target, ok := s.store.Get().Devices[cmd.TargetDeviceID]
	if !ok || target.TokenHash == "" {
		return false
	}
	requested := ""
	if state, ok := s.remoteHub.GetState(target.ID); ok {
		requested = state.ProfileID
	}
	profile, ok := remoteDeviceProfile(target, requested)
	return ok && auraconnect.AllowsProfile(sender.GrantedSyncProfiles(), profile)
}

func (s *Server) guardedRemoteMessageAllowed(receiver config.Device, message []byte) bool {
	var event struct {
		Type  string              `json:"type"`
		State remote.SessionState `json:"state"`
	}
	if json.Unmarshal(message, &event) != nil {
		return false
	}
	switch event.Type {
	case remote.TypeSessionState:
		source, ok := s.store.Get().Devices[event.State.DeviceID]
		if !ok || source.TokenHash == "" || event.State.ProfileID == "" {
			return false
		}
		profile, ok := remoteDeviceProfile(source, event.State.ProfileID)
		return ok && (receiver.ID == source.ID || receiver.CanRemote && auraconnect.AllowsProfile(receiver.GrantedSyncProfiles(), profile))
	case remote.TypeRemoteCommand:
		var command remote.RemoteCommand
		if json.Unmarshal(message, &command) != nil || command.TargetDeviceID != receiver.ID {
			return false
		}
		sender, ok := s.store.Get().Devices[command.SenderDeviceID]
		return ok && sender.TokenHash != "" && s.guardedRemoteCommandAllowed(sender, command)
	default:
		return false
	}
}

func (s *Server) guardedRemoteDevices(w http.ResponseWriter, r *http.Request) {
	device := deviceFrom(r)
	if !liveguard.DeviceOnly(r.Context()) || !device.CanRemote {
		writeErr(w, http.StatusForbidden, "AuraGuard remote access is required.")
		return
	}
	rows := make([]map[string]string, 0)
	for _, target := range s.store.Get().Devices {
		if target.ID == device.ID || !s.remoteHub.GuardedOnline(target.ID) {
			continue
		}
		if !s.guardedRemoteCommandAllowed(device, remote.RemoteCommand{Type: remote.TypeRemoteCommand, TargetDeviceID: target.ID, Action: "PAUSE"}) {
			continue
		}
		rows = append(rows, map[string]string{"id": target.ID, "name": target.Name, "type": target.Type})
	}
	writeJSON(w, http.StatusOK, map[string]any{"devices": rows})
}
