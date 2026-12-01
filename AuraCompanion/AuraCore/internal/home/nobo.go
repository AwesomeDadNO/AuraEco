package home

// Nobø Energy Control (Glen Dimplex) panel heaters through the Nobø hub's local API: no cloud. The hub
// announces itself by UDP broadcast on port 10000 ("__NOBOHUB__" + the first 9 digits of its serial);
// the last 3 digits are printed under the hub and entered once. AuraCore then talks to it over TCP port 27779:
//
//	HELLO 1.1 <serial> <time>  → HELLO 1.1        (handshake)
//	HANDSHAKE                  → HANDSHAKE
//	G00                        → H00…H05 lines: zones (H01), components (H02), overrides (H04), hub info (H05, last)
//	A03 … 1 <zone>             → B03 …            (override: a zone's mode, kept until changed)
//	U00 <zone> …               → V00 …            (zone settings: comfort and eco temperatures)
//	Y02 <serial> <temperature>                    (temperature reports, sent by the hub as they change)
//
// Each zone becomes a climate device with the modes normal (week program), comfort, eco and away.

import (
	"bufio"
	"context"
	"errors"
	"fmt"
	"net"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

const noboPrefix = "nobo:"

var (
	noboSerial = regexp.MustCompile(`^[0-9]{12}$`)
	noboModes  = []string{"normal", "comfort", "eco", "away"} // override modes 0–3
	// noboPortForTest and noboDiscoveryPort let tests use free ports.
	noboPortForTest   = 27779
	noboDiscoveryPort = 10000
)

type noboZone struct {
	id, name        string
	comfort, eco    float64
	weekProfile     string
	overrideAllowed string
	temperature     *float64
	mode            string // from the active zone override, else "normal"
	sensors         []string
}

type noboHub struct {
	mu        sync.Mutex
	zones     map[string]*noboZone
	overrides map[string][2]string // override id -> [mode, target zone ("-1" = global)]
	temps     map[string]float64   // component serial -> temperature
	at        time.Time
	err       string
}

// NoboStatus is the Nobø part of the snapshot, for the dashboard.
type NoboStatus struct {
	Configured bool   `json:"configured"`
	Connected  bool   `json:"connected"`
	Serial     string `json:"serial,omitempty"`
	Zones      int    `json:"zones"`
	Error      string `json:"error,omitempty"`
}

// DiscoverNobo listens for hub announcements and returns the first 9 digits of each hub's serial with its IP.
func DiscoverNobo(ctx context.Context, wait time.Duration) (map[string]string, error) {
	conn, err := net.ListenPacket("udp4", fmt.Sprintf(":%d", noboDiscoveryPort))
	if err != nil {
		return nil, fmt.Errorf("could not listen for Nobø hubs: %w", err)
	}
	defer conn.Close()
	deadline := time.Now().Add(wait)
	if d, ok := ctx.Deadline(); ok && d.Before(deadline) {
		deadline = d
	}
	_ = conn.SetDeadline(deadline)
	found := map[string]string{}
	buf := make([]byte, 512)
	for {
		n, from, err := conn.ReadFrom(buf)
		if err != nil {
			break
		}
		msg := strings.TrimSpace(string(buf[:n]))
		if strings.HasPrefix(msg, "__NOBOHUB__") && len(msg) >= 20 {
			if ua, ok := from.(*net.UDPAddr); ok {
				found[msg[11:20]] = ua.IP.String()
			}
		}
	}
	return found, nil
}

// noboSession opens a handshaken connection to the hub.
func noboSession(ctx context.Context, ip, serial string) (net.Conn, *bufio.Reader, error) {
	var d net.Dialer
	conn, err := d.DialContext(ctx, "tcp", net.JoinHostPort(ip, strconv.Itoa(noboPortForTest)))
	if err != nil {
		return nil, nil, fmt.Errorf("Nobø hub at %s does not answer", ip)
	}
	_ = conn.SetDeadline(time.Now().Add(10 * time.Second))
	r := bufio.NewReader(conn)
	send := func(line string) error { _, err := conn.Write([]byte(line + "\r")); return err }
	read := func() (string, error) {
		line, err := r.ReadString('\r')
		return strings.TrimSpace(line), err
	}
	if err := send("HELLO 1.1 " + serial + " " + time.Now().Format("20060102150405")); err != nil {
		conn.Close()
		return nil, nil, err
	}
	if line, err := read(); err != nil || !strings.HasPrefix(line, "HELLO") {
		conn.Close()
		if strings.HasPrefix(line, "REJECT") {
			return nil, nil, errors.New("the Nobø hub refused the serial number: check the last three digits")
		}
		return nil, nil, errors.New("the Nobø hub did not answer the handshake")
	}
	if err := send("HANDSHAKE"); err != nil {
		conn.Close()
		return nil, nil, err
	}
	if line, err := read(); err != nil || line != "HANDSHAKE" {
		conn.Close()
		return nil, nil, errors.New("the Nobø hub did not answer the handshake")
	}
	return conn, r, nil
}

// noboRead reads the hub's whole state (G00) and the temperature reports that come with or right after it.
func noboRead(ctx context.Context, ip, serial string) (*noboHub, error) {
	conn, r, err := noboSession(ctx, ip, serial)
	if err != nil {
		return nil, err
	}
	defer conn.Close()
	if _, err := conn.Write([]byte("G00\r")); err != nil {
		return nil, err
	}
	hub := &noboHub{zones: map[string]*noboZone{}, overrides: map[string][2]string{}, temps: map[string]float64{}}
	gotInfo := false
	// After H05 (hub info) the state is complete; wait a moment more for temperature reports.
	for {
		if gotInfo {
			_ = conn.SetReadDeadline(time.Now().Add(1500 * time.Millisecond))
		}
		line, err := r.ReadString('\r')
		if err != nil {
			if gotInfo {
				break
			}
			return nil, errors.New("the Nobø hub stopped answering")
		}
		// Split on ordinary spaces only: names use a no-break space (U+00A0) for their own spaces,
		// and strings.Fields would split on that too.
		f := strings.FieldsFunc(strings.TrimSpace(line), func(r rune) bool { return r == ' ' })
		if len(f) == 0 {
			continue
		}
		switch f[0] {
		case "H01": // zone: id name week_profile comfort eco override_allowed deprecated
			if len(f) >= 7 {
				comfort, _ := strconv.ParseFloat(f[4], 64)
				eco, _ := strconv.ParseFloat(f[5], 64)
				hub.zones[f[1]] = &noboZone{id: f[1], name: strings.ReplaceAll(f[2], " ", " "), weekProfile: f[3],
					comfort: comfort, eco: eco, overrideAllowed: f[6], mode: "normal"}
			}
		case "H02": // component: serial status name reverse_on_off zone_id active_override temp_sensor_for_zone
			if len(f) >= 8 && f[7] != "-1" {
				if z := hub.zones[f[7]]; z != nil {
					z.sensors = append(z.sensors, f[1])
				}
			}
		case "H04": // override: id mode type end start target_type target_id
			if len(f) >= 8 {
				hub.overrides[f[1]] = [2]string{f[2], f[7]}
			}
		case "H05":
			gotInfo = true
		case "Y02":
			if len(f) >= 3 {
				if v, err := strconv.ParseFloat(f[2], 64); err == nil {
					hub.temps[f[1]] = v
				}
			}
		}
	}
	for _, o := range hub.overrides {
		if z := hub.zones[o[1]]; z != nil {
			if m, err := strconv.Atoi(o[0]); err == nil && m >= 0 && m < len(noboModes) {
				z.mode = noboModes[m]
			}
		}
	}
	for _, z := range hub.zones {
		for _, sn := range z.sensors {
			if v, ok := hub.temps[sn]; ok {
				t := v
				z.temperature = &t
				break
			}
		}
	}
	hub.at = time.Now()
	return hub, nil
}

// noboCommand sends one command and waits for its answer line (the first line starting with want).
func noboCommand(ctx context.Context, ip, serial, cmd, want string) error {
	conn, r, err := noboSession(ctx, ip, serial)
	if err != nil {
		return err
	}
	defer conn.Close()
	if _, err := conn.Write([]byte(cmd + "\r")); err != nil {
		return err
	}
	for {
		line, err := r.ReadString('\r')
		if err != nil {
			return errors.New("the Nobø hub did not confirm the change")
		}
		if strings.HasPrefix(strings.TrimSpace(line), want) {
			return nil
		}
	}
}

func (s *Service) noboState(ctx context.Context, c config.NoboHub) (*noboHub, error) {
	s.mu.Lock()
	cached := s.nobo
	s.mu.Unlock()
	if cached != nil && time.Since(cached.at) < 30*time.Second {
		return cached, nil
	}
	hub, err := noboRead(ctx, c.IP, c.Serial)
	if err != nil {
		return nil, err
	}
	s.mu.Lock()
	s.nobo = hub
	s.mu.Unlock()
	return hub, nil
}

func (s *Service) noboPart(ctx context.Context, c config.NoboHub, snap *Snapshot) {
	snap.Nobo = NoboStatus{Configured: c.Serial != "" && c.IP != "", Serial: c.Serial}
	if !snap.Nobo.Configured {
		return
	}
	hub, err := s.noboState(ctx, c)
	if err != nil {
		snap.Nobo.Error = err.Error()
		return
	}
	snap.Nobo.Connected, snap.Nobo.Zones = true, len(hub.zones)
	for _, z := range hub.zones {
		target := z.comfort
		if z.mode == "eco" {
			target = z.eco
		}
		dev := Device{ID: noboPrefix + z.id, Name: z.name, Room: z.name, Kind: "climate", Unit: "°C", Available: true,
			On: z.mode != "away", Mode: z.mode, Modes: noboModes, State: z.mode, Value: z.temperature, Target: &target}
		snap.Devices = append(snap.Devices, dev)
	}
}

// noboDo sets a zone's mode (an override kept until changed) or its comfort temperature.
func (s *Service) noboDo(ctx context.Context, a Action) error {
	zone := strings.TrimPrefix(a.EntityID, noboPrefix)
	if _, err := strconv.Atoi(zone); err != nil {
		return ErrBadArgs
	}
	c := s.settings().Nobo
	if c.Serial == "" {
		return ErrSetup
	}
	mode := ""
	switch a.Action {
	case "mode":
		mode = a.Option
	case "on":
		mode = "normal"
	case "off":
		mode = "away"
	case "toggle":
		hub, err := s.noboState(ctx, c)
		if err != nil {
			return err
		}
		mode = "away"
		if z := hub.zones[zone]; z != nil && z.mode == "away" {
			mode = "normal"
		}
	case "temperature":
		hub, err := s.noboState(ctx, c)
		if err != nil {
			return err
		}
		z := hub.zones[zone]
		if z == nil || a.Value == nil || *a.Value < 7 || *a.Value > 30 {
			return ErrBadArgs
		}
		name := strings.ReplaceAll(z.name, " ", " ") // the protocol separates fields with spaces
		cmd := fmt.Sprintf("U00 %s %s %s %d %d %s -1", z.id, name, z.weekProfile, int(*a.Value+0.5), int(z.eco+0.5), z.overrideAllowed)
		err = noboCommand(ctx, c.IP, c.Serial, cmd, "V00")
		s.forgetNobo()
		return err
	default:
		return ErrBadArgs
	}
	m := indexOf(noboModes, mode)
	if m < 0 {
		return ErrBadArgs
	}
	// A03 <id> <mode> <type 3 = constant> <end> <start> <target type 1 = zone> <zone>
	err := noboCommand(ctx, c.IP, c.Serial, fmt.Sprintf("A03 1 %d 3 -1 -1 1 %s", m, zone), "B03")
	s.forgetNobo()
	return err
}

func (s *Service) forgetNobo() {
	s.mu.Lock()
	s.nobo = nil
	s.mu.Unlock()
}

// ConnectNobo finds the hub whose serial starts with the broadcast digits and checks the full serial.
// serial is all 12 digits, or just the last 3 (then the first 9 come from the hub's broadcast).
func (s *Service) ConnectNobo(ctx context.Context, serial, ip string) (int, error) {
	serial = strings.TrimSpace(serial)
	if ip == "" || len(serial) == 3 {
		found, err := DiscoverNobo(ctx, 4*time.Second)
		if err != nil {
			return 0, err
		}
		for first9, at := range found {
			if len(serial) == 3 {
				serial = first9 + serial
			}
			if strings.HasPrefix(serial, first9) && ip == "" {
				ip = at
			}
		}
	}
	if !noboSerial.MatchString(serial) {
		return 0, errors.New("enter the hub's 12-digit serial number, or its last three digits")
	}
	if ip == "" {
		return 0, errors.New("no Nobø hub found on the network; enter its IP address")
	}
	hub, err := noboRead(ctx, ip, serial)
	if err != nil {
		return 0, err
	}
	if _, err := s.store.Update(func(cfg *config.Config) error {
		cfg.SmartHome.Nobo = config.NoboHub{Serial: serial, IP: ip}
		return nil
	}); err != nil {
		return 0, err
	}
	s.mu.Lock()
	s.nobo = hub
	s.mu.Unlock()
	return len(hub.zones), nil
}

// ForgetNoboHub disconnects the hub (it keeps working in the Nobø app).
func (s *Service) ForgetNoboHub() error {
	s.forgetNobo()
	_, err := s.store.Update(func(cfg *config.Config) error {
		cfg.SmartHome.Nobo = config.NoboHub{}
		return nil
	})
	return err
}
