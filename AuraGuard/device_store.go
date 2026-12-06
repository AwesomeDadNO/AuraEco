package auraguard

import (
	"crypto/sha256"
	"crypto/tls"
	"encoding/hex"
	"fmt"
	"os"
	"path/filepath"
	"strings"
)

const (
	deviceApproved = "approved\n"
	deviceRevoked  = "revoked\n"
	deviceSuffix   = ".device"
)

// OpenDeviceRegistry loads a registry from an existing, private directory.
// One service instance must own the directory. Store it on durable storage
// and treat a load error as a startup failure.
func OpenDeviceRegistry(directory string) (*DeviceRegistry, error) {
	path, err := filepath.Abs(directory)
	if err != nil {
		return nil, err
	}
	info, err := os.Lstat(path)
	if err != nil {
		return nil, err
	}
	if !info.IsDir() || PrivatePath(path, info) != nil {
		return nil, fmt.Errorf("auraguard: registry directory must be private")
	}
	files, err := os.ReadDir(path)
	if err != nil {
		return nil, err
	}
	registry := &DeviceRegistry{store: path, devices: make(map[[sha256.Size]byte]*deviceState)}
	for _, entry := range files {
		name, found := strings.CutSuffix(entry.Name(), deviceSuffix)
		if !found {
			continue
		}
		decoded, err := hex.DecodeString(name)
		if err != nil || len(decoded) != sha256.Size || hex.EncodeToString(decoded) != name {
			return nil, fmt.Errorf("auraguard: invalid registry filename %q", entry.Name())
		}
		pin := [sha256.Size]byte(decoded)
		if pin == ([sha256.Size]byte{}) {
			return nil, fmt.Errorf("auraguard: invalid zero device fingerprint")
		}
		info, err := entry.Info()
		if err != nil {
			return nil, err
		}
		if !info.Mode().IsRegular() || PrivatePath(filepath.Join(path, entry.Name()), info) != nil ||
			(info.Size() != int64(len(deviceApproved)) && info.Size() != int64(len(deviceRevoked))) {
			return nil, fmt.Errorf("auraguard: invalid registry entry %q", entry.Name())
		}
		state, err := os.ReadFile(filepath.Join(path, entry.Name()))
		if err != nil {
			return nil, err
		}
		switch string(state) {
		case deviceApproved:
			registry.devices[pin] = &deviceState{active: make(map[*tls.Conn]struct{})}
		case deviceRevoked:
			registry.devices[pin] = &deviceState{revoked: true}
		default:
			return nil, fmt.Errorf("auraguard: invalid device status in %q", entry.Name())
		}
	}
	return registry, nil
}

func (r *DeviceRegistry) persist(pin [sha256.Size]byte, status string) error {
	if r.store == "" {
		return nil
	}
	file, err := os.CreateTemp(r.store, ".pending-device-")
	if err != nil {
		return err
	}
	defer os.Remove(file.Name())
	defer file.Close()
	if _, err := file.WriteString(status); err != nil {
		return err
	}
	if err := file.Sync(); err != nil {
		return err
	}
	if err := file.Close(); err != nil {
		return err
	}
	filename := filepath.Join(r.store, hex.EncodeToString(pin[:])+deviceSuffix)
	return ReplacePrivateFile(file.Name(), filename)
}
