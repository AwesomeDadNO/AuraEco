package remote

import (
	"encoding/json"
	"testing"
)

type dummyClient struct {
	id   string
	sent [][]byte
}

func (d *dummyClient) ID() string { return d.id }
func (d *dummyClient) Send(msg []byte) error {
	d.sent = append(d.sent, msg)
	return nil
}

func TestRemoteHub(t *testing.T) {
	hub := NewHub()

	tvClient := &dummyClient{id: "tv-livingroom"}
	hub.Register(tvClient)

	state := SessionState{
		DeviceID:   "tv-livingroom",
		DeviceName: "Living Room TV",
		MediaID:    "tmdb:movie:550",
		Title:      "Fight Club",
		PositionMS: 45000,
		DurationMS: 8340000,
		IsPlaying:  true,
	}

	if err := hub.PublishState(state); err != nil {
		t.Fatalf("PublishState error: %v", err)
	}

	st, ok := hub.GetState("tv-livingroom")
	if !ok || st.Title != "Fight Club" {
		t.Errorf("GetState mismatch: got %+v", st)
	}

	cmd := RemoteCommand{
		Type:           TypeRemoteCommand,
		TargetDeviceID: "tv-livingroom",
		SenderDeviceID: "phone-mobile",
		Action:         "PAUSE",
	}

	if err := hub.SendCommand(cmd); err != nil {
		t.Fatalf("SendCommand error: %v", err)
	}

	if len(tvClient.sent) != 1 {
		t.Fatalf("expected 1 sent message to TV, got %d", len(tvClient.sent))
	}

	var received RemoteCommand
	if err := json.Unmarshal(tvClient.sent[0], &received); err != nil {
		t.Fatalf("unmarshal error: %v", err)
	}

	if received.Action != "PAUSE" || received.SenderDeviceID != "phone-mobile" {
		t.Errorf("command payload mismatch: got %+v", received)
	}
}
