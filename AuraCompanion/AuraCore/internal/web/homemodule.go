package web

import (
	"context"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/home"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/core"
)

// homeModule is AuraHome: the smart home (Home Assistant, Matter, Hue, IKEA Dirigera, Zigbee and Z-Wave over
// MQTT, Google Nest, Sonos and Chromecast), scenes, cinema mode and the Matter bridge. Reading and controlling is
// open to the admin page and to paired devices with remote-control rights (AuraBox, AuraAmp); changing the setup
// is admin only.
type homeModule struct{ s *Server }

func (homeModule) ID() string   { return "home" }
func (homeModule) Name() string { return "AuraHome" }

func (m homeModule) Register(h *core.Host) error {
	s := m.s
	h.Handle("GET", "", core.AdminOrRemote, s.getHome)
	h.Handle("POST", "/action", core.AdminOrRemote, s.homeAction)
	h.Handle("GET", "/events", core.AdminOrRemote, s.homeEventStream)

	h.Handle("GET", "/rooms/photo", core.AdminOrRemote, s.getRoomPhoto(h))
	h.Handle("PUT", "/rooms/photo", core.Admin, s.putRoomPhoto(h))
	h.Handle("DELETE", "/rooms/photo", core.Admin, s.deleteRoomPhoto(h))

	h.Handle("PUT", "/config", core.Admin, s.putHomeConfig)
	h.Handle("PUT", "/scenes", core.Admin, s.putScene)
	h.Handle("DELETE", "/scenes/{id}", core.Admin, s.deleteScene)
	h.Handle("POST", "/scenes/capture", core.Admin, s.captureScene)
	h.Handle("GET", "/automations", core.Admin, s.getAutomations)
	h.Handle("PUT", "/automations", core.Admin, s.putAutomation)
	h.Handle("DELETE", "/automations/{id}", core.Admin, s.deleteAutomation)
	h.Handle("POST", "/automations/{id}/run", core.Admin, s.runAutomation)

	h.Handle("POST", "/hue/discover", core.Admin, s.discoverHue)
	h.Handle("POST", "/hue/pair", core.Admin, s.pairHue)
	h.Handle("DELETE", "/hue", core.Admin, s.forgetHue)
	h.Handle("PUT", "/matter", core.Admin, s.putMatter)
	h.Handle("POST", "/matter/commission", core.Admin, s.commissionMatter)
	h.Handle("DELETE", "/matter/{node}", core.Admin, s.removeMatter)
	h.Handle("POST", "/dirigera/start", core.Admin, s.startDirigera)
	h.Handle("POST", "/dirigera/finish", core.Admin, s.finishDirigera)
	h.Handle("DELETE", "/dirigera", core.Admin, s.forgetDirigera)
	h.Handle("PUT", "/mqtt", core.Admin, s.connectMQTT)
	h.Handle("DELETE", "/mqtt", core.Admin, s.forgetMQTT)
	h.Handle("POST", "/media/{which}/scan", core.Admin, s.scanMedia)
	h.Handle("POST", "/media/sonos", core.Admin, s.addSonos)
	h.Handle("DELETE", "/media/{which}", core.Admin, s.forgetMedia)

	// Tuya LAN: Ledvance Smart+ Wi-Fi plugs
	h.Handle("PUT", "/tuya", core.Admin, s.saveTuyaDevice)
	h.Handle("DELETE", "/tuya/{id}", core.Admin, s.deleteTuyaDevice)

	// Google Nest: setup, account linking, live view and event images.
	h.Handle("PUT", "/nest/config", core.Admin, s.putNestConfig)
	h.Handle("GET", "/nest/link", core.Admin, s.nestLink)
	// No login check here: the admin session cookie is SameSite=Strict and is not sent on Google's redirect.
	// The single-use state value, only ever handed to the logged-in admin, ties the callback to that admin.
	h.Handle("GET", "/nest/callback", core.Public, s.nestCallback)
	h.Handle("DELETE", "/nest", core.Admin, s.nestUnlink)
	h.Handle("POST", "/nest/stream", core.AdminOrRemote, s.nestStream)
	h.Handle("GET", "/nest/event-image", core.AdminOrRemote, s.nestEventImage)

	// The Matter bridge: AuraCore's devices shown in Google Home, Apple Home and others.
	h.Handle("GET", "/bridge", core.Admin, s.getBridge)
	h.Handle("PUT", "/bridge", core.Admin, s.putBridge)
	h.Handle("DELETE", "/bridge/fabrics", core.Admin, s.resetBridge)
	return nil
}

// Run keeps the Zigbee/Z-Wave (MQTT) connection and the Nest event feed open, and runs the automations, while
// AuraHome is on.
func (m homeModule) Run(ctx context.Context) {
	home.StartTuyaDiscovery(ctx)
	go m.s.home.RunMQTT(ctx)
	go m.s.runAutomations(ctx)
	m.s.runNestEvents(ctx)
}
