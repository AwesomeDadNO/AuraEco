package energy

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/coder/websocket"
	"github.com/coder/websocket/wsjson"
)

// Tibber through its GraphQL API with the user's personal access token (developer.tibber.com):
// price incl. taxes and fees, the last 24 hours of consumption, and live power from Tibber Pulse.

// TibberAPI is Tibber's GraphQL endpoint; a variable so tests can point it elsewhere.
var TibberAPI = "https://api.tibber.com/v1-beta/gql"

type TibberStatus struct {
	Configured  bool          `json:"configured"`
	Connected   bool          `json:"connected"`
	Home        string        `json:"home,omitempty"`
	PriceNow    *float64      `json:"price_now,omitempty"` // NOK/kWh incl. taxes
	Level       string        `json:"level,omitempty"`     // VERY_CHEAP … VERY_EXPENSIVE
	Consumption []TibberUsage `json:"consumption,omitempty"`
	LiveW       *float64      `json:"live_w,omitempty"` // from Tibber Pulse, when it streams
	LiveAt      *time.Time    `json:"live_at,omitempty"`
	Error       string        `json:"error,omitempty"`
}

type TibberUsage struct {
	From time.Time `json:"from"`
	KWh  float64   `json:"kwh"`
	Cost float64   `json:"cost"`
}

type tibberLive struct {
	cached  *TibberStatus
	at      time.Time
	homeID  string
	wsURL   string
	live    bool
	power   *float64
	powerAt time.Time
}

const tibberQuery = `{ viewer { websocketSubscriptionUrl homes { id appNickname address { address1 }
  features { realTimeConsumptionEnabled }
  currentSubscription { priceInfo { current { total level } } }
  consumption(resolution: HOURLY, last: 24) { nodes { from consumption cost } } } } }`

// tibberStatus reads Tibber at most every five minutes (its API is rate limited); live power is added from the stream.
func (s *Service) tibberStatus(ctx context.Context, c config.EnergyConfig) TibberStatus {
	if c.TibberToken == "" {
		return TibberStatus{}
	}
	s.mu.Lock()
	cached, at := s.tibber.cached, s.tibber.at
	s.mu.Unlock()
	var st TibberStatus
	if cached != nil && s.now().Sub(at) < 5*time.Minute {
		st = *cached
	} else {
		st = s.fetchTibber(ctx, c.TibberToken)
		s.mu.Lock()
		s.tibber.cached, s.tibber.at = &st, s.now()
		s.mu.Unlock()
	}
	s.mu.Lock()
	if s.tibber.power != nil && s.now().Sub(s.tibber.powerAt) < 2*time.Minute {
		p, t := *s.tibber.power, s.tibber.powerAt
		st.LiveW, st.LiveAt = &p, &t
	}
	s.mu.Unlock()
	return st
}

func (s *Service) fetchTibber(ctx context.Context, token string) TibberStatus {
	st := TibberStatus{Configured: true}
	var out struct {
		Data struct {
			Viewer struct {
				WS    string `json:"websocketSubscriptionUrl"`
				Homes []struct {
					ID       string `json:"id"`
					Nickname string `json:"appNickname"`
					Address  struct {
						Address1 string `json:"address1"`
					} `json:"address"`
					Features struct {
						Live bool `json:"realTimeConsumptionEnabled"`
					} `json:"features"`
					Sub *struct {
						PriceInfo struct {
							Current *struct {
								Total float64 `json:"total"`
								Level string  `json:"level"`
							} `json:"current"`
						} `json:"priceInfo"`
					} `json:"currentSubscription"`
					Consumption struct {
						Nodes []struct {
							From        time.Time `json:"from"`
							Consumption *float64  `json:"consumption"`
							Cost        *float64  `json:"cost"`
						} `json:"nodes"`
					} `json:"consumption"`
				} `json:"homes"`
			} `json:"viewer"`
		} `json:"data"`
		Errors []struct {
			Message string `json:"message"`
		} `json:"errors"`
	}
	if err := s.jsonCall(ctx, http.MethodPost, TibberAPI, token, map[string]string{"query": tibberQuery}, &out); err != nil {
		if errors.Is(err, errUnauthorized) {
			st.Error = "Tibber did not accept the access token"
		} else {
			st.Error = "Tibber: " + err.Error()
		}
		return st
	}
	if len(out.Errors) > 0 {
		st.Error = "Tibber: " + out.Errors[0].Message
		return st
	}
	homes := out.Data.Viewer.Homes
	if len(homes) == 0 {
		st.Error = "Tibber: no home on this account"
		return st
	}
	// The first home with an active subscription.
	home := homes[0]
	for _, h := range homes {
		if h.Sub != nil {
			home = h
			break
		}
	}
	st.Connected = true
	st.Home = home.Nickname
	if st.Home == "" {
		st.Home = home.Address.Address1
	}
	if home.Sub != nil && home.Sub.PriceInfo.Current != nil {
		p := home.Sub.PriceInfo.Current.Total
		st.PriceNow, st.Level = &p, home.Sub.PriceInfo.Current.Level
	}
	for _, n := range home.Consumption.Nodes {
		if n.Consumption == nil {
			continue
		}
		u := TibberUsage{From: n.From, KWh: *n.Consumption}
		if n.Cost != nil {
			u.Cost = *n.Cost
		}
		st.Consumption = append(st.Consumption, u)
	}
	s.mu.Lock()
	s.tibber.homeID, s.tibber.wsURL, s.tibber.live = home.ID, out.Data.Viewer.WS, home.Features.Live
	s.mu.Unlock()
	return st
}

// ConnectTibber checks a personal access token and saves it.
func (s *Service) ConnectTibber(ctx context.Context, token string) error {
	st := s.fetchTibber(ctx, token)
	if !st.Connected {
		return errors.New(st.Error)
	}
	s.mu.Lock()
	s.tibber.cached, s.tibber.at = &st, s.now()
	s.mu.Unlock()
	_, err := s.store.Update(func(c *config.Config) error {
		c.Energy.TibberToken = token
		return nil
	})
	return err
}

// RunTibberLive keeps a live-measurement stream open while Tibber is connected and the home has a Pulse.
func (s *Service) RunTibberLive(ctx context.Context) {
	backoff := 10 * time.Second
	for ctx.Err() == nil {
		c := s.store.Get().Energy
		s.mu.Lock()
		home, url, live := s.tibber.homeID, s.tibber.wsURL, s.tibber.live
		s.mu.Unlock()
		if c.TibberToken == "" || home == "" || url == "" || !live {
			select {
			case <-ctx.Done():
				return
			case <-time.After(time.Minute):
			}
			continue
		}
		err := s.tibberStream(ctx, url, c.TibberToken, home)
		if ctx.Err() != nil {
			return
		}
		if err != nil {
			s.logf("Tibber live: %v", err)
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(backoff):
		}
		backoff = min(backoff*2, 5*time.Minute)
	}
}

func (s *Service) tibberStream(ctx context.Context, url, token, home string) error {
	dialCtx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	conn, _, err := websocket.Dial(dialCtx, url, &websocket.DialOptions{
		Subprotocols: []string{"graphql-transport-ws"},
		HTTPHeader:   http.Header{"User-Agent": {"AuraCore/1.0"}},
	})
	if err != nil {
		return err
	}
	defer conn.Close(websocket.StatusNormalClosure, "")
	conn.SetReadLimit(1 << 20)
	if err := wsjson.Write(ctx, conn, map[string]any{"type": "connection_init", "payload": map[string]string{"token": token}}); err != nil {
		return err
	}
	var ack struct {
		Type string `json:"type"`
	}
	if err := wsjson.Read(dialCtx, conn, &ack); err != nil || ack.Type != "connection_ack" {
		return fmt.Errorf("no connection_ack (%v)", err)
	}
	query := fmt.Sprintf(`subscription { liveMeasurement(homeId: %q) { timestamp power } }`, home)
	if err := wsjson.Write(ctx, conn, map[string]any{"id": "1", "type": "subscribe", "payload": map[string]string{"query": query}}); err != nil {
		return err
	}
	for {
		var msg struct {
			Type    string `json:"type"`
			Payload struct {
				Data struct {
					Live struct {
						Power float64 `json:"power"`
					} `json:"liveMeasurement"`
				} `json:"data"`
			} `json:"payload"`
		}
		readCtx, cancelRead := context.WithTimeout(ctx, 2*time.Minute)
		err := wsjson.Read(readCtx, conn, &msg)
		cancelRead()
		if err != nil {
			return err
		}
		switch msg.Type {
		case "next":
			p := msg.Payload.Data.Live.Power
			s.mu.Lock()
			s.tibber.power, s.tibber.powerAt = &p, s.now()
			s.mu.Unlock()
		case "complete", "error":
			return errors.New("the stream ended")
		case "ping":
			_ = wsjson.Write(ctx, conn, map[string]string{"type": "pong"})
		}
	}
}

func (s *Service) resetTibber() {
	s.mu.Lock()
	s.tibber = tibberLive{}
	s.mu.Unlock()
}
