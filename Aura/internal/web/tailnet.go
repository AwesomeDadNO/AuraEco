package web

import (
	"context"
	"fmt"
	"log"
	"net/http"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/core"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/liveguard"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/network"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/remote"
)

// Built-in Tailscale for Aura devices: a paired device asks AuraCore for a way into the tailnet and gets
// AuraCore's tailnet address plus its own single-use key, minted with the admin's Tailscale OAuth client.
// The device's built-in Tailscale (tsnet) then reaches AuraCore from anywhere without the Tailscale app.

type tailnetState struct {
	mu    sync.Mutex
	keys  map[string]*network.DeviceKeys
	sig   string
	asked map[string]time.Time // device ID → last key, to stop a device from minting keys in a loop
	api   string               // Tailscale API base; tests point it at a fake
}

func deviceTag(cfg config.Tailscale) string {
	if t := strings.TrimSpace(cfg.DeviceTag); slices.Contains(config.ManagedTailnetDeviceTags(), t) {
		return t
	}
	return "tag:desktop"
}

func pairedDeviceTag(dev config.Device) (string, error) {
	tag, ok := config.TailnetDeviceTag(dev)
	if !ok {
		return "", fmt.Errorf("unsupported paired device type")
	}
	return tag, nil
}

// deviceKeys returns the minter for the current settings, keeping its cached OAuth token while they stay the same.
func (s *Server) deviceKeys(cfg config.Tailscale, tags ...string) *network.DeviceKeys {
	s.tailnet.mu.Lock()
	defer s.tailnet.mu.Unlock()
	sig := cfg.OAuthClientID + "\x00" + cfg.OAuthClientSecret + "\x00" + deviceTag(cfg)
	if s.tailnet.keys == nil || s.tailnet.sig != sig {
		s.tailnet.keys = map[string]*network.DeviceKeys{}
		s.tailnet.sig = sig
	}
	tag := deviceTag(cfg)
	if len(tags) == 1 {
		tag = tags[0]
	}
	if s.tailnet.keys[tag] == nil {
		s.tailnet.keys[tag] = &network.DeviceKeys{ClientID: cfg.OAuthClientID, ClientSecret: cfg.OAuthClientSecret, Tag: tag, ManagedTags: config.ManagedTailnetDeviceTags(), API: s.tailnet.api}
	}
	return s.tailnet.keys[tag]
}

var hostChars = regexp.MustCompile(`[^a-z0-9-]+`)

// tailnetHost is the machine name a device gets on the tailnet: its name plus a piece of its Aura ID, so the
// dashboard can tell which tailnet machine belongs to which paired device.
func tailnetHost(dev config.Device) string {
	name := strings.Trim(hostChars.ReplaceAllString(strings.ToLower(dev.Name), "-"), "-")
	if len(name) > 40 {
		name = strings.Trim(name[:40], "-")
	}
	if name == "" {
		name = "aurabox"
	}
	id := strings.ToLower(regexp.MustCompile(`[^A-Za-z0-9]`).ReplaceAllString(dev.ID, ""))
	if len(id) > 6 {
		id = id[:6]
	}
	return name + "-" + id
}

// nodesOf are the tailnet machines that belong to a paired device (Tailscale adds "-1", "-2" … on name clashes).
func nodesOf(dev config.Device, nodes []network.TailnetDevice) []network.TailnetDevice {
	var out []network.TailnetDevice
	if dev.TailnetHost == "" {
		return out
	}
	for _, n := range nodes {
		short := strings.SplitN(n.Name, ".", 2)[0]
		for _, h := range []string{n.Hostname, short} {
			if h == dev.TailnetHost || regexp.MustCompile(`^`+regexp.QuoteMeta(dev.TailnetHost)+`-[0-9]+$`).MatchString(h) {
				out = append(out, n)
				break
			}
		}
	}
	return out
}

// POST /api/v1/tailnet/join (paired device): AuraCore's tailnet address and a fresh device key.
func (s *Server) tailnetJoin(w http.ResponseWriter, r *http.Request) {
	dev, ok := s.store.Get().Devices[deviceFrom(r).ID]
	if !ok {
		writeErr(w, http.StatusUnauthorized, "Unknown device.")
		return
	}
	if dev.TailnetBlocked {
		writeErr(w, http.StatusForbidden, "The AuraCore administrator has blocked Tailscale for this device.")
		return
	}
	if dev.TailnetOwner != "" {
		writeErr(w, http.StatusConflict, "This app uses the paired device's shared Tailscale node.")
		return
	}
	cfg := s.store.Get().Tailscale
	address := ""
	if s.TailscaleNode != nil {
		address = s.TailscaleNode.Address()
	}
	if address == "" {
		writeErr(w, http.StatusConflict, "AuraCore is not on Tailscale.")
		return
	}
	if cfg.OAuthClientID == "" || cfg.OAuthClientSecret == "" {
		writeErr(w, http.StatusConflict, "Built-in Tailscale for devices is not set up in AuraCore.")
		return
	}
	s.tailnet.mu.Lock()
	if s.tailnet.asked == nil {
		s.tailnet.asked = map[string]time.Time{}
	}
	if last, ok := s.tailnet.asked[dev.ID]; ok && time.Since(last) < 2*time.Minute {
		wait := 2*time.Minute - time.Since(last)
		w.Header().Set("Retry-After", strconv.Itoa(int(wait.Seconds())+1))
		s.tailnet.mu.Unlock()
		writeErr(w, http.StatusTooManyRequests, "Try again in a couple of minutes.")
		return
	}
	reserved := time.Now()
	s.tailnet.asked[dev.ID] = reserved
	s.tailnet.mu.Unlock()

	host := tailnetHost(dev)
	if dev.TailnetHost != host {
		if _, err := s.store.Update(func(c *config.Config) error {
			if d, ok := c.Devices[dev.ID]; ok {
				d.TailnetHost = host
				c.Devices[dev.ID] = d
			}
			return nil
		}); err != nil {
			writeErr(w, http.StatusInternalServerError, err.Error())
			return
		}
	}
	tag, err := pairedDeviceTag(dev)
	if err != nil {
		writeErr(w, http.StatusForbidden, "Unsupported paired device type.")
		return
	}
	key, err := s.deviceKeys(cfg, tag).Mint(r.Context(), "Aura "+dev.Name)
	if err != nil {
		s.tailnet.failedAttempt(dev.ID, reserved)
		log.Printf("Tailscale device enrollment failed: %v", err)
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"address": address, "auth_key": key, "tag": tag, "hostname": host})
}

// GET /api/v1/admin/tailnet/devices: the Aura machines on the tailnet, matched to paired devices.
func (s *Server) adminTailnetDevices(w http.ResponseWriter, r *http.Request) {
	cfg := s.store.Get()
	if cfg.Tailscale.OAuthClientID == "" || cfg.Tailscale.OAuthClientSecret == "" {
		writeJSON(w, http.StatusOK, map[string]any{"configured": false, "nodes": []any{}})
		return
	}
	nodes, err := s.deviceKeys(cfg.Tailscale).Devices(r.Context())
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"configured": true, "error": err.Error(), "nodes": []any{}})
		return
	}
	owner := map[string]config.Device{}
	for _, d := range cfg.Devices {
		for _, n := range nodesOf(d, nodes) {
			owner[n.ID] = d
		}
	}
	out := make([]map[string]any, 0, len(nodes))
	for _, n := range nodes {
		if _, paired := owner[n.ID]; !paired {
			continue
		}
		row := map[string]any{"id": n.ID, "name": n.Name, "hostname": n.Hostname, "os": n.OS,
			"addresses": n.Addresses, "last_seen": n.LastSeen, "online": n.Online, "tags": n.Tags}
		if d, ok := owner[n.ID]; ok {
			row["device_id"], row["device_name"], row["blocked"] = d.ID, d.Name, d.TailnetBlocked
			row["device_type"], row["platform"] = d.Type, d.Platform
			row["tailnet_tag"], _ = config.TailnetDeviceTag(d)
		}
		out = append(out, row)
	}
	writeJSON(w, http.StatusOK, map[string]any{"configured": true, "nodes": out})
}

func observedTailnetType(tags []string) (tag, deviceType string) {
	for _, candidate := range []struct{ tag, kind string }{
		{"tag:desktop", "DESKTOP"}, {"tag:mobile", "PHONE"}, {"tag:tablet", "TABLET"},
	} {
		for _, actual := range tags {
			if actual == candidate.tag {
				return candidate.tag, candidate.kind
			}
		}
	}
	return "", ""
}

// DELETE /api/v1/admin/tailnet/devices/{id}: removes one Aura machine from the tailnet (it can rejoin through
// AuraCore unless its device is blocked).
func (s *Server) adminTailnetDelete(w http.ResponseWriter, r *http.Request) {
	cfg := s.store.Get()
	keys := s.deviceKeys(cfg.Tailscale)
	nodes, err := keys.Devices(r.Context())
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	id := r.PathValue("id")
	allowed := false
	for _, device := range cfg.Devices {
		for _, n := range nodesOf(device, nodes) {
			allowed = allowed || n.ID == id
		}
	}
	if !allowed {
		writeErr(w, http.StatusBadGateway, "Not an Aura device on the tailnet.")
		return
	}
	if err := keys.Delete(r.Context(), id); err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// removeFromTailnet takes a paired device's machines off the tailnet. Returns how many, and any error.
func (s *Server) removeFromTailnet(ctx context.Context, dev config.Device) (int, error) {
	cfg := s.store.Get().Tailscale
	if cfg.OAuthClientID == "" || cfg.OAuthClientSecret == "" || dev.TailnetHost == "" {
		return 0, nil
	}
	keys := s.deviceKeys(cfg)
	nodes, err := keys.Devices(ctx)
	if err != nil {
		return 0, err
	}
	removed := 0
	for _, n := range nodesOf(dev, nodes) {
		if err := keys.Delete(ctx, n.ID); err != nil {
			return removed, err
		}
		removed++
	}
	return removed, nil
}

// POST /api/v1/admin/devices/{id}/tailnet {"blocked": bool}: blocking also removes the device from the tailnet
// at once; allowing lets it ask AuraCore for a new key.
func (s *Server) adminDeviceTailnet(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Blocked bool `json:"blocked"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	id := r.PathValue("id")
	var dev config.Device
	if _, err := s.store.Update(func(c *config.Config) error {
		d, ok := c.Devices[id]
		if !ok {
			return errNoDevice
		}
		d.TailnetBlocked = in.Blocked
		c.Devices[id] = d
		dev = d
		return nil
	}); err != nil {
		writeErr(w, map[bool]int{true: http.StatusNotFound, false: http.StatusInternalServerError}[err == errNoDevice], err.Error())
		return
	}
	out := map[string]any{"ok": true, "blocked": in.Blocked}
	if in.Blocked {
		n, err := s.removeFromTailnet(r.Context(), dev)
		out["removed"] = n
		if err != nil {
			out["warning"] = err.Error()
		}
	}
	writeJSON(w, http.StatusOK, out)
}

// DELETE /api/v1/admin/devices/{id}: unpairs a device (its token stops working at once) and takes it off the tailnet.
func (s *Server) removePairedDevice(id, tokenHash string) (config.Device, error) {
	var device config.Device
	_, err := s.store.Update(func(c *config.Config) error {
		current, ok := c.Devices[id]
		if !ok || tokenHash != "" && current.TokenHash != tokenHash {
			return errNoDevice
		}
		device = current
		delete(c.Devices, id)
		return nil
	})
	if err == nil {
		s.emit(core.Event{Source: "core", Kind: "link.removed", Subject: device.ID, Data: map[string]any{"name": device.Name, "type": device.Type}})
	}
	return device, err
}

func (s *Server) deviceUnpair(w http.ResponseWriter, r *http.Request) {
	current := deviceFrom(r)
	device, err := s.removePairedDevice(current.ID, current.TokenHash)
	if err != nil {
		writeErr(w, http.StatusConflict, "The pairing changed before it could be removed.")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 3*time.Second)
	_, tailnetErr := s.removeFromTailnet(ctx, device)
	cancel()
	if tailnetErr != nil {
		log.Printf("Device unpair: could not remove tailnet membership: %v", tailnetErr)
	}
	w.Header().Set("Connection", "close")
	w.WriteHeader(http.StatusNoContent)
	if s.GuardDeviceHTTPS != nil {
		// Deliver the terminal response before revocation closes this TLS stream.
		_ = http.NewResponseController(w).Flush()
		if err := s.GuardDeviceHTTPS.RevokeDevice(device.ID); err != nil {
			log.Printf("Device unpair: could not persist AuraGuard revocation: %v", err)
		}
	}
}

func (s *Server) adminDeviceRemove(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	dev, err := s.removePairedDevice(id, "")
	if err != nil {
		writeErr(w, map[bool]int{true: http.StatusNotFound, false: http.StatusInternalServerError}[err == errNoDevice], err.Error())
		return
	}

	out := map[string]any{"ok": true}
	if s.GuardDeviceHTTPS != nil {
		if err := s.GuardDeviceHTTPS.RevokeDevice(id); err != nil {
			out["auraguard_warning"] = "Device access was removed, but the certificate revocation could not be saved."
		}
	}
	n, err := s.removeFromTailnet(r.Context(), dev)
	out["removed"] = n
	if err != nil {
		out["warning"] = err.Error()
	}
	writeJSON(w, http.StatusOK, out)
}

var errNoDevice = errorString("No such device.")

type errorString string

func (e errorString) Error() string { return string(e) }

// POST /api/v1/admin/tailscale/oauth/test (admin): checks the OAuth client without creating anything.
func (s *Server) tailnetOAuthTest(w http.ResponseWriter, r *http.Request) {
	cfg := s.store.Get().Tailscale
	if cfg.OAuthClientID == "" || cfg.OAuthClientSecret == "" {
		writeErr(w, http.StatusBadRequest, "Enter the OAuth client ID and secret first.")
		return
	}
	if err := s.deviceKeys(cfg).Check(r.Context()); err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "detail": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "detail": "OAuth client accepted."})
}

// GET /api/v1/link/devices (paired device): the household's other paired devices and, where they are on the
// built-in tailnet, their tailnet addresses. Apps use it to reach each other away from home: AuraPlay and the
// remote go to <address>:47131 over Tailscale when the local network has no route.
func (s *Server) linkDevices(w http.ResponseWriter, r *http.Request) {
	me := deviceFrom(r)
	if liveguard.DeviceOnly(r.Context()) {
		if !me.CanRemote {
			writeErr(w, http.StatusForbidden, "Remote access is disabled for this device.")
			return
		}
		rows := make([]map[string]any, 0)
		for _, target := range s.store.Get().Devices {
			if target.ID == me.ID || s.remoteHub == nil || !s.remoteHub.GuardedOnline(target.ID) {
				continue
			}
			if !s.guardedRemoteCommandAllowed(me, remote.RemoteCommand{Type: remote.TypeRemoteCommand, TargetDeviceID: target.ID, Action: "PAUSE"}) {
				continue
			}
			tag, _ := config.TailnetDeviceTag(target)
			rows = append(rows, map[string]any{"id": target.ID, "name": target.Name, "type": target.Type, "platform": target.Platform, "tailnet_tag": tag, "online": true, "addresses": []string{}})
		}
		writeJSON(w, http.StatusOK, map[string]any{"devices": rows})
		return
	}

	cfg := s.store.Get()
	var nodes []network.TailnetDevice
	tailnet := cfg.Tailscale.OAuthClientID != "" && cfg.Tailscale.OAuthClientSecret != ""
	if tailnet {
		ctx, cancel := context.WithTimeout(r.Context(), 6*time.Second)
		nodes, _ = s.deviceKeys(cfg.Tailscale).Devices(ctx)
		cancel()
	}
	out := make([]map[string]any, 0, len(cfg.Devices))
	for _, d := range cfg.Devices {
		if d.ID == me.ID {
			continue
		}
		tag, _ := config.TailnetDeviceTag(d)
		row := map[string]any{"id": d.ID, "name": d.Name, "type": d.Type, "platform": d.Platform, "tailnet_tag": tag, "online": false, "addresses": []string{}}
		if !d.TailnetBlocked {
			var addrs []string
			for _, n := range nodesOf(d, nodes) {
				addrs = append(addrs, n.Addresses...)
				if n.Online {
					row["online"] = true
				}
			}
			if addrs != nil {
				row["addresses"] = addrs
			}
		}
		out = append(out, row)
	}
	writeJSON(w, http.StatusOK, map[string]any{"tailnet": tailnet, "port": 47131, "devices": out})
}

// Failed provisioning keeps a short anti-spam delay, not the successful-key cooldown.
func (s *tailnetState) failedAttempt(id string, reserved time.Time) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.asked[id].Equal(reserved) {
		s.asked[id] = time.Now().Add(-115 * time.Second)
	}
}
