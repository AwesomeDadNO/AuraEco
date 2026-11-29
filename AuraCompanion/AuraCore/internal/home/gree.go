package home

import (
	"context"
	"fmt"
	"math"
	"net"
	"regexp"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// Gree heat pumps as climate devices: found and paired on the home network (no account, no cloud),
// then read and controlled directly. Each paired unit is saved with its own key; if its IP address changes,
// AuraCore finds it again by its MAC address.

const greePrefix = "gree:"

var (
	greeMAC   = regexp.MustCompile(`^[0-9a-f]{12}$`)
	greeModes = []string{"auto", "cool", "dry", "fan", "heat"} // Mod 0–4
	greeFans  = []string{"auto", "1", "2", "3", "4", "5"}      // WdSpd 0–5
	// greePortForTest lets tests talk to a fake heat pump on another port.
	greePortForTest = greePort
)

// GreeStatus is the heat pump part of the smart home snapshot, for the dashboard.
type GreeStatus struct {
	Devices []GreeListed `json:"devices"`
}

type GreeListed struct {
	MAC       string `json:"mac"`
	Name      string `json:"name"`
	Room      string `json:"room,omitempty"`
	IP        string `json:"ip"`
	Available bool   `json:"available"`
}

type greeState struct {
	mu         sync.Mutex
	lastRescan time.Time
}

var greeRescan greeState

func greeAddr(d config.GreeDevice) string { return net.JoinHostPort(d.IP, fmt.Sprint(greePortForTest)) }

func greeName(d config.GreeDevice) string {
	if strings.TrimSpace(d.Name) != "" {
		return d.Name
	}
	return "Heat pump"
}

// greePart reads every paired heat pump (in parallel) into snap.
func (s *Service) greePart(ctx context.Context, list []config.GreeDevice, snap *Snapshot) {
	snap.Gree.Devices = []GreeListed{}
	if len(list) == 0 {
		return
	}
	type result struct {
		dev    config.GreeDevice
		status map[string]int
		err    error
	}
	results := make([]result, len(list))
	var wg sync.WaitGroup
	for i, d := range list {
		wg.Add(1)
		go func(i int, d config.GreeDevice) {
			defer wg.Done()
			c, cancel := context.WithTimeout(ctx, 3*time.Second)
			defer cancel()
			st, err := greeStatus(c, greeAddr(d), greeCipher(d.Cipher), d.Key, d.MAC)
			results[i] = result{d, st, err}
		}(i, d)
	}
	wg.Wait()
	missing := false
	for _, r := range results {
		dev := greeDevice(r.dev, r.status)
		snap.Devices = append(snap.Devices, dev)
		snap.Gree.Devices = append(snap.Gree.Devices, GreeListed{MAC: r.dev.MAC, Name: greeName(r.dev), Room: r.dev.Room, IP: r.dev.IP, Available: dev.Available})
		missing = missing || r.err != nil
	}
	if missing {
		go s.findMovedGree()
	}
}

// greeDevice turns a heat pump's status (nil when it did not answer) into an AuraCore device.
func greeDevice(d config.GreeDevice, st map[string]int) Device {
	dev := Device{ID: greePrefix + d.MAC, Name: greeName(d), Kind: "climate", Room: d.Room, Unit: "°C",
		Modes: greeModes, Fans: greeFans}
	if st == nil {
		return dev
	}
	dev.Available = true
	dev.On = st["Pow"] == 1
	if m := st["Mod"]; m >= 0 && m < len(greeModes) {
		dev.Mode = greeModes[m]
	}
	dev.State = "off"
	if dev.On {
		dev.State = dev.Mode
	}
	if f := st["WdSpd"]; f >= 0 && f < len(greeFans) {
		dev.Fan = greeFans[f]
	}
	target := float64(st["SetTem"])
	dev.Target = &target
	// Room temperature: most units report it with an offset of 40 (62 = 22 °C); 0 means no sensor.
	if raw, ok := st["TemSen"]; ok && raw != 0 {
		room := float64(raw)
		if raw > 40 {
			room -= 40
		}
		dev.Value = &room
	}
	return dev
}

func (s *Service) greeFind(mac string) (config.GreeDevice, bool) {
	for _, d := range s.settings().Gree {
		if d.MAC == mac {
			return d, true
		}
	}
	return config.GreeDevice{}, false
}

// greeDo runs on/off/toggle, temperature (16–30 °C), mode and fan on a heat pump.
func (s *Service) greeDo(ctx context.Context, a Action) error {
	mac := strings.TrimPrefix(a.EntityID, greePrefix)
	if !greeMAC.MatchString(mac) {
		return ErrBadArgs
	}
	d, ok := s.greeFind(mac)
	if !ok {
		return ErrBadArgs
	}
	var opt []string
	var p []int
	switch a.Action {
	case "on", "off":
		opt, p = []string{"Pow"}, []int{map[bool]int{true: 1, false: 0}[a.Action == "on"]}
	case "toggle":
		st, err := greeStatus(ctx, greeAddr(d), greeCipher(d.Cipher), d.Key, d.MAC)
		if err != nil {
			return err
		}
		opt, p = []string{"Pow"}, []int{1 - st["Pow"]}
	case "temperature":
		if a.Value == nil || *a.Value < 16 || *a.Value > 30 {
			return ErrBadArgs
		}
		opt, p = []string{"SetTem", "TemUn"}, []int{int(math.Round(*a.Value)), 0}
	case "mode":
		i := indexOf(greeModes, a.Option)
		if i < 0 {
			return ErrBadArgs
		}
		opt, p = []string{"Mod"}, []int{i}
	case "fan":
		i := indexOf(greeFans, a.Option)
		if i < 0 {
			return ErrBadArgs
		}
		opt, p = []string{"WdSpd"}, []int{i}
	default:
		return ErrBadArgs
	}
	return greeCommand(ctx, greeAddr(d), greeCipher(d.Cipher), d.Key, d.MAC, opt, p)
}

func indexOf(list []string, v string) int {
	for i, x := range list {
		if x == v {
			return i
		}
	}
	return -1
}

// ScanGree looks for heat pumps on the home network and pairs the new ones. Returns every unit it found.
func (s *Service) ScanGree(ctx context.Context) ([]GreeListed, error) {
	return s.scanGree(ctx, nil)
}

func (s *Service) scanGree(ctx context.Context, targets []string) ([]GreeListed, error) {
	found, err := greeScan(ctx, targets, 4*time.Second)
	if err != nil {
		return nil, err
	}
	known := map[string]config.GreeDevice{}
	for _, d := range s.settings().Gree {
		known[d.MAC] = d
	}
	var added []config.GreeDevice
	var out []GreeListed
	var firstErr error
	for _, f := range found {
		if !greeMAC.MatchString(f.MAC) {
			continue
		}
		if k, ok := known[f.MAC]; ok {
			out = append(out, GreeListed{MAC: f.MAC, Name: greeName(k), Room: k.Room, IP: f.IP, Available: true})
			if k.IP != f.IP {
				added = append(added, config.GreeDevice{MAC: f.MAC, IP: f.IP}) // address update only
			}
			continue
		}
		key, kind, err := greeBind(ctx, f.IP, greePortForTest, f.MAC)
		if err != nil {
			if firstErr == nil {
				firstErr = err
			}
			continue
		}
		d := config.GreeDevice{MAC: f.MAC, Name: strings.TrimSpace(f.Name), IP: f.IP, Key: key, Cipher: string(kind)}
		added = append(added, d)
		out = append(out, GreeListed{MAC: d.MAC, Name: greeName(d), IP: d.IP, Available: true})
	}
	if len(added) > 0 {
		if _, err := s.store.Update(func(c *config.Config) error {
			list := append([]config.GreeDevice{}, c.SmartHome.Gree...)
			for _, a := range added {
				done := false
				for i := range list {
					if list[i].MAC == a.MAC {
						list[i].IP = a.IP
						done = true
					}
				}
				if !done && a.Key != "" {
					list = append(list, a)
				}
			}
			c.SmartHome.Gree = list
			return nil
		}); err != nil {
			return out, err
		}
	}
	if len(out) == 0 && firstErr != nil {
		return nil, firstErr
	}
	return out, nil
}

// findMovedGree rescans (at most once a minute) when a paired unit stopped answering, in case its IP changed.
func (s *Service) findMovedGree() {
	greeRescan.mu.Lock()
	if time.Since(greeRescan.lastRescan) < time.Minute {
		greeRescan.mu.Unlock()
		return
	}
	greeRescan.lastRescan = time.Now()
	greeRescan.mu.Unlock()
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	_, _ = s.scanGree(ctx, nil)
}

// UpdateGree renames a heat pump or sets its room.
func (s *Service) UpdateGree(mac, name, room string) error {
	if !greeMAC.MatchString(mac) {
		return ErrBadArgs
	}
	found := false
	_, err := s.store.Update(func(c *config.Config) error {
		list := append([]config.GreeDevice{}, c.SmartHome.Gree...)
		for i := range list {
			if list[i].MAC == mac {
				list[i].Name = strings.TrimSpace(name)
				list[i].Room = strings.TrimSpace(room)
				found = true
			}
		}
		c.SmartHome.Gree = list
		return nil
	})
	if err == nil && !found {
		return ErrBadArgs
	}
	return err
}

// RemoveGree forgets a heat pump (it keeps working in EWPE Smart).
func (s *Service) RemoveGree(mac string) error {
	if !greeMAC.MatchString(mac) {
		return ErrBadArgs
	}
	_, err := s.store.Update(func(c *config.Config) error {
		kept := []config.GreeDevice{} // a new list: the old one may still be shared with earlier snapshots
		for _, d := range c.SmartHome.Gree {
			if d.MAC != mac {
				kept = append(kept, d)
			}
		}
		c.SmartHome.Gree = kept
		return nil
	})
	return err
}
