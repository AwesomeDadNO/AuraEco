package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"sync"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auraconnect"
)

const testPlaybackState = "playback.state"
const testPlaybackPause = "playback.pause"

// A playback fixture has one isolated receiver per paired test device.
// It speaks the AuraPlay envelope shape without contacting a real player.
type testPlayback struct {
	mu     sync.Mutex
	paused map[string]bool
}

type testPlaybackSummary struct {
	Playing bool `json:"playing"`
}

func testReceiverID(pin [sha256.Size]byte) string {
	return "guard-test-" + hex.EncodeToString(pin[:])
}

func (p *testPlayback) apply(receiverID string, command auraconnect.Envelope) error {
	if command.TargetID != receiverID || command.Module != "play" ||
		command.Action != "command" || string(command.Payload) != `{"action":"PAUSE"}` {
		return errors.New("unsupported test player command")
	}
	if p.paused == nil {
		p.paused = make(map[string]bool)
	}
	p.paused[receiverID] = true
	return nil
}

func (p *testPlayback) operate(pin [sha256.Size]byte, operation string) ([]byte, error) {
	receiverID := testReceiverID(pin)
	p.mu.Lock()
	defer p.mu.Unlock()
	switch operation {
	case testPlaybackPause:
		if err := p.apply(receiverID, auraconnect.Envelope{
			SenderID: hex.EncodeToString(pin[:]),
			TargetID: receiverID,
			Module:   "play",
			Action:   "command",
			Payload:  json.RawMessage(`{"action":"PAUSE"}`),
		}); err != nil {
			return nil, err
		}
	case testPlaybackState:
	default:
		return nil, errors.New("unsupported test playback operation")
	}
	return json.Marshal(testPlaybackSummary{Playing: !p.paused[receiverID]})
}
