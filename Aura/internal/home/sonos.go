package home

// Sonos speakers through their local UPnP API on port 1400 (no cloud). AuraCore finds them with SSDP,
// reads the zone groups from any speaker, and shows one media device per group (controlled through the
// group's coordinator): what is playing, volume, play/pause, next and previous.

import (
	"bytes"
	"context"
	"encoding/xml"
	"errors"
	"fmt"
	"html"
	"io"
	"math"
	"net"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

const sonosPrefix = "sonos:"

var (
	sonosUUID = regexp.MustCompile(`^RINCON_[0-9A-Fa-f]{12,20}$`)
	// sonosPortForTest lets tests serve a fake speaker on another port.
	sonosPortForTest = 1400
)

// MediaInfo is what a media device is playing.
type MediaInfo struct {
	Title  string `json:"title,omitempty"`
	Artist string `json:"artist,omitempty"`
	Volume *int   `json:"volume,omitempty"` // 0–100
}

// SonosStatus is the Sonos part of the snapshot, for the dashboard.
type SonosStatus struct {
	Configured bool   `json:"configured"`
	Connected  bool   `json:"connected"`
	Groups     int    `json:"groups"`
	Error      string `json:"error,omitempty"`
}

type sonosGroup struct {
	coordinator, ip, name string
	members               int
}

func sonosAddr(ip string) string { return net.JoinHostPort(ip, strconv.Itoa(sonosPortForTest)) }

// sonosSOAP calls one UPnP action and returns the response body.
func (s *Service) sonosSOAP(ctx context.Context, ip, path, service, action, args string) (string, error) {
	body := `<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>` +
		`<u:` + action + ` xmlns:u="urn:schemas-upnp-org:service:` + service + `:1">` + args + `</u:` + action + `></s:Body></s:Envelope>`
	ctx, cancel := context.WithTimeout(ctx, 4*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, "http://"+sonosAddr(ip)+path, strings.NewReader(body))
	if err != nil {
		return "", err
	}
	req.Header.Set("Content-Type", `text/xml; charset="utf-8"`)
	req.Header.Set("SOAPACTION", `"urn:schemas-upnp-org:service:`+service+`:1#`+action+`"`)
	res, err := s.client.Do(req)
	if err != nil {
		return "", fmt.Errorf("the Sonos speaker at %s does not answer", ip)
	}
	defer res.Body.Close()
	data, _ := io.ReadAll(io.LimitReader(res.Body, 2<<20))
	if res.StatusCode != http.StatusOK {
		return "", fmt.Errorf("Sonos refused %s (HTTP %d)", action, res.StatusCode)
	}
	return string(data), nil
}

// xmlValue reads <tag>…</tag> from a SOAP answer (unescaped).
func xmlValue(doc, tag string) string {
	i := strings.Index(doc, "<"+tag+">")
	if i < 0 {
		return ""
	}
	rest := doc[i+len(tag)+2:]
	j := strings.Index(rest, "</"+tag+">")
	if j < 0 {
		return ""
	}
	return html.UnescapeString(rest[:j])
}

// sonosGroups reads the zone groups from any speaker.
func (s *Service) sonosGroups(ctx context.Context, ip string) ([]sonosGroup, error) {
	doc, err := s.sonosSOAP(ctx, ip, "/ZoneGroupTopology/Control", "ZoneGroupTopology", "GetZoneGroupState", "")
	if err != nil {
		return nil, err
	}
	state := xmlValue(doc, "ZoneGroupState")
	var parsed struct {
		Groups []struct {
			Coordinator string `xml:"Coordinator,attr"`
			Members     []struct {
				UUID      string `xml:"UUID,attr"`
				Location  string `xml:"Location,attr"`
				ZoneName  string `xml:"ZoneName,attr"`
				Invisible string `xml:"Invisible,attr"`
			} `xml:"ZoneGroupMember"`
		} `xml:"ZoneGroups>ZoneGroup"`
	}
	if err := xml.Unmarshal([]byte(state), &parsed); err != nil {
		return nil, errors.New("Sonos sent an unreadable group list")
	}
	var out []sonosGroup
	for _, g := range parsed.Groups {
		grp := sonosGroup{coordinator: g.Coordinator}
		for _, m := range g.Members {
			if m.Invisible == "1" {
				continue // surround speakers and subwoofers
			}
			grp.members++
			if m.UUID == g.Coordinator {
				grp.name = m.ZoneName
				if u, err := url.Parse(m.Location); err == nil {
					grp.ip = u.Hostname()
				}
			}
		}
		if grp.ip != "" && sonosUUID.MatchString(grp.coordinator) {
			out = append(out, grp)
		}
	}
	return out, nil
}

// DiscoverSonos finds speakers with an SSDP search and saves their addresses.
func (s *Service) DiscoverSonos(ctx context.Context) (int, error) {
	conn, err := net.ListenPacket("udp4", ":0")
	if err != nil {
		return 0, err
	}
	defer conn.Close()
	msg := "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: urn:schemas-upnp-org:device:ZonePlayer:1\r\n\r\n"
	to := &net.UDPAddr{IP: net.IPv4(239, 255, 255, 250), Port: 1900}
	for i := 0; i < 2; i++ {
		_, _ = conn.WriteTo([]byte(msg), to)
	}
	_ = conn.SetDeadline(time.Now().Add(3 * time.Second))
	seen := map[string]bool{}
	var ips []string
	buf := make([]byte, 2048)
	for {
		n, from, err := conn.ReadFrom(buf)
		if err != nil {
			break
		}
		if !bytes.Contains(bytes.ToLower(buf[:n]), []byte("sonos")) {
			continue
		}
		if ua, ok := from.(*net.UDPAddr); ok && !seen[ua.IP.String()] {
			seen[ua.IP.String()] = true
			ips = append(ips, ua.IP.String())
		}
	}
	if len(ips) == 0 {
		return 0, errors.New("no Sonos speakers answered on this network")
	}
	return s.saveSonos(ctx, ips)
}

// AddSonos adds a speaker by IP (when discovery is blocked by the network).
func (s *Service) AddSonos(ctx context.Context, ip string) (int, error) {
	if net.ParseIP(ip) == nil {
		return 0, ErrBadArgs
	}
	return s.saveSonos(ctx, []string{ip})
}

func (s *Service) saveSonos(ctx context.Context, ips []string) (int, error) {
	groups, err := s.sonosGroups(ctx, ips[0])
	if err != nil {
		return 0, err
	}
	_, err = s.store.Update(func(c *config.Config) error {
		c.SmartHome.Sonos = append([]string{}, ips...)
		return nil
	})
	return len(groups), err
}

func (s *Service) sonosPart(ctx context.Context, ips []string, snap *Snapshot) {
	snap.Sonos = SonosStatus{Configured: len(ips) > 0}
	if len(ips) == 0 {
		return
	}
	var groups []sonosGroup
	var err error
	for _, ip := range ips {
		if groups, err = s.sonosGroups(ctx, ip); err == nil {
			break
		}
	}
	if err != nil {
		snap.Sonos.Error = err.Error()
		return
	}
	snap.Sonos.Connected, snap.Sonos.Groups = true, len(groups)
	for _, g := range groups {
		name := g.name
		if g.members > 1 {
			name = fmt.Sprintf("%s + %d", g.name, g.members-1)
		}
		dev := Device{ID: sonosPrefix + g.coordinator, Name: name, Room: g.name, Kind: "media", Available: true, State: "stopped", Media: &MediaInfo{}}
		if doc, err := s.sonosSOAP(ctx, g.ip, "/MediaRenderer/AVTransport/Control", "AVTransport", "GetTransportInfo", "<InstanceID>0</InstanceID>"); err == nil {
			switch xmlValue(doc, "CurrentTransportState") {
			case "PLAYING", "TRANSITIONING":
				dev.On, dev.State = true, "playing"
			case "PAUSED_PLAYBACK":
				dev.State = "paused"
			}
		} else {
			dev.Available = false
		}
		if doc, err := s.sonosSOAP(ctx, g.ip, "/MediaRenderer/AVTransport/Control", "AVTransport", "GetPositionInfo", "<InstanceID>0</InstanceID>"); err == nil {
			meta := xmlValue(doc, "TrackMetaData")
			dev.Media.Title, dev.Media.Artist = xmlValue(meta, "dc:title"), xmlValue(meta, "dc:creator")
		}
		if doc, err := s.sonosSOAP(ctx, g.ip, "/MediaRenderer/RenderingControl/Control", "RenderingControl", "GetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel>"); err == nil {
			if v, err := strconv.Atoi(xmlValue(doc, "CurrentVolume")); err == nil {
				dev.Media.Volume = &v
			}
		}
		snap.Devices = append(snap.Devices, dev)
	}
}

func (s *Service) sonosDo(ctx context.Context, a Action) error {
	uuid := strings.TrimPrefix(a.EntityID, sonosPrefix)
	if !sonosUUID.MatchString(uuid) {
		return ErrBadArgs
	}
	ips := s.settings().Sonos
	if len(ips) == 0 {
		return ErrSetup
	}
	var target *sonosGroup
	for _, ip := range ips {
		groups, err := s.sonosGroups(ctx, ip)
		if err != nil {
			continue
		}
		for i := range groups {
			if groups[i].coordinator == uuid {
				target = &groups[i]
			}
		}
		break
	}
	if target == nil {
		return ErrBadArgs
	}
	av := func(action, extra string) error {
		_, err := s.sonosSOAP(ctx, target.ip, "/MediaRenderer/AVTransport/Control", "AVTransport", action, "<InstanceID>0</InstanceID>"+extra)
		return err
	}
	switch a.Action {
	case "on":
		return av("Play", "<Speed>1</Speed>")
	case "off":
		return av("Pause", "")
	case "toggle":
		doc, err := s.sonosSOAP(ctx, target.ip, "/MediaRenderer/AVTransport/Control", "AVTransport", "GetTransportInfo", "<InstanceID>0</InstanceID>")
		if err != nil {
			return err
		}
		if xmlValue(doc, "CurrentTransportState") == "PLAYING" {
			return av("Pause", "")
		}
		return av("Play", "<Speed>1</Speed>")
	case "next":
		return av("Next", "")
	case "previous":
		return av("Previous", "")
	case "play_stream":
		if a.Option == "" {
			return ErrBadArgs
		}
		bridge := NewSonosLanBridge(s)
		if err := bridge.SetAVTransportURI(ctx, target.ip, a.Option, "AuraAmp Stream"); err != nil {
			return err
		}
		return av("Play", "<Speed>1</Speed>")
	case "volume":
		if a.Value == nil {
			return ErrBadArgs
		}
		v := int(math.Max(0, math.Min(100, math.Round(*a.Value))))
		_, err := s.sonosSOAP(ctx, target.ip, "/MediaRenderer/RenderingControl/Control", "RenderingControl", "SetVolume",
			fmt.Sprintf("<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>%d</DesiredVolume>", v))
		return err
	}
	return ErrBadArgs
}

// ForgetSonos removes the speakers from AuraCore.
func (s *Service) ForgetSonos() error {
	_, err := s.store.Update(func(c *config.Config) error {
		c.SmartHome.Sonos = nil
		return nil
	})
	return err
}
