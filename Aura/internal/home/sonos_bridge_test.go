package home

import (
	"strings"
	"testing"
)

func TestSonosSOAPCommandFormatting(t *testing.T) {
	bridge := NewSonosLanBridge(&Service{})

	// 1. SetAVTransportURI
	uri := "http://192.168.1.50:8989/api/v1/amp/sonos/stream.mp3"
	setUriArgs := bridge.BuildSetAVTransportURIArgs(uri, "Test Song")
	if !strings.Contains(setUriArgs, "<InstanceID>0</InstanceID>") {
		t.Errorf("Missing InstanceID in SetAVTransportURI: %s", setUriArgs)
	}
	if !strings.Contains(setUriArgs, "<CurrentURI>"+uri+"</CurrentURI>") {
		t.Errorf("Missing CurrentURI in SetAVTransportURI: %s", setUriArgs)
	}
	if !strings.Contains(setUriArgs, "Test Song") {
		t.Errorf("Missing title in CurrentURIMetaData: %s", setUriArgs)
	}

	// 2. Play
	playArgs := bridge.BuildPlayArgs("1")
	if playArgs != "<InstanceID>0</InstanceID><Speed>1</Speed>" {
		t.Errorf("Unexpected Play args: %s", playArgs)
	}

	// 3. Pause
	pauseArgs := bridge.BuildPauseArgs()
	if pauseArgs != "<InstanceID>0</InstanceID>" {
		t.Errorf("Unexpected Pause args: %s", pauseArgs)
	}

	// 4. Stop
	stopArgs := bridge.BuildStopArgs()
	if stopArgs != "<InstanceID>0</InstanceID>" {
		t.Errorf("Unexpected Stop args: %s", stopArgs)
	}

	// 5. SetVolume
	volArgs := bridge.BuildSetVolumeArgs(42, "Master")
	if volArgs != "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>42</DesiredVolume>" {
		t.Errorf("Unexpected SetVolume args: %s", volArgs)
	}
	// Clamp test
	volClamped := bridge.BuildSetVolumeArgs(150, "Master")
	if !strings.Contains(volClamped, "<DesiredVolume>100</DesiredVolume>") {
		t.Errorf("SetVolume should clamp to 100: %s", volClamped)
	}

	// 6. SetMute
	muteArgs := bridge.BuildSetMuteArgs(true, "Master")
	if muteArgs != "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredMute>1</DesiredMute>" {
		t.Errorf("Unexpected SetMute args: %s", muteArgs)
	}
	unmuteArgs := bridge.BuildSetMuteArgs(false, "Master")
	if unmuteArgs != "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredMute>0</DesiredMute>" {
		t.Errorf("Unexpected SetMute args: %s", unmuteArgs)
	}
}
