package home

// Google Nest through Google's Smart Device Management (SDM) API: doorbells, cameras and thermostats.
// AuraCore links the owner's Google account with OAuth (sdm.service + pubsub scopes), lists devices,
// sets thermostat temperatures, starts WebRTC live views, fetches event snapshots and pulls real-time
// events (doorbell press, person, motion, sound) from the owner's Pub/Sub subscription.
// Ids handed to the dashboard and apps are "nest:<device id>".

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

const nestPrefix = "nest:"

// Google endpoints; variables so tests can point them at a fake.
var (
	NestAuthURL  = "https://nestservices.google.com/partnerconnections"
	NestTokenURL = "https://oauth2.googleapis.com/token"
	NestAPIURL   = "https://smartdevicemanagement.googleapis.com/v1"
	PubSubAPIURL = "https://pubsub.googleapis.com/v1"
)

var (
	nestID      = regexp.MustCompile(`^nest:[A-Za-z0-9_-]{1,200}$`)
	nestProject = regexp.MustCompile(`^[A-Za-z0-9_-]{1,100}$`)
	nestSub     = regexp.MustCompile(`^projects/[a-z][a-z0-9-]{4,61}[a-z0-9]/subscriptions/[A-Za-z][A-Za-z0-9._~+%-]{2,254}$`)
	nestEventID = regexp.MustCompile(`^[A-Za-z0-9_+/=-]{1,500}$`)

	errNestSetup = errors.New("Google Nest is not linked")
)

// NestStatus describes the Nest part of a snapshot.
type NestStatus struct {
	Configured bool   `json:"configured"` // project id and OAuth client entered
	Linked     bool   `json:"linked"`     // Google account linked (refresh token saved)
	Connected  bool   `json:"connected"`  // devices could be read just now
	Events     bool   `json:"events"`     // Pub/Sub subscription set and answering
	ProjectID  string `json:"project_id,omitempty"`
	ClientID   string `json:"client_id,omitempty"`
	Subscribed string `json:"subscription,omitempty"`
	Error      string `json:"error,omitempty"`
}

// HomeEvent is something that happened at home, for example a doorbell press.
type HomeEvent struct {
	Device     string    `json:"device"` // nest:<id>
	DeviceName string    `json:"device_name"`
	Kind       string    `json:"kind"` // chime, person, motion, sound
	Time       time.Time `json:"time"`
	EventID    string    `json:"event_id,omitempty"` // for the event snapshot
}

// ValidNestSettings checks a project id and Pub/Sub subscription before they are saved.
func ValidNestSettings(project, subscription string) error {
	if project != "" && !nestProject.MatchString(project) {
		return errors.New("the Device Access project id looks wrong")
	}
	if subscription != "" && !nestSub.MatchString(subscription) {
		return errors.New("the subscription must look like projects/<cloud project>/subscriptions/<name>")
	}
	return nil
}

// NestAuthLink is the Google page where the owner allows AuraCore to use their Nest devices.
func NestAuthLink(c config.NestConfig, redirectURI, state string) (string, error) {
	if c.ProjectID == "" || c.ClientID == "" {
		return "", errors.New("enter the Device Access project id and OAuth client id first")
	}
	q := url.Values{
		"redirect_uri":  {redirectURI},
		"access_type":   {"offline"},
		"prompt":        {"consent"},
		"client_id":     {c.ClientID},
		"response_type": {"code"},
		"scope":         {"https://www.googleapis.com/auth/sdm.service https://www.googleapis.com/auth/pubsub"},
		"state":         {state},
	}
	return NestAuthURL + "/" + url.PathEscape(c.ProjectID) + "/auth?" + q.Encode(), nil
}

// NestExchange turns the code Google sent back into a refresh token.
func (s *Service) NestExchange(ctx context.Context, c config.NestConfig, code, redirectURI string) (string, error) {
	tok, err := s.nestToken(ctx, url.Values{"client_id": {c.ClientID}, "client_secret": {c.ClientSecret},
		"code": {code}, "grant_type": {"authorization_code"}, "redirect_uri": {redirectURI}})
	if err != nil {
		return "", err
	}
	if tok.RefreshToken == "" {
		return "", errors.New("Google did not hand out a refresh token – remove AuraCore's access in your Google account and link again")
	}
	s.mu.Lock()
	s.nestAccess, s.nestAccessUntil = tok.AccessToken, time.Now().Add(time.Duration(tok.ExpiresIn-60)*time.Second)
	s.mu.Unlock()
	return tok.RefreshToken, nil
}

type nestTokenAnswer struct {
	AccessToken  string `json:"access_token"`
	RefreshToken string `json:"refresh_token"`
	ExpiresIn    int    `json:"expires_in"`
	Error        string `json:"error"`
	Description  string `json:"error_description"`
}

func (s *Service) nestToken(ctx context.Context, form url.Values) (nestTokenAnswer, error) {
	var tok nestTokenAnswer
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, NestTokenURL, strings.NewReader(form.Encode()))
	if err != nil {
		return tok, err
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	res, err := s.client.Do(req)
	if err != nil {
		return tok, fmt.Errorf("cannot reach Google: %w", err)
	}
	defer res.Body.Close()
	_ = json.NewDecoder(io.LimitReader(res.Body, 1<<20)).Decode(&tok)
	if res.StatusCode != http.StatusOK || tok.AccessToken == "" {
		msg := tok.Description
		if msg == "" {
			msg = tok.Error
		}
		if msg == "" {
			msg = res.Status
		}
		return tok, errors.New("Google refused the sign-in: " + msg)
	}
	return tok, nil
}

// nestAccessToken returns a valid access token, refreshing it when it has expired.
func (s *Service) nestAccessToken(ctx context.Context) (string, error) {
	c := s.settings().Nest
	if c.RefreshToken == "" || c.ProjectID == "" {
		return "", errNestSetup
	}
	s.mu.Lock()
	if s.nestAccess != "" && time.Now().Before(s.nestAccessUntil) && s.nestAccessFor == c.RefreshToken {
		tok := s.nestAccess
		s.mu.Unlock()
		return tok, nil
	}
	s.mu.Unlock()
	tok, err := s.nestToken(ctx, url.Values{"client_id": {c.ClientID}, "client_secret": {c.ClientSecret},
		"refresh_token": {c.RefreshToken}, "grant_type": {"refresh_token"}})
	if err != nil {
		return "", err
	}
	s.mu.Lock()
	s.nestAccess, s.nestAccessFor = tok.AccessToken, c.RefreshToken
	s.nestAccessUntil = time.Now().Add(time.Duration(max(tok.ExpiresIn-60, 30)) * time.Second)
	s.mu.Unlock()
	return tok.AccessToken, nil
}

// nestCall sends an authorised JSON request to Google.
func (s *Service) nestCall(ctx context.Context, method, endpoint string, body, out any) error {
	token, err := s.nestAccessToken(ctx)
	if err != nil {
		return err
	}
	var rd io.Reader
	if body != nil {
		b, err := json.Marshal(body)
		if err != nil {
			return err
		}
		rd = bytes.NewReader(b)
	}
	req, err := http.NewRequestWithContext(ctx, method, endpoint, rd)
	if err != nil {
		return err
	}
	req.Header.Set("Authorization", "Bearer "+token)
	req.Header.Set("Content-Type", "application/json")
	res, err := s.client.Do(req)
	if err != nil {
		return fmt.Errorf("cannot reach Google: %w", err)
	}
	defer res.Body.Close()
	data, _ := io.ReadAll(io.LimitReader(res.Body, 8<<20))
	if res.StatusCode >= 300 {
		var e struct {
			Error struct {
				Message string `json:"message"`
			} `json:"error"`
		}
		_ = json.Unmarshal(data, &e)
		if e.Error.Message != "" {
			return errors.New("Google Nest: " + e.Error.Message)
		}
		return fmt.Errorf("Google Nest answered %s", res.Status)
	}
	if out != nil && len(data) > 0 {
		return json.Unmarshal(data, out)
	}
	return nil
}

type nestDevice struct {
	Name            string                     `json:"name"` // enterprises/<p>/devices/<id>
	Type            string                     `json:"type"`
	Traits          map[string]json.RawMessage `json:"traits"`
	ParentRelations []struct {
		DisplayName string `json:"displayName"`
	} `json:"parentRelations"`
}

func (d nestDevice) id() string { return d.Name[strings.LastIndex(d.Name, "/")+1:] }

func (d nestDevice) trait(name string, into any) bool {
	raw, ok := d.Traits["sdm.devices.traits."+name]
	return ok && json.Unmarshal(raw, into) == nil
}

func (s *Service) nestDevicesURL(c config.NestConfig) string {
	return NestAPIURL + "/enterprises/" + url.PathEscape(c.ProjectID) + "/devices"
}

func (s *Service) nestDevices(ctx context.Context) ([]nestDevice, error) {
	var out struct {
		Devices []nestDevice `json:"devices"`
	}
	err := s.nestCall(ctx, http.MethodGet, s.nestDevicesURL(s.settings().Nest), nil, &out)
	return out.Devices, err
}

// nestPart adds Nest devices and the latest events to snap.
func (s *Service) nestPart(ctx context.Context, c config.NestConfig, snap *Snapshot) {
	snap.Nest = NestStatus{Configured: c.ProjectID != "" && c.ClientID != "" && c.ClientSecret != "", Linked: c.RefreshToken != "",
		ProjectID: c.ProjectID, ClientID: c.ClientID, Subscribed: c.Subscription}
	s.mu.Lock()
	snap.Nest.Events = c.Subscription != "" && s.nestPullOK
	events := append([]HomeEvent(nil), s.events...)
	pullErr := s.nestPullErr
	s.mu.Unlock()
	snap.Events = events
	if !snap.Nest.Linked {
		return
	}
	list, err := s.nestDevices(ctx)
	if err != nil {
		snap.Nest.Error = err.Error()
		return
	}
	if c.Subscription != "" && !snap.Nest.Events && pullErr != "" {
		snap.Nest.Error = "events: " + pullErr
	}
	snap.Nest.Connected = true
	last := map[string]HomeEvent{}
	for _, e := range events {
		last[e.Device] = e // events are oldest first, so the newest wins
	}
	names := map[string]string{}
	for _, d := range list {
		dev := Device{ID: nestPrefix + d.id(), Available: true}
		if len(d.ParentRelations) > 0 {
			dev.Room = d.ParentRelations[0].DisplayName
		}
		var info struct {
			CustomName string `json:"customName"`
		}
		d.trait("Info", &info)
		var conn struct {
			Status string `json:"status"`
		}
		if d.trait("Connectivity", &conn) && conn.Status == "OFFLINE" {
			dev.Available = false
		}
		switch d.Type {
		case "sdm.devices.types.THERMOSTAT":
			dev.Kind, dev.Name = "climate", "Nest Thermostat"
			var temp struct {
				C *float64 `json:"ambientTemperatureCelsius"`
			}
			if d.trait("Temperature", &temp) {
				dev.Value = temp.C
			}
			var mode struct {
				Mode string `json:"mode"`
			}
			d.trait("ThermostatMode", &mode)
			dev.State, dev.On = strings.ToLower(mode.Mode), mode.Mode != "" && mode.Mode != "OFF"
			var set struct {
				Heat *float64 `json:"heatCelsius"`
				Cool *float64 `json:"coolCelsius"`
			}
			if d.trait("ThermostatTemperatureSetpoint", &set) {
				dev.Target = set.Heat
				if mode.Mode == "COOL" {
					dev.Target = set.Cool
				}
			}
			dev.Unit = "°C"
		case "sdm.devices.types.DOORBELL":
			dev.Kind, dev.Name = "doorbell", "Nest Doorbell"
		case "sdm.devices.types.CAMERA", "sdm.devices.types.DISPLAY":
			dev.Kind, dev.Name = "camera", "Nest Cam"
		default:
			continue
		}
		if info.CustomName != "" {
			dev.Name = info.CustomName
		} else if dev.Room != "" {
			dev.Name = dev.Room + " " + dev.Name
		}
		var live struct {
			Protocols []string `json:"supportedProtocols"`
		}
		if d.trait("CameraLiveStream", &live) {
			for _, p := range live.Protocols {
				if p == "WEB_RTC" || p == "RTSP" {
					dev.Live = true
				}
			}
		}
		if e, ok := last[dev.ID]; ok {
			dev.LastEvent = &e
		}
		if nestID.MatchString(dev.ID) {
			names[dev.ID] = dev.Name
			snap.Devices = append(snap.Devices, dev)
		}
	}
	s.mu.Lock()
	s.nestNames = names
	s.mu.Unlock()
}

// nestExecute runs an SDM command on one device and returns its results.
func (s *Service) nestExecute(ctx context.Context, id, command string, params map[string]any, out any) error {
	if !nestID.MatchString(id) {
		return ErrBadArgs
	}
	c := s.settings().Nest
	var res struct {
		Results json.RawMessage `json:"results"`
	}
	err := s.nestCall(ctx, http.MethodPost, s.nestDevicesURL(c)+"/"+strings.TrimPrefix(id, nestPrefix)+":executeCommand",
		map[string]any{"command": "sdm.devices.commands." + command, "params": params}, &res)
	if err == nil && out != nil && len(res.Results) > 0 {
		err = json.Unmarshal(res.Results, out)
	}
	return err
}

// nestDo handles thermostat actions. Cameras and doorbells have no on/off.
func (s *Service) nestDo(ctx context.Context, a Action) error {
	if !nestID.MatchString(a.EntityID) || a.Action != "temperature" || a.Value == nil || *a.Value < 9 || *a.Value > 32 {
		return ErrBadArgs
	}
	c := s.settings().Nest
	var d nestDevice
	if err := s.nestCall(ctx, http.MethodGet, s.nestDevicesURL(c)+"/"+strings.TrimPrefix(a.EntityID, nestPrefix), nil, &d); err != nil {
		return err
	}
	var mode struct {
		Mode string `json:"mode"`
	}
	d.trait("ThermostatMode", &mode)
	switch mode.Mode {
	case "HEAT":
		return s.nestExecute(ctx, a.EntityID, "ThermostatTemperatureSetpoint.SetHeat", map[string]any{"heatCelsius": *a.Value}, nil)
	case "COOL":
		return s.nestExecute(ctx, a.EntityID, "ThermostatTemperatureSetpoint.SetCool", map[string]any{"coolCelsius": *a.Value}, nil)
	default:
		return errors.New("set the thermostat to heating or cooling in the Google Home app first")
	}
}

// NestStream is a running WebRTC or RTSP live view.
type NestStream struct {
	Answer    string    `json:"answer,omitempty"`
	RTSPURL   string    `json:"rtsp_url,omitempty"`
	SessionID string    `json:"session"`
	ExpiresAt time.Time `json:"expires_at"`
}

// NestStartStream starts a live view: offer is the viewer's WebRTC SDP offer.
// If offer is provided, it performs a WebRTC stream exchange (GenerateWebRtcStream).
// If offer is empty or WebRTC is not supported, it falls back to GenerateRtspStream.
func (s *Service) NestStartStream(ctx context.Context, id, offer string) (NestStream, error) {
	if offer != "" {
		if len(offer) > 64<<10 {
			return NestStream{}, ErrBadArgs
		}
		var r struct {
			Answer    string    `json:"answerSdp"`
			SessionID string    `json:"mediaSessionId"`
			ExpiresAt time.Time `json:"expiresAt"`
		}
		err := s.nestExecute(ctx, id, "CameraLiveStream.GenerateWebRtcStream", map[string]any{"offerSdp": offer}, &r)
		if err == nil {
			return NestStream{Answer: r.Answer, SessionID: r.SessionID, ExpiresAt: r.ExpiresAt}, nil
		}
	}

	// Fallback to RTSP
	var r struct {
		StreamURLs struct {
			RTSPURL string `json:"rtspUrl"`
		} `json:"streamUrls"`
		URL       string    `json:"rtspUrl"`
		SessionID string    `json:"streamExtensionToken"`
		ExpiresAt time.Time `json:"expiresAt"`
	}
	err := s.nestExecute(ctx, id, "CameraLiveStream.GenerateRtspStream", nil, &r)
	u := r.URL
	if u == "" {
		u = r.StreamURLs.RTSPURL
	}
	return NestStream{RTSPURL: u, SessionID: r.SessionID, ExpiresAt: r.ExpiresAt}, err
}

// NestExtendStream keeps a live view going for another five minutes.
func (s *Service) NestExtendStream(ctx context.Context, id, session string) (time.Time, error) {
	var r struct {
		ExpiresAt time.Time `json:"expiresAt"`
	}
	err := s.nestExecute(ctx, id, "CameraLiveStream.ExtendWebRtcStream", map[string]any{"mediaSessionId": session}, &r)
	if err != nil {
		err = s.nestExecute(ctx, id, "CameraLiveStream.ExtendRtspStream", map[string]any{"streamExtensionToken": session}, &r)
	}
	return r.ExpiresAt, err
}

// NestStopStream ends a live view.
func (s *Service) NestStopStream(ctx context.Context, id, session string) error {
	err := s.nestExecute(ctx, id, "CameraLiveStream.StopWebRtcStream", map[string]any{"mediaSessionId": session}, nil)
	if err != nil {
		err = s.nestExecute(ctx, id, "CameraLiveStream.StopRtspStream", map[string]any{"streamExtensionToken": session}, nil)
	}
	return err
}

// NestEventImage fetches the snapshot Google keeps for a camera event (not all models offer one).
func (s *Service) NestEventImage(ctx context.Context, id, eventID string) ([]byte, string, error) {
	if !nestEventID.MatchString(eventID) {
		return nil, "", ErrBadArgs
	}
	var r struct {
		URL   string `json:"url"`
		Token string `json:"token"`
	}
	if err := s.nestExecute(ctx, id, "CameraEventImage.GenerateImage", map[string]any{"eventId": eventID}, &r); err != nil {
		return nil, "", err
	}
	u, err := url.Parse(r.URL)
	if err != nil || u.Scheme != "https" {
		return nil, "", errors.New("unexpected image address from Google")
	}
	q := u.Query()
	q.Set("width", "640")
	u.RawQuery = q.Encode()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u.String(), nil)
	if err != nil {
		return nil, "", err
	}
	req.Header.Set("Authorization", "Basic "+r.Token)
	res, err := s.client.Do(req)
	if err != nil {
		return nil, "", err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return nil, "", fmt.Errorf("Google answered %s for the event image", res.Status)
	}
	data, err := io.ReadAll(io.LimitReader(res.Body, 8<<20))
	return data, res.Header.Get("Content-Type"), err
}

// RunNestEvents pulls Nest events from the owner's Pub/Sub subscription until ctx ends, records them
// and calls onEvent for each doorbell press, person, motion or sound.
func (s *Service) RunNestEvents(ctx context.Context, onEvent func(HomeEvent)) {
	backoff := 2 * time.Second
	for ctx.Err() == nil {
		c := s.settings().Nest
		if c.Subscription == "" || c.RefreshToken == "" {
			s.setPull(false, "")
			sleep(ctx, 5*time.Second)
			continue
		}
		pullCtx, cancel := context.WithTimeout(ctx, 45*time.Second)
		var out struct {
			Messages []struct {
				AckID   string `json:"ackId"`
				Message struct {
					Data string `json:"data"`
				} `json:"message"`
			} `json:"receivedMessages"`
		}
		err := s.nestCall(pullCtx, http.MethodPost, PubSubAPIURL+"/"+c.Subscription+":pull", map[string]any{
			"maxMessages":       20,
			"returnImmediately": true,
		}, &out)
		cancel()
		if err != nil {
			if ctx.Err() != nil {
				return
			}
			s.setPull(false, err.Error())
			sleep(ctx, backoff)
			backoff = min(backoff*2, 2*time.Minute)
			continue
		}
		backoff = 2 * time.Second
		s.setPull(true, "")
		var acks []string
		for _, m := range out.Messages {
			acks = append(acks, m.AckID)
			raw, err := base64.StdEncoding.DecodeString(m.Message.Data)
			if err != nil {
				continue
			}
			for _, e := range s.parseNestEvent(raw) {
				s.recordEvent(e)
				if onEvent != nil {
					onEvent(e)
				}
			}
		}
		if len(acks) > 0 {
			ackCtx, cancel := context.WithTimeout(ctx, 15*time.Second)
			_ = s.nestCall(ackCtx, http.MethodPost, PubSubAPIURL+"/"+c.Subscription+":acknowledge", map[string]any{"ackIds": acks}, nil)
			cancel()
		} else {
			sleep(ctx, time.Second)
		}
	}
}

var nestEventKinds = map[string]string{
	"sdm.devices.events.DoorbellChime.Chime": "chime",
	"sdm.devices.events.CameraPerson.Person": "person",
	"sdm.devices.events.CameraMotion.Motion": "motion",
	"sdm.devices.events.CameraSound.Sound":   "sound",
}

func (s *Service) parseNestEvent(raw []byte) []HomeEvent {
	var msg struct {
		Timestamp      time.Time `json:"timestamp"`
		ResourceUpdate struct {
			Name   string `json:"name"`
			Events map[string]struct {
				EventID string `json:"eventId"`
			} `json:"events"`
		} `json:"resourceUpdate"`
	}
	if json.Unmarshal(raw, &msg) != nil || msg.ResourceUpdate.Name == "" {
		return nil
	}
	id := nestPrefix + msg.ResourceUpdate.Name[strings.LastIndex(msg.ResourceUpdate.Name, "/")+1:]
	if !nestID.MatchString(id) {
		return nil
	}
	if msg.Timestamp.IsZero() {
		msg.Timestamp = time.Now()
	}
	s.mu.Lock()
	name := s.nestNames[id]
	s.mu.Unlock()
	var out []HomeEvent
	for key, ev := range msg.ResourceUpdate.Events {
		if kind, ok := nestEventKinds[key]; ok {
			e := HomeEvent{Device: id, DeviceName: name, Kind: kind, Time: msg.Timestamp}
			if nestEventID.MatchString(ev.EventID) {
				e.EventID = ev.EventID
			}
			out = append(out, e)
		}
	}
	return out
}

func (s *Service) recordEvent(e HomeEvent) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.events = append(s.events, e)
	if len(s.events) > 30 {
		s.events = s.events[len(s.events)-30:]
	}
	for ch := range s.subs {
		select {
		case ch <- e:
		default: // a slow listener misses events rather than holding everyone up
		}
	}
}

// SubscribeEvents delivers new home events until the returned function is called.
func (s *Service) SubscribeEvents() (<-chan HomeEvent, func()) {
	ch := make(chan HomeEvent, 16)
	s.mu.Lock()
	if s.subs == nil {
		s.subs = map[chan HomeEvent]struct{}{}
	}
	s.subs[ch] = struct{}{}
	s.mu.Unlock()
	return ch, func() {
		s.mu.Lock()
		delete(s.subs, ch)
		s.mu.Unlock()
	}
}

func (s *Service) setPull(ok bool, errText string) {
	s.mu.Lock()
	s.nestPullOK, s.nestPullErr = ok, errText
	s.mu.Unlock()
}

func sleep(ctx context.Context, d time.Duration) {
	select {
	case <-ctx.Done():
	case <-time.After(d):
	}
}
