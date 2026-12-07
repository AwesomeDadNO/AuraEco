package liveguard

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"
)

func loadGuardPolicy(path string) (map[string]string, error) {
	if err := privateFile(path, 128<<10); err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return map[string]string{}, nil
		}
		return nil, err
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	var policy map[string]string
	if json.Unmarshal(data, &policy) != nil || policy == nil {
		return nil, errors.New("invalid AuraGuard policy")
	}
	for id, state := range policy {
		if !guardPolicyID(id) || state != "off" {
			return nil, errors.New("invalid AuraGuard policy")
		}
	}
	return policy, nil
}
func guardPolicyID(id string) bool { return id != "" && len(id) <= 128 && strings.TrimSpace(id) == id }
func (s *DeviceHTTPS) EnabledFor(id string) bool {
	s.linksMu.RLock()
	defer s.linksMu.RUnlock()
	return s.paused[id] != "off"
}

// SetEnabled records explicit user intent; callers must authenticate the Guard identity.
func (s *DeviceHTTPS) SetEnabled(id string, enabled bool) error {
	if !guardPolicyID(id) || s.linkFile == "" {
		return errors.New("invalid AuraGuard policy identity")
	}
	s.linksMu.Lock()
	defer s.linksMu.Unlock()
	next := make(map[string]string, len(s.paused)+1)
	for k, v := range s.paused {
		next[k] = v
	}
	if enabled {
		delete(next, id)
	} else {
		next[id] = "off"
	}
	if err := saveDeviceLinks(filepath.Join(filepath.Dir(s.linkFile), "device-policy.json"), next); err != nil {
		return err
	}
	s.paused = next
	return nil
}
