package home

// Matter devices come from AuraCore's Matter controller helper (internal/matter). Ids handed to the
// dashboard and apps are "matter:<node>:<endpoint>".

import (
	"context"
	"errors"
	"regexp"
	"strings"
)

const matterPrefix = "matter:"

var (
	matterID = regexp.MustCompile(`^matter:\d{1,20}:\d{1,5}$`)
	// ErrMatterOff means the Matter helper is not running (turned off, starting or not bundled).
	ErrMatterOff = errors.New("Matter is not running")
)

// MatterDevice is one endpoint of a Matter node as the helper reports it.
type MatterDevice struct {
	ID          string   `json:"id"` // "<node>:<endpoint>"
	Node        string   `json:"node"`
	Name        string   `json:"name"`
	Kind        string   `json:"kind"` // light, switch, sensor
	On          bool     `json:"on"`
	Level       *int     `json:"level"`
	Value       *float64 `json:"value"`
	Unit        string   `json:"unit"`
	DeviceClass string   `json:"device_class"`
	Available   bool     `json:"available"`
}

// MatterBackend is the Matter controller (implemented by internal/matter.Helper).
type MatterBackend interface {
	Status() (state, lastErr string)
	Devices(ctx context.Context) ([]MatterDevice, error)
	Command(ctx context.Context, id, action string, value *float64) error
}

// MatterStatus describes the Matter part of a snapshot.
type MatterStatus struct {
	Enabled bool   `json:"enabled"`
	State   string `json:"state"` // off, not bundled, starting, running, error
	Error   string `json:"error,omitempty"`
	Devices int    `json:"devices"`
}

// SetMatter connects the Matter controller.
func (s *Service) SetMatter(m MatterBackend) {
	s.mu.Lock()
	s.matter = m
	s.mu.Unlock()
}

func (s *Service) matterBackend() MatterBackend {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.matter
}

// matterPart adds Matter devices to snap.
func (s *Service) matterPart(ctx context.Context, enabled bool, snap *Snapshot) {
	snap.Matter = MatterStatus{Enabled: enabled, State: "off"}
	m := s.matterBackend()
	if m == nil || !enabled {
		return
	}
	snap.Matter.State, snap.Matter.Error = m.Status()
	if snap.Matter.State != "running" {
		return
	}
	list, err := m.Devices(ctx)
	if err != nil {
		snap.Matter.Error = err.Error()
		return
	}
	for _, md := range list {
		d := Device{ID: matterPrefix + md.ID, Name: md.Name, Kind: md.Kind, On: md.On, Available: md.Available,
			Value: md.Value, Unit: md.Unit, DeviceClass: md.DeviceClass}
		if !matterID.MatchString(d.ID) || (d.Kind != "light" && d.Kind != "switch" && d.Kind != "sensor") {
			continue
		}
		d.State = map[bool]string{true: "on", false: "off"}[d.On]
		if d.Kind == "light" {
			d.Dimmable = true
			if d.On {
				d.Brightness = md.Level
			}
		}
		snap.Devices = append(snap.Devices, d)
		snap.Matter.Devices++
	}
}

// matterDo runs an action on a Matter device.
func (s *Service) matterDo(ctx context.Context, a Action) error {
	if !matterID.MatchString(a.EntityID) {
		return ErrBadArgs
	}
	switch a.Action {
	case "toggle", "on", "off":
	case "brightness":
		if a.Value == nil {
			return ErrBadArgs
		}
	default:
		return ErrBadArgs
	}
	m := s.matterBackend()
	if m == nil || !s.settings().Matter {
		return ErrMatterOff
	}
	return m.Command(ctx, strings.TrimPrefix(a.EntityID, matterPrefix), a.Action, a.Value)
}
