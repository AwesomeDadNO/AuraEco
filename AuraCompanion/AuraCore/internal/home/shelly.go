package home

// Shelly relays, plugs, dimmers, bulbs and roller shutters through their local HTTP API (no cloud).
// AuraCore finds them by asking every address on its own /24 network for /shelly, or the admin adds one by IP.
//
//	Gen 1:   GET /shelly → {type, mac}; GET /status; GET /relay/0?turn=on|off|toggle; /light/0?turn=…&brightness=…;
//	         /roller/0?go=open|close
//	Gen 2+:  GET /shelly → {gen: 2|3|4, model, name, mac}; GET /rpc/Shelly.GetStatus;
//	         /rpc/Switch.Set?id=0&on=true, /rpc/Light.Set?id=0&on=true&brightness=50, /rpc/Cover.Open|Close?id=0
//
// Devices protected with a password are listed but cannot be controlled yet.

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"net"
	"net/http"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

const shellyPrefix = "shelly:"

var (
	shellyMAC     = regexp.MustCompile(`^[0-9a-f]{12}$`)
	shellyChannel = regexp.MustCompile(`^(switch|relay|light|cover|roller):[0-9]{1,2}$`)
	// shellyPortForTest lets tests serve fake Shellys on another port.
	shellyPortForTest = 80
)

// ShellyStatus is the Shelly part of the snapshot, for the dashboard.
type ShellyStatus struct {
	Devices []ShellyListed `json:"devices"`
}

type ShellyListed struct {
	MAC       string `json:"mac"`
	Name      string `json:"name"`
	Model     string `json:"model"`
	IP        string `json:"ip"`
	Gen       int    `json:"gen"`
	Available bool   `json:"available"`
	Locked    bool   `json:"locked,omitempty"` // password protected
}

func shellyURL(ip, path string) string {
	host := ip
	if shellyPortForTest != 80 {
		host = net.JoinHostPort(ip, strconv.Itoa(shellyPortForTest))
	}
	return "http://" + host + path
}

func (s *Service) shellyGet(ctx context.Context, ip, path string, out any) error {
	ctx, cancel := context.WithTimeout(ctx, 3*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, shellyURL(ip, path), nil)
	if err != nil {
		return err
	}
	res, err := s.client.Do(req)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode == http.StatusUnauthorized {
		return errShellyLocked
	}
	if res.StatusCode != http.StatusOK {
		return fmt.Errorf("Shelly answered HTTP %d", res.StatusCode)
	}
	if out == nil {
		return nil
	}
	return json.NewDecoder(io.LimitReader(res.Body, 1<<20)).Decode(out)
}

var errShellyLocked = errors.New("this Shelly is password protected")

// shellyIdentify asks one address whether it is a Shelly.
func (s *Service) shellyIdentify(ctx context.Context, ip string) (config.ShellyDevice, bool) {
	var info struct {
		Gen   int    `json:"gen"`
		Type  string `json:"type"`
		Model string `json:"model"`
		Name  string `json:"name"`
		MAC   string `json:"mac"`
		Auth  bool   `json:"auth"`
		AuthE bool   `json:"auth_en"`
	}
	if err := s.shellyGet(ctx, ip, "/shelly", &info); err != nil {
		return config.ShellyDevice{}, false
	}
	mac := strings.ToLower(strings.ReplaceAll(info.MAC, ":", ""))
	if !shellyMAC.MatchString(mac) {
		return config.ShellyDevice{}, false
	}
	d := config.ShellyDevice{MAC: mac, IP: ip, Gen: max(info.Gen, 1), Model: info.Model, Name: strings.TrimSpace(info.Name)}
	if d.Model == "" {
		d.Model = info.Type
	}
	return d, true
}

// ScanShelly looks for Shellys on AuraCore's own networks (every address of each /24) and saves new ones.
func (s *Service) ScanShelly(ctx context.Context) ([]ShellyListed, error) {
	var ips []string
	ifaces, _ := net.Interfaces()
	for _, iface := range ifaces {
		if iface.Flags&net.FlagUp == 0 || iface.Flags&net.FlagLoopback != 0 {
			continue
		}
		addrs, _ := iface.Addrs()
		for _, a := range addrs {
			n, ok := a.(*net.IPNet)
			if !ok || n.IP.To4() == nil || !n.IP.IsPrivate() {
				continue
			}
			ip := n.IP.To4()
			for i := 1; i < 255; i++ {
				if byte(i) != ip[3] {
					ips = append(ips, fmt.Sprintf("%d.%d.%d.%d", ip[0], ip[1], ip[2], i))
				}
			}
		}
	}
	return s.scanShellyAt(ctx, ips)
}

func (s *Service) scanShellyAt(ctx context.Context, ips []string) ([]ShellyListed, error) {
	var mu sync.Mutex
	var found []config.ShellyDevice
	sem := make(chan struct{}, 48)
	var wg sync.WaitGroup
	for _, ip := range ips {
		wg.Add(1)
		sem <- struct{}{}
		go func(ip string) {
			defer wg.Done()
			defer func() { <-sem }()
			c, cancel := context.WithTimeout(ctx, 1500*time.Millisecond)
			defer cancel()
			if d, ok := s.shellyIdentify(c, ip); ok {
				mu.Lock()
				found = append(found, d)
				mu.Unlock()
			}
		}(ip)
	}
	wg.Wait()
	if err := s.saveShellys(found); err != nil {
		return nil, err
	}
	out := []ShellyListed{}
	for _, d := range found {
		out = append(out, ShellyListed{MAC: d.MAC, Name: shellyName(d), Model: d.Model, IP: d.IP, Gen: d.Gen, Available: true})
	}
	sort.Slice(out, func(i, j int) bool { return out[i].IP < out[j].IP })
	return out, nil
}

// AddShelly adds one Shelly by its IP address.
func (s *Service) AddShelly(ctx context.Context, ip string) (ShellyListed, error) {
	if net.ParseIP(ip) == nil {
		return ShellyListed{}, ErrBadArgs
	}
	d, ok := s.shellyIdentify(ctx, ip)
	if !ok {
		return ShellyListed{}, fmt.Errorf("no Shelly answered at %s", ip)
	}
	if err := s.saveShellys([]config.ShellyDevice{d}); err != nil {
		return ShellyListed{}, err
	}
	return ShellyListed{MAC: d.MAC, Name: shellyName(d), Model: d.Model, IP: d.IP, Gen: d.Gen, Available: true}, nil
}

// saveShellys adds new units and updates the address of known ones (names and rooms set by the admin are kept).
func (s *Service) saveShellys(found []config.ShellyDevice) error {
	if len(found) == 0 {
		return nil
	}
	_, err := s.store.Update(func(c *config.Config) error {
		list := append([]config.ShellyDevice{}, c.SmartHome.Shelly...)
		for _, f := range found {
			known := false
			for i := range list {
				if list[i].MAC == f.MAC {
					list[i].IP, list[i].Gen, known = f.IP, f.Gen, true
					if list[i].Model == "" {
						list[i].Model = f.Model
					}
				}
			}
			if !known {
				list = append(list, f)
			}
		}
		c.SmartHome.Shelly = list
		return nil
	})
	return err
}

func shellyName(d config.ShellyDevice) string {
	if d.Name != "" {
		return d.Name
	}
	if d.Model != "" {
		return "Shelly " + d.Model
	}
	return "Shelly " + d.MAC[6:]
}

// shellyChannels reads one Shelly's status and returns one device per relay, light or cover.
func (s *Service) shellyChannels(ctx context.Context, d config.ShellyDevice) ([]Device, error) {
	base := Device{Name: shellyName(d), Room: d.Room, Available: true}
	var out []Device
	add := func(kind, ch string, on bool, brightness *int, power *float64) {
		dev := base
		dev.ID, dev.Kind, dev.On = shellyPrefix+d.MAC+":"+ch, kind, on
		dev.State = map[bool]string{true: "on", false: "off"}[on]
		if kind == "cover" {
			dev.State = map[bool]string{true: "open", false: "closed"}[on]
		}
		if brightness != nil {
			dev.Dimmable = true
			if on {
				dev.Brightness = brightness
			}
		}
		if power != nil {
			dev.Value, dev.Unit = power, "W"
		}
		out = append(out, dev)
	}
	if d.Gen >= 2 {
		var st map[string]json.RawMessage
		if err := s.shellyGet(ctx, d.IP, "/rpc/Shelly.GetStatus", &st); err != nil {
			return nil, err
		}
		keys := make([]string, 0, len(st))
		for k := range st {
			keys = append(keys, k)
		}
		sort.Strings(keys)
		for _, k := range keys {
			var c struct {
				Output     *bool    `json:"output"`
				Brightness *int     `json:"brightness"`
				APower     *float64 `json:"apower"`
				State      string   `json:"state"`
				Pos        *int     `json:"current_pos"`
			}
			if json.Unmarshal(st[k], &c) != nil {
				continue
			}
			switch {
			case strings.HasPrefix(k, "switch:") && c.Output != nil:
				add("switch", k, *c.Output, nil, c.APower)
			case strings.HasPrefix(k, "light:") && c.Output != nil:
				add("light", k, *c.Output, c.Brightness, c.APower)
			case strings.HasPrefix(k, "cover:"):
				open := c.State == "open" || c.State == "opening" || (c.Pos != nil && *c.Pos > 0)
				add("cover", k, open, nil, c.APower)
			}
		}
	} else {
		var st struct {
			Relays []struct {
				IsOn bool `json:"ison"`
			} `json:"relays"`
			Lights []struct {
				IsOn       bool `json:"ison"`
				Brightness *int `json:"brightness"`
			} `json:"lights"`
			Meters []struct {
				Power float64 `json:"power"`
			} `json:"meters"`
			Rollers []struct {
				State string `json:"state"`
				Pos   *int   `json:"current_pos"`
			} `json:"rollers"`
			Mode string `json:"mode"`
		}
		if err := s.shellyGet(ctx, d.IP, "/status", &st); err != nil {
			return nil, err
		}
		power := func(i int) *float64 {
			if i < len(st.Meters) {
				p := st.Meters[i].Power
				return &p
			}
			return nil
		}
		if len(st.Rollers) > 0 && st.Mode == "roller" {
			for i, r := range st.Rollers {
				add("cover", "roller:"+strconv.Itoa(i), r.State == "open" || (r.Pos != nil && *r.Pos > 0), nil, power(i))
			}
		} else {
			for i, r := range st.Relays {
				add("switch", "relay:"+strconv.Itoa(i), r.IsOn, nil, power(i))
			}
		}
		for i, l := range st.Lights {
			add("light", "light:"+strconv.Itoa(i), l.IsOn, l.Brightness, power(i))
		}
	}
	if len(out) > 1 {
		for i := range out {
			out[i].Name = fmt.Sprintf("%s %d", base.Name, i+1)
		}
	}
	return out, nil
}

func (s *Service) shellyPart(ctx context.Context, list []config.ShellyDevice, snap *Snapshot) {
	snap.Shelly.Devices = []ShellyListed{}
	if len(list) == 0 {
		return
	}
	type result struct {
		devs []Device
		err  error
	}
	results := make([]result, len(list))
	var wg sync.WaitGroup
	for i, d := range list {
		wg.Add(1)
		go func(i int, d config.ShellyDevice) {
			defer wg.Done()
			devs, err := s.shellyChannels(ctx, d)
			results[i] = result{devs, err}
		}(i, d)
	}
	wg.Wait()
	for i, d := range list {
		r := results[i]
		listed := ShellyListed{MAC: d.MAC, Name: shellyName(d), Model: d.Model, IP: d.IP, Gen: d.Gen, Available: r.err == nil}
		if errors.Is(r.err, errShellyLocked) {
			listed.Locked = true
		}
		snap.Shelly.Devices = append(snap.Shelly.Devices, listed)
		if r.err != nil {
			snap.Devices = append(snap.Devices, Device{ID: shellyPrefix + d.MAC + ":switch:0", Name: shellyName(d), Room: d.Room, Kind: "switch", State: "unavailable"})
			continue
		}
		snap.Devices = append(snap.Devices, r.devs...)
	}
}

// shellyDo switches, dims or moves one Shelly channel.
func (s *Service) shellyDo(ctx context.Context, a Action) error {
	rest := strings.TrimPrefix(a.EntityID, shellyPrefix)
	mac, ch, ok := strings.Cut(rest, ":")
	if !ok || !shellyMAC.MatchString(mac) || !shellyChannel.MatchString(ch) {
		return ErrBadArgs
	}
	var d *config.ShellyDevice
	for _, x := range s.settings().Shelly {
		if x.MAC == mac {
			x := x
			d = &x
		}
	}
	if d == nil {
		return ErrBadArgs
	}
	kind, idx, _ := strings.Cut(ch, ":")
	var path string
	switch a.Action {
	case "on", "off", "toggle":
		switch {
		case kind == "cover" || kind == "roller":
			dir := map[string]string{"on": "open", "off": "close"}[a.Action]
			if a.Action == "toggle" {
				devs, err := s.shellyChannels(ctx, *d)
				if err != nil {
					return err
				}
				dir = "open"
				for _, x := range devs {
					if x.ID == a.EntityID && x.On {
						dir = "close"
					}
				}
			}
			if d.Gen >= 2 {
				path = "/rpc/Cover." + map[string]string{"open": "Open", "close": "Close"}[dir] + "?id=" + idx
			} else {
				path = "/roller/" + idx + "?go=" + dir
			}
		case d.Gen >= 2:
			comp := map[string]string{"switch": "Switch", "light": "Light"}[kind]
			if comp == "" {
				return ErrBadArgs
			}
			if a.Action == "toggle" {
				path = "/rpc/" + comp + ".Toggle?id=" + idx
			} else {
				path = "/rpc/" + comp + ".Set?id=" + idx + "&on=" + strconv.FormatBool(a.Action == "on")
			}
		default:
			path = "/" + kind + "/" + idx + "?turn=" + a.Action
		}
	case "brightness":
		if kind != "light" || a.Value == nil {
			return ErrBadArgs
		}
		pct := int(math.Max(0, math.Min(100, math.Round(*a.Value))))
		if d.Gen >= 2 {
			path = fmt.Sprintf("/rpc/Light.Set?id=%s&on=%t&brightness=%d", idx, pct > 0, max(pct, 1))
		} else if pct == 0 {
			path = "/light/" + idx + "?turn=off"
		} else {
			path = fmt.Sprintf("/light/%s?turn=on&brightness=%d", idx, pct)
		}
	default:
		return ErrBadArgs
	}
	return s.shellyGet(ctx, d.IP, path, nil)
}

// UpdateShelly names a Shelly or sets its room; RemoveShelly forgets it.
func (s *Service) UpdateShelly(mac, name, room string) error {
	if !shellyMAC.MatchString(mac) {
		return ErrBadArgs
	}
	_, err := s.store.Update(func(c *config.Config) error {
		list := append([]config.ShellyDevice{}, c.SmartHome.Shelly...)
		for i := range list {
			if list[i].MAC == mac {
				list[i].Name, list[i].Room = strings.TrimSpace(name), strings.TrimSpace(room)
			}
		}
		c.SmartHome.Shelly = list
		return nil
	})
	return err
}

func (s *Service) RemoveShelly(mac string) error {
	if !shellyMAC.MatchString(mac) {
		return ErrBadArgs
	}
	_, err := s.store.Update(func(c *config.Config) error {
		list := []config.ShellyDevice{}
		for _, d := range c.SmartHome.Shelly {
			if d.MAC != mac {
				list = append(list, d)
			}
		}
		c.SmartHome.Shelly = list
		return nil
	})
	return err
}
