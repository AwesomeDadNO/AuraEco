// Package remote implements AuraRemote (ARC) bidirectional session state and control hub.
package remote

import (
	"encoding/json"
	"errors"
	"fmt"
	"sync"
	"time"
)

// Message types in AuraRemote protocol
const (
	TypeSessionState        = "SESSION_STATE"
	TypeRemoteCommand       = "REMOTE_COMMAND"
	TypeRequestContextView  = "REQUEST_CONTEXT_VIEW"
	TypeContextViewResponse = "CONTEXT_VIEW_RESPONSE"
)

// SessionState is published continuously by playback devices (TV/AuraBox).
type SessionState struct {
	ProfileID     string      `json:"profile_id,omitempty"`
	DeviceID      string      `json:"device_id"`
	DeviceName    string      `json:"device_name"`
	MediaID       string      `json:"media_id,omitempty"`
	Title         string      `json:"title,omitempty"`
	SeriesID      string      `json:"series_id,omitempty"`
	Season        int         `json:"season,omitempty"`
	Episode       int         `json:"episode,omitempty"`
	PositionMS    int64       `json:"position_ms"`
	DurationMS    int64       `json:"duration_ms"`
	IsPlaying     bool        `json:"is_playing"`
	AudioTrack    string      `json:"audio_track,omitempty"`
	SubtitleTrack string      `json:"subtitle_track,omitempty"`
	SmartQueue    []QueueItem `json:"smart_queue,omitempty"`
	HLCTimestamp  int64       `json:"hlc_timestamp"`
}

type QueueItem struct {
	ID       string `json:"id"`
	Title    string `json:"title"`
	Subtitle string `json:"subtitle,omitempty"`
}

// RemoteCommand is sent by controller devices (Phone/AuraAmp).
type RemoteCommand struct {
	Type           string         `json:"type"`
	TargetDeviceID string         `json:"target_device_id"`
	SenderDeviceID string         `json:"sender_device_id"`
	Action         string         `json:"action"` // PLAY_TARGET, PAUSE, RESUME, SEEK, PLAY_NEXT_EPISODE, CHANGE_TRACK, HANDOFF
	Payload        map[string]any `json:"payload,omitempty"`
}

// Client represents a connected remote device session.
type Client interface {
	Send(msg []byte) error
	ID() string
}

// Hub coordinates session states and remote control routing.
type Hub struct {
	mu       sync.RWMutex
	clients  map[string]Client        // deviceID -> Client
	states   map[string]*SessionState // deviceID -> latest SessionState
	channels map[string]chan []byte   // deviceID -> channel for SSE/WS
	guarded  map[string]chan []byte
	listener func(SessionState)
}

func NewHub() *Hub {
	return &Hub{
		clients:  map[string]Client{},
		states:   map[string]*SessionState{},
		channels: map[string]chan []byte{},
		guarded:  map[string]chan []byte{},
	}
}

func (h *Hub) Register(c Client) {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.clients[c.ID()] = c
	if _, ok := h.channels[c.ID()]; !ok {
		h.channels[c.ID()] = make(chan []byte, 64)
	}
}

func (h *Hub) Unregister(deviceID string) {
	h.mu.Lock()
	defer h.mu.Unlock()
	delete(h.clients, deviceID)
	if ch, ok := h.channels[deviceID]; ok {
		close(ch)
		delete(h.channels, deviceID)
	}
}

// PublishState updates the active session state for a device and broadcasts to remotes.
func (h *Hub) PublishState(state SessionState) error        { return h.publishState(state, false) }
func (h *Hub) PublishGuardedState(state SessionState) error { return h.publishState(state, true) }
func (h *Hub) publishState(state SessionState, guarded bool) error {
	if state.DeviceID == "" {
		return errors.New("remote: missing device_id in session state")
	}
	if state.HLCTimestamp <= 0 {
		state.HLCTimestamp = time.Now().UnixMilli()
	}

	h.mu.Lock()
	h.states[state.DeviceID] = &state
	payload, err := json.Marshal(map[string]any{
		"type":  TypeSessionState,
		"state": state,
	})
	listener := h.listener
	h.mu.Unlock()

	if err != nil {
		return err
	}

	if guarded {
		h.mu.RLock()
		for _, ch := range h.guarded {
			select {
			case ch <- payload:
			default:
			}
		}
		h.mu.RUnlock()
	} else {
		h.Broadcast(payload)
	}
	if listener != nil {
		listener(state)
	}
	return nil
}

// OnState sets a function called after every published session state (for example
// AuraCore's cinema mode). It runs on the publishing goroutine and must not block.
func (h *Hub) OnState(fn func(SessionState)) {
	h.mu.Lock()
	h.listener = fn
	h.mu.Unlock()
}

// SendCommand routes a remote command to the target device.
func (h *Hub) SendCommand(cmd RemoteCommand) error {
	if cmd.TargetDeviceID == "" {
		return errors.New("remote: missing target_device_id")
	}

	payload, err := json.Marshal(cmd)
	if err != nil {
		return err
	}

	h.mu.RLock()
	ch, ok := h.channels[cmd.TargetDeviceID]
	client, cOk := h.clients[cmd.TargetDeviceID]
	h.mu.RUnlock()

	if cOk && client != nil {
		return client.Send(payload)
	}

	if ok && ch != nil {
		select {
		case ch <- payload:
			return nil
		default:
			return fmt.Errorf("remote: queue full for device %s", cmd.TargetDeviceID)
		}
	}

	return fmt.Errorf("remote: target device %s is offline", cmd.TargetDeviceID)
}

// GetState returns the current playback state of a device.
func (h *Hub) GetState(deviceID string) (*SessionState, bool) {
	h.mu.RLock()
	defer h.mu.RUnlock()
	st, ok := h.states[deviceID]
	if !ok {
		return nil, false
	}
	cp := *st
	return &cp, true
}

// Broadcast sends payload to all registered remote channels.
func (h *Hub) Broadcast(payload []byte) {
	h.mu.RLock()
	defer h.mu.RUnlock()
	for _, ch := range h.channels {
		select {
		case ch <- payload:
		default:
		}
	}
}

// Subscribe returns a channel for real-time remote event streaming.
func (h *Hub) Subscribe(deviceID string) chan []byte {
	h.mu.Lock()
	defer h.mu.Unlock()
	ch, ok := h.channels[deviceID]
	if !ok {
		ch = make(chan []byte, 64)
		h.channels[deviceID] = ch
	}
	return ch
}

// SubscribeGuarded gives authenticated subscribers a queue separate from
// connections that use the legacy transport.
func (h *Hub) SubscribeGuarded(id string) (<-chan []byte, func()) {
	h.mu.Lock()
	if previous := h.guarded[id]; previous != nil {
		close(previous)
	}
	ch := make(chan []byte, 64)
	h.guarded[id] = ch
	h.mu.Unlock()
	return ch, func() {
		h.mu.Lock()
		defer h.mu.Unlock()
		if h.guarded[id] == ch {
			delete(h.guarded, id)
			close(ch)
		}
	}
}

func (h *Hub) SendGuardedCommand(cmd RemoteCommand) error {
	payload, err := json.Marshal(cmd)
	if err != nil {
		return err
	}
	h.mu.RLock()
	defer h.mu.RUnlock()
	ch := h.guarded[cmd.TargetDeviceID]
	if ch == nil {
		return errors.New("remote: target device has no AuraGuard session")
	}
	select {
	case ch <- payload:
		return nil
	default:
		return errors.New("remote: AuraGuard command queue is full")
	}
}

func (h *Hub) GuardedOnline(id string) bool {
	h.mu.RLock()
	defer h.mu.RUnlock()
	return h.guarded[id] != nil
}
