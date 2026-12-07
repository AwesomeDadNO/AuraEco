package home

// IKEA Dirigera hub through its local REST API on https://<hub>:8443/v1 (no cloud). Pairing uses OAuth
// with PKCE: AuraCore asks for a code, the user presses the action button on the hub, and AuraCore trades
// the code for a long-lived token. The hub has a self-signed certificate; AuraCore pins its fingerprint at
// pairing and accepts only that certificate afterwards.

import (
	"bytes"
	"context"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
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

const dirigeraPrefix = "ikea:"

var (
	dirigeraID = regexp.MustCompile(`^[A-Za-z0-9_-]{1,80}$`)
	// dirigeraPortForTest lets tests use a local TLS server.
	dirigeraPortForTest = 8443
)

// DirigeraStatus is the IKEA part of the snapshot, for the dashboard.
type DirigeraStatus struct {
	Configured bool   `json:"configured"`
	Connected  bool   `json:"connected"`
	IP         string `json:"ip,omitempty"`
	Devices    int    `json:"devices"`
	Pairing    bool   `json:"pairing,omitempty"`
	Error      string `json:"error,omitempty"`
}

type dirigeraPairing struct {
	ip, code, verifier, fingerprint string
	until                           time.Time
}

func dirigeraBase(ip string) string {
	return "https://" + net.JoinHostPort(ip, strconv.Itoa(dirigeraPortForTest)) + "/v1"
}

// dirigeraClient accepts only the certificate with the given SHA-256 fingerprint; with an empty one it
// accepts any certificate and reports the fingerprint it saw (used once, while pairing).
func dirigeraClient(pin string, seen *string) *http.Client {
	return &http.Client{Timeout: 10 * time.Second, Transport: &http.Transport{TLSClientConfig: &tls.Config{
		InsecureSkipVerify: true, // a self-signed hub certificate: checked by fingerprint below instead
		VerifyPeerCertificate: func(raw [][]byte, _ [][]*x509.Certificate) error {
			if len(raw) == 0 {
				return errors.New("the IKEA hub sent no certificate")
			}
			sum := sha256.Sum256(raw[0])
			fp := hex.EncodeToString(sum[:])
			if seen != nil {
				*seen = fp
			}
			if pin != "" && fp != pin {
				return errors.New("the IKEA hub's certificate changed; pair it again")
			}
			return nil
		},
	}}}
}

// StartDirigera asks the hub for a pairing code. The user then presses the hub's action button.
func (s *Service) StartDirigera(ctx context.Context, ip string) error {
	if net.ParseIP(ip) == nil {
		return errors.New("enter the IKEA hub's IP address")
	}
	vb := make([]byte, 64)
	_, _ = rand.Read(vb)
	verifier := base64.RawURLEncoding.EncodeToString(vb)
	sum := sha256.Sum256([]byte(verifier))
	q := url.Values{"audience": {"homesmart.local"}, "response_type": {"code"},
		"code_challenge": {base64.RawURLEncoding.EncodeToString(sum[:])}, "code_challenge_method": {"S256"}}
	var fp string
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, dirigeraBase(ip)+"/oauth/authorize?"+q.Encode(), nil)
	if err != nil {
		return err
	}
	res, err := dirigeraClient("", &fp).Do(req)
	if err != nil {
		return fmt.Errorf("no IKEA hub answered at %s", ip)
	}
	defer res.Body.Close()
	var out struct {
		Code string `json:"code"`
	}
	if res.StatusCode != http.StatusOK || json.NewDecoder(io.LimitReader(res.Body, 64<<10)).Decode(&out) != nil || out.Code == "" {
		return errors.New("the IKEA hub did not start pairing")
	}
	s.mu.Lock()
	s.dirigeraPair = &dirigeraPairing{ip: ip, code: out.Code, verifier: verifier, fingerprint: fp, until: time.Now().Add(90 * time.Second)}
	s.mu.Unlock()
	return nil
}

// FinishDirigera trades the pairing code for a token once the action button was pressed.
// It returns (false, nil) while the button has not been pressed yet.
func (s *Service) FinishDirigera(ctx context.Context) (bool, int, error) {
	s.mu.Lock()
	p := s.dirigeraPair
	s.mu.Unlock()
	if p == nil || time.Now().After(p.until) {
		return false, 0, errors.New("pairing timed out; start again")
	}
	form := url.Values{"code": {p.code}, "name": {"AuraCore"}, "grant_type": {"authorization_code"}, "code_verifier": {p.verifier}}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, dirigeraBase(p.ip)+"/oauth/token", strings.NewReader(form.Encode()))
	if err != nil {
		return false, 0, err
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	res, err := dirigeraClient(p.fingerprint, nil).Do(req)
	if err != nil {
		return false, 0, err
	}
	defer res.Body.Close()
	var out struct {
		Token string `json:"access_token"`
	}
	if res.StatusCode != http.StatusOK || json.NewDecoder(io.LimitReader(res.Body, 64<<10)).Decode(&out) != nil || out.Token == "" {
		return false, 0, nil // not pressed yet
	}
	c := config.DirigeraHub{IP: p.ip, Token: out.Token, Fingerprint: p.fingerprint}
	devices, err := s.dirigeraDevices(ctx, c)
	if err != nil {
		return false, 0, err
	}
	if _, err := s.store.Update(func(cfg *config.Config) error {
		cfg.SmartHome.Dirigera = c
		return nil
	}); err != nil {
		return false, 0, err
	}
	s.mu.Lock()
	s.dirigeraPair = nil
	s.mu.Unlock()
	return true, len(devices), nil
}

func (s *Service) dirigeraCall(ctx context.Context, c config.DirigeraHub, method, path string, body any, out any) error {
	var r io.Reader
	if body != nil {
		b, _ := json.Marshal(body)
		r = bytes.NewReader(b)
	}
	req, err := http.NewRequestWithContext(ctx, method, dirigeraBase(c.IP)+path, r)
	if err != nil {
		return err
	}
	req.Header.Set("Authorization", "Bearer "+c.Token)
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	res, err := dirigeraClient(c.Fingerprint, nil).Do(req)
	if err != nil {
		return fmt.Errorf("IKEA hub: %w", err)
	}
	defer res.Body.Close()
	if res.StatusCode == http.StatusUnauthorized {
		return errors.New("the IKEA hub no longer accepts AuraCore; pair it again")
	}
	if res.StatusCode < 200 || res.StatusCode > 299 {
		return fmt.Errorf("IKEA hub answered HTTP %d", res.StatusCode)
	}
	if out != nil {
		return json.NewDecoder(io.LimitReader(res.Body, 8<<20)).Decode(out)
	}
	return nil
}

type dirigeraDevice struct {
	ID          string `json:"id"`
	Type        string `json:"type"`
	DeviceType  string `json:"deviceType"`
	IsReachable bool   `json:"isReachable"`
	Room        *struct {
		Name string `json:"name"`
	} `json:"room"`
	Attributes struct {
		CustomName  string   `json:"customName"`
		IsOn        *bool    `json:"isOn"`
		LightLevel  *int     `json:"lightLevel"`
		BlindsLevel *int     `json:"blindsCurrentLevel"`
		Temperature *float64 `json:"currentTemperature"`
		Humidity    *float64 `json:"currentRH"`
		IsOpen      *bool    `json:"isOpen"`
	} `json:"attributes"`
}

func (s *Service) dirigeraDevices(ctx context.Context, c config.DirigeraHub) ([]dirigeraDevice, error) {
	var list []dirigeraDevice
	err := s.dirigeraCall(ctx, c, http.MethodGet, "/devices", nil, &list)
	return list, err
}

func (s *Service) dirigeraPart(ctx context.Context, c config.DirigeraHub, snap *Snapshot) {
	s.mu.Lock()
	pairing := s.dirigeraPair != nil && time.Now().Before(s.dirigeraPair.until)
	s.mu.Unlock()
	snap.Dirigera = DirigeraStatus{Configured: c.Token != "", IP: c.IP, Pairing: pairing}
	if c.Token == "" {
		return
	}
	list, err := s.dirigeraDevices(ctx, c)
	if err != nil {
		snap.Dirigera.Error = err.Error()
		return
	}
	snap.Dirigera.Connected = true
	for _, d := range list {
		if !dirigeraID.MatchString(d.ID) {
			continue
		}
		a := d.Attributes
		dev := Device{ID: dirigeraPrefix + d.ID, Name: a.CustomName, Available: d.IsReachable}
		if d.Room != nil {
			dev.Room = d.Room.Name
		}
		on := a.IsOn != nil && *a.IsOn
		switch d.DeviceType {
		case "light":
			dev.Kind, dev.On, dev.Dimmable = "light", on, a.LightLevel != nil
			if on && a.LightLevel != nil {
				b := *a.LightLevel
				dev.Brightness = &b
			}
		case "outlet":
			dev.Kind, dev.On = "switch", on
		case "blinds":
			// Dirigera's level is how far the blind is closed (0 = fully open).
			dev.Kind, dev.On = "cover", a.BlindsLevel == nil || *a.BlindsLevel < 100
		case "environmentSensor":
			if a.Temperature != nil {
				t := *a.Temperature
				temp := dev
				temp.ID, temp.Kind, temp.Value, temp.Unit, temp.DeviceClass = dev.ID+":temperature", "sensor", &t, "°C", "temperature"
				snap.Devices = append(snap.Devices, temp)
				snap.Dirigera.Devices++
			}
			if a.Humidity == nil {
				continue
			}
			h := *a.Humidity
			dev.ID, dev.Kind, dev.Value, dev.Unit, dev.DeviceClass = dev.ID+":humidity", "sensor", &h, "%", "humidity"
			dev.Name = a.CustomName + " (humidity)"
		case "openCloseSensor":
			dev.Kind, dev.DeviceClass, dev.On = "sensor", "door", a.IsOpen != nil && *a.IsOpen
		default:
			continue
		}
		dev.State = map[bool]string{true: "on", false: "off"}[dev.On]
		snap.Devices = append(snap.Devices, dev)
		snap.Dirigera.Devices++
	}
	var scenes []struct {
		ID   string `json:"id"`
		Info struct {
			Name string `json:"name"`
		} `json:"info"`
	}
	if s.dirigeraCall(ctx, c, http.MethodGet, "/scenes", nil, &scenes) == nil {
		for _, sc := range scenes {
			if dirigeraID.MatchString(sc.ID) {
				snap.Scenes = append(snap.Scenes, Device{ID: dirigeraPrefix + "scene:" + sc.ID, Name: sc.Info.Name, Kind: "scene", Available: true})
			}
		}
	}
}

func (s *Service) dirigeraDo(ctx context.Context, a Action) error {
	rest := strings.TrimPrefix(a.EntityID, dirigeraPrefix)
	c := s.settings().Dirigera
	if c.Token == "" {
		return ErrSetup
	}
	if id, ok := strings.CutPrefix(rest, "scene:"); ok {
		if !dirigeraID.MatchString(id) || (a.Action != "activate" && a.Action != "on" && a.Action != "toggle") {
			return ErrBadArgs
		}
		return s.dirigeraCall(ctx, c, http.MethodPost, "/scenes/"+id+"/trigger", nil, nil)
	}
	if !dirigeraID.MatchString(rest) {
		return ErrBadArgs
	}
	list, err := s.dirigeraDevices(ctx, c)
	if err != nil {
		return err
	}
	var d *dirigeraDevice
	for i := range list {
		if list[i].ID == rest {
			d = &list[i]
		}
	}
	if d == nil {
		return ErrBadArgs
	}
	attrs := map[string]any{}
	switch a.Action {
	case "on", "off", "toggle":
		want := a.Action == "on"
		if d.DeviceType == "blinds" {
			if a.Action == "toggle" {
				want = d.Attributes.BlindsLevel != nil && *d.Attributes.BlindsLevel >= 100
			}
			attrs["blindsTargetLevel"] = map[bool]int{true: 0, false: 100}[want]
			break
		}
		if d.DeviceType != "light" && d.DeviceType != "outlet" {
			return ErrBadArgs
		}
		if a.Action == "toggle" {
			want = !(d.Attributes.IsOn != nil && *d.Attributes.IsOn)
		}
		attrs["isOn"] = want
	case "brightness":
		if d.DeviceType != "light" || a.Value == nil {
			return ErrBadArgs
		}
		pct := int(math.Max(0, math.Min(100, math.Round(*a.Value))))
		if pct == 0 {
			attrs["isOn"] = false
		} else {
			if err := s.dirigeraCall(ctx, c, http.MethodPatch, "/devices/"+rest, []any{map[string]any{"attributes": map[string]any{"isOn": true}}}, nil); err != nil {
				return err
			}
			attrs["lightLevel"] = pct
		}
	default:
		return ErrBadArgs
	}
	return s.dirigeraCall(ctx, c, http.MethodPatch, "/devices/"+rest, []any{map[string]any{"attributes": attrs}}, nil)
}

// ForgetDirigera disconnects the IKEA hub (it keeps working in the IKEA Home smart app).
func (s *Service) ForgetDirigera() error {
	s.mu.Lock()
	s.dirigeraPair = nil
	s.mu.Unlock()
	_, err := s.store.Update(func(cfg *config.Config) error {
		cfg.SmartHome.Dirigera = config.DirigeraHub{}
		return nil
	})
	return err
}
