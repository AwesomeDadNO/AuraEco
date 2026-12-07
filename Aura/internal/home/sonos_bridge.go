package home

import (
	"context"
	"fmt"
	"html"
	"math"
)

// SonosLanBridge provides UPnP SOAP command formatting and control for Sonos:
// AVTransport (SetAVTransportURI, Play, Pause, Stop) and RenderingControl (SetVolume, SetMute).
type SonosLanBridge struct {
	srv *Service
}

func NewSonosLanBridge(srv *Service) *SonosLanBridge {
	return &SonosLanBridge{srv: srv}
}

// BuildSetAVTransportURIArgs formats the SOAP arguments for SetAVTransportURI.
func (b *SonosLanBridge) BuildSetAVTransportURIArgs(streamURI, title string) string {
	if title == "" {
		title = "AuraAmp Stream"
	}
	meta := `<DIDL-Lite xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/">` +
		`<item id="1" parentID="0" restricted="1"><dc:title>` + title + `</dc:title><upnp:class>object.item.audioItem.musicTrack</upnp:class></item></DIDL-Lite>`
	return fmt.Sprintf("<InstanceID>0</InstanceID><CurrentURI>%s</CurrentURI><CurrentURIMetaData>%s</CurrentURIMetaData>",
		streamURI, html.EscapeString(meta))
}

// BuildPlayArgs formats the SOAP arguments for Play.
func (b *SonosLanBridge) BuildPlayArgs(speed string) string {
	if speed == "" {
		speed = "1"
	}
	return fmt.Sprintf("<InstanceID>0</InstanceID><Speed>%s</Speed>", speed)
}

// BuildPauseArgs formats the SOAP arguments for Pause.
func (b *SonosLanBridge) BuildPauseArgs() string {
	return "<InstanceID>0</InstanceID>"
}

// BuildStopArgs formats the SOAP arguments for Stop.
func (b *SonosLanBridge) BuildStopArgs() string {
	return "<InstanceID>0</InstanceID>"
}

// BuildSetVolumeArgs formats the SOAP arguments for SetVolume (0-100).
func (b *SonosLanBridge) BuildSetVolumeArgs(volume int, channel string) string {
	if channel == "" {
		channel = "Master"
	}
	clamped := int(math.Max(0, math.Min(100, float64(volume))))
	return fmt.Sprintf("<InstanceID>0</InstanceID><Channel>%s</Channel><DesiredVolume>%d</DesiredVolume>", channel, clamped)
}

// BuildSetMuteArgs formats the SOAP arguments for SetMute.
func (b *SonosLanBridge) BuildSetMuteArgs(mute bool, channel string) string {
	if channel == "" {
		channel = "Master"
	}
	val := "0"
	if mute {
		val = "1"
	}
	return fmt.Sprintf("<InstanceID>0</InstanceID><Channel>%s</Channel><DesiredMute>%s</DesiredMute>", channel, val)
}

// SetAVTransportURI sets the transport URI to the local stream URL on the target Sonos group/coordinator.
func (b *SonosLanBridge) SetAVTransportURI(ctx context.Context, ip, streamURI, title string) error {
	args := b.BuildSetAVTransportURIArgs(streamURI, title)
	_, err := b.srv.sonosSOAP(ctx, ip, "/MediaRenderer/AVTransport/Control", "AVTransport", "SetAVTransportURI", args)
	return err
}

// Play starts playback on the speaker.
func (b *SonosLanBridge) Play(ctx context.Context, ip string) error {
	_, err := b.srv.sonosSOAP(ctx, ip, "/MediaRenderer/AVTransport/Control", "AVTransport", "Play", b.BuildPlayArgs("1"))
	return err
}

// Pause pauses playback on the speaker.
func (b *SonosLanBridge) Pause(ctx context.Context, ip string) error {
	_, err := b.srv.sonosSOAP(ctx, ip, "/MediaRenderer/AVTransport/Control", "AVTransport", "Pause", b.BuildPauseArgs())
	return err
}

// Stop stops playback on the speaker.
func (b *SonosLanBridge) Stop(ctx context.Context, ip string) error {
	_, err := b.srv.sonosSOAP(ctx, ip, "/MediaRenderer/AVTransport/Control", "AVTransport", "Stop", b.BuildStopArgs())
	return err
}

// SetVolume sets the volume (0-100) on the speaker.
func (b *SonosLanBridge) SetVolume(ctx context.Context, ip string, volume int) error {
	_, err := b.srv.sonosSOAP(ctx, ip, "/MediaRenderer/RenderingControl/Control", "RenderingControl", "SetVolume", b.BuildSetVolumeArgs(volume, "Master"))
	return err
}

// SetMute sets mute (true/false) on the speaker.
func (b *SonosLanBridge) SetMute(ctx context.Context, ip string, mute bool) error {
	_, err := b.srv.sonosSOAP(ctx, ip, "/MediaRenderer/RenderingControl/Control", "RenderingControl", "SetMute", b.BuildSetMuteArgs(mute, "Master"))
	return err
}
