package home

// Philips Hue over the bridge's local REST API (v1): lights, rooms and scenes without Home Assistant.
// Ids handed to the dashboard and apps are "hue:light:<id>" and "hue:scene:<group>:<scene>".

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"net"
	"net/http"
	"net/url"
	"regexp"
	"strings"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

const huePrefix = "hue:"

var (
	hueID = regexp.MustCompile(`^hue:(light:[A-Za-z0-9_-]{1,64}|scene:[A-Za-z0-9_-]{1,64}:[A-Za-z0-9_-]{1,64})$`)

	// ErrHueLinkButton means the bridge wants its round link button pressed before it hands out a key.
	ErrHueLinkButton = errors.New("press the link button on the Hue bridge, then try again")
	errHueSetup      = errors.New("the Hue bridge is not set up")
)

// HueStatus describes the Hue bridge part of a snapshot.
type HueStatus struct {
	Configured bool   `json:"configured"`
	Connected  bool   `json:"connected"`
	Address    string `json:"address,omitempty"`
	Name       string `json:"name,omitempty"`
	Error      string `json:"error,omitempty"`
}

// HueBridgeFound is one bridge found on the network.
type HueBridgeFound struct {
	ID      string `json:"id"`
	Address string `json:"address"`
}

// DiscoveryURL is Philips' bridge lookup, which lists bridges on the caller's own network.
// It is a variable so tests can point it elsewhere.
var DiscoveryURL = "https://discovery.meethue.com/"

// NormalizeHueAddress accepts "192.168.1.20", "hue.local" or "http://192.168.1.20" and returns host[:port].
func NormalizeHueAddress(raw string) (string, error) {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return "", nil
	}
	if !strings.Contains(raw, "://") {
		raw = "http://" + raw
	}
	u, err := url.Parse(raw)
	if err != nil || u.Host == "" || u.User != nil || strings.Trim(u.Path, "/") != "" || u.RawQuery != "" {
		return "", errors.New("enter the Hue bridge's IP address, for example 192.168.1.20")
	}
	return u.Host, nil
}

// DiscoverHue asks Philips' lookup service for bridges on this network. Only private addresses are returned.
func (s *Service) DiscoverHue(ctx context.Context) ([]HueBridgeFound, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, DiscoveryURL, nil)
	if err != nil {
		return nil, err
	}
	res, err := s.client.Do(req)
	if err != nil {
		return nil, fmt.Errorf("could not look for Hue bridges: %w", err)
	}
	defer res.Body.Close()
	if res.StatusCode >= 300 {
		return nil, fmt.Errorf("the Hue lookup answered %s", res.Status)
	}
	var found []struct {
		ID string `json:"id"`
		IP string `json:"internalipaddress"`
	}
	if err := json.NewDecoder(io.LimitReader(res.Body, 1<<20)).Decode(&found); err != nil {
		return nil, errors.New("unexpected answer from the Hue lookup")
	}
	out := []HueBridgeFound{}
	for _, b := range found {
		if ip := net.ParseIP(b.IP); ip != nil && (ip.IsPrivate() || ip.IsLoopback() || ip.IsLinkLocalUnicast()) {
			out = append(out, HueBridgeFound{ID: b.ID, Address: b.IP})
		}
	}
	return out, nil
}

// PairHue asks the bridge for a key. It fails with ErrHueLinkButton until the button has been pressed.
func (s *Service) PairHue(ctx context.Context, address string) (config.HueBridge, error) {
	data, err := s.hueCall(ctx, config.HueBridge{Address: address}, http.MethodPost, "/api", map[string]string{"devicetype": "auracore#hub"})
	if err != nil {
		return config.HueBridge{}, err
	}
	var answer []struct {
		Success struct {
			Username string `json:"username"`
		} `json:"success"`
	}
	if json.Unmarshal(data, &answer) != nil || len(answer) == 0 || answer[0].Success.Username == "" {
		return config.HueBridge{}, errors.New("unexpected answer from the Hue bridge")
	}
	bridge := config.HueBridge{Address: address, Username: answer[0].Success.Username}
	if raw, err := s.hueCall(ctx, bridge, http.MethodGet, "/api/"+bridge.Username+"/config", nil); err == nil {
		var cfg struct {
			Name string `json:"name"`
		}
		if json.Unmarshal(raw, &cfg) == nil {
			bridge.Name = cfg.Name
		}
	}
	return bridge, nil
}

// hueCall sends one request to the bridge and turns Hue's in-body error objects into Go errors.
func (s *Service) hueCall(ctx context.Context, b config.HueBridge, method, path string, body any) ([]byte, error) {
	if b.Address == "" {
		return nil, errHueSetup
	}
	var rd io.Reader
	if body != nil {
		raw, err := json.Marshal(body)
		if err != nil {
			return nil, err
		}
		rd = bytes.NewReader(raw)
	}
	req, err := http.NewRequestWithContext(ctx, method, "http://"+b.Address+path, rd)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	res, err := s.client.Do(req)
	if err != nil {
		return nil, fmt.Errorf("cannot reach the Hue bridge: %w", err)
	}
	defer res.Body.Close()
	data, err := io.ReadAll(io.LimitReader(res.Body, 8<<20))
	if err != nil {
		return nil, err
	}
	if res.StatusCode >= 300 {
		return nil, fmt.Errorf("the Hue bridge answered %s", res.Status)
	}
	if trimmed := bytes.TrimSpace(data); len(trimmed) > 0 && trimmed[0] == '[' {
		var items []struct {
			Error *struct {
				Type        int    `json:"type"`
				Description string `json:"description"`
			} `json:"error"`
		}
		if json.Unmarshal(trimmed, &items) == nil {
			for _, it := range items {
				switch {
				case it.Error == nil:
				case it.Error.Type == 101:
					return nil, ErrHueLinkButton
				case it.Error.Type == 1:
					return nil, errors.New("the Hue bridge no longer accepts AuraCore – connect it again")
				default:
					return nil, errors.New("Hue bridge: " + it.Error.Description)
				}
			}
		}
	}
	return data, nil
}

type hueLight struct {
	Name  string `json:"name"`
	State struct {
		On        bool `json:"on"`
		Bri       *int `json:"bri"`
		Reachable bool `json:"reachable"`
	} `json:"state"`
}

type hueGroup struct {
	Name   string   `json:"name"`
	Type   string   `json:"type"`
	Lights []string `json:"lights"`
}

type hueScene struct {
	Name    string `json:"name"`
	Type    string `json:"type"`
	Group   string `json:"group"`
	Recycle bool   `json:"recycle"`
}

// huePart adds the bridge's lights and scenes to snap.
func (s *Service) huePart(ctx context.Context, b config.HueBridge, snap *Snapshot) {
	snap.Hue = HueStatus{Configured: b.Address != "" && b.Username != "", Address: b.Address, Name: b.Name}
	if !snap.Hue.Configured {
		return
	}
	base := "/api/" + b.Username
	var lights map[string]hueLight
	var groups map[string]hueGroup
	var scenes map[string]hueScene
	for _, part := range []struct {
		path string
		into any
	}{{"/lights", &lights}, {"/groups", &groups}, {"/scenes", &scenes}} {
		data, err := s.hueCall(ctx, b, http.MethodGet, base+part.path, nil)
		if err == nil && json.Unmarshal(data, part.into) != nil {
			err = errors.New("unexpected answer from the Hue bridge")
		}
		if err != nil {
			snap.Hue.Error = err.Error()
			return
		}
	}
	snap.Hue.Connected = true

	roomOf := map[string]string{} // light id -> room name
	for _, g := range groups {
		if g.Type == "Room" {
			for _, id := range g.Lights {
				roomOf[id] = g.Name
			}
		}
	}
	for id, l := range lights {
		d := Device{ID: huePrefix + "light:" + id, Name: l.Name, Kind: "light", Room: roomOf[id],
			On: l.State.On && l.State.Reachable, Available: l.State.Reachable, Dimmable: l.State.Bri != nil}
		d.State = map[bool]string{true: "on", false: "off"}[d.On]
		if l.State.Bri != nil && d.On {
			pct := int(math.Max(1, math.Round(float64(*l.State.Bri)/254*100))) // a lit light never shows 0 %
			d.Brightness = &pct
		}
		if hueID.MatchString(d.ID) {
			snap.Devices = append(snap.Devices, d)
		}
	}
	for id, sc := range scenes {
		g, ok := groups[sc.Group]
		if sc.Type != "GroupScene" || sc.Recycle || !ok {
			continue
		}
		d := Device{ID: huePrefix + "scene:" + sc.Group + ":" + id, Name: sc.Name, Kind: "scene", Available: true}
		if g.Type == "Room" {
			d.Room = g.Name
		}
		if hueID.MatchString(d.ID) {
			snap.Scenes = append(snap.Scenes, d)
		}
	}
}

// hueDo runs an action on a Hue light or scene.
func (s *Service) hueDo(ctx context.Context, a Action) error {
	if !hueID.MatchString(a.EntityID) {
		return ErrBadArgs
	}
	b := s.settings().Hue
	if b.Address == "" || b.Username == "" {
		return errHueSetup
	}
	base := "/api/" + b.Username
	parts := strings.Split(strings.TrimPrefix(a.EntityID, huePrefix), ":")
	if parts[0] == "scene" {
		if a.Action != "activate" && a.Action != "on" && a.Action != "toggle" {
			return ErrBadArgs
		}
		_, err := s.hueCall(ctx, b, http.MethodPut, base+"/groups/"+parts[1]+"/action", map[string]string{"scene": parts[2]})
		return err
	}
	light := base + "/lights/" + parts[1]
	state := map[string]any{}
	switch a.Action {
	case "on":
		state["on"] = true
	case "off":
		state["on"] = false
	case "toggle":
		data, err := s.hueCall(ctx, b, http.MethodGet, light, nil)
		if err != nil {
			return err
		}
		var l hueLight
		if json.Unmarshal(data, &l) != nil {
			return errors.New("unexpected answer from the Hue bridge")
		}
		state["on"] = !l.State.On
	case "brightness":
		if a.Value == nil {
			return ErrBadArgs
		}
		pct := math.Max(0, math.Min(100, math.Round(*a.Value)))
		if pct == 0 {
			state["on"] = false
		} else {
			state["on"], state["bri"] = true, int(math.Max(1, math.Round(pct*254/100)))
		}
	default:
		return ErrBadArgs
	}
	_, err := s.hueCall(ctx, b, http.MethodPut, light+"/state", state)
	return err
}
