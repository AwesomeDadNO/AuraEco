package web

import (
	"context"
	"errors"
	"net"
	"net/http"
	"sort"
	"strconv"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/link"
)

// APIVersion is bumped when the app-facing /api/link API changes incompatibly.
const APIVersion = 1

// ---- admin page: Aura devices ---------------------------------------------

type deviceView struct {
	ID            string     `json:"id"`
	Name          string     `json:"name"`
	Type          string     `json:"type"`
	CanInvite     bool       `json:"can_invite"`
	CanDownload   bool       `json:"can_download"`
	PairedAt      time.Time  `json:"paired_at"`
	PairedVia     string     `json:"paired_via"`      // "admin" or a device id
	PairedViaName string     `json:"paired_via_name"` // readable form of PairedVia
	LastSeen      *time.Time `json:"last_seen,omitempty"`
	LastIP        string     `json:"last_ip,omitempty"`
	Live          bool       `json:"live"` // has the live update stream open
}

type codeView struct {
	Code        string    `json:"code"`
	ExpiresAt   time.Time `json:"expires_at"`
	ClaimedBy   string    `json:"claimed_by,omitempty"`
	ClaimedName string    `json:"claimed_name,omitempty"`
}

type devicesView struct {
	ServerID   string       `json:"server_id"`
	ServerName string       `json:"server_name"`
	Addresses  []string     `json:"addresses"` // host:port the apps can use
	Code       *codeView    `json:"code"`      // the admin's current pairing code
	Devices    []deviceView `json:"devices"`
}

func (s *Server) devicesView() devicesView {
	cfg := s.store.Get()
	v := devicesView{ServerID: cfg.ServerID, ServerName: cfg.ServerName, Devices: []deviceView{}, Addresses: []string{}}
	for _, ip := range link.LANAddresses() {
		v.Addresses = append(v.Addresses, net.JoinHostPort(ip, strconv.Itoa(s.Port)))
	}
	if c := s.link.CurrentCode(link.AdminCreator); c != nil {
		v.Code = &codeView{Code: c.Code, ExpiresAt: c.ExpiresAt, ClaimedBy: c.ClaimedBy}
		if d, ok := cfg.Devices[c.ClaimedBy]; ok {
			v.Code.ClaimedName = d.Name
		}
	}
	seen := s.link.LastSeen()
	live := s.events.live()
	for _, d := range cfg.Devices {
		dv := deviceView{ID: d.ID, Name: d.Name, Type: d.Type, CanInvite: d.CanInvite, CanDownload: !d.NoDownloads, PairedAt: d.PairedAt, PairedVia: d.PairedVia}
		switch via, ok := cfg.Devices[d.PairedVia]; {
		case d.PairedVia == link.AdminCreator:
			dv.PairedViaName = "Admin-siden"
		case ok:
			dv.PairedViaName = via.Name
		default:
			dv.PairedViaName = "En fjernet enhet"
		}
		dv.Live = live[d.ID]
		if ls, ok := seen[d.ID]; ok {
			t := ls.At
			dv.LastSeen, dv.LastIP = &t, ls.IP
		}
		v.Devices = append(v.Devices, dv)
	}
	sort.Slice(v.Devices, func(i, j int) bool { return v.Devices[i].PairedAt.After(v.Devices[j].PairedAt) })
	return v
}

func (s *Server) listDevices(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.devicesView())
}

func (s *Server) adminNewCode(w http.ResponseWriter, r *http.Request) {
	if _, err := s.link.NewCode(link.AdminCreator); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, s.devicesView())
}

func (s *Server) adminCancelCode(w http.ResponseWriter, r *http.Request) {
	s.link.CancelCode(link.AdminCreator)
	writeJSON(w, http.StatusOK, s.devicesView())
}

func (s *Server) adminSetInvite(w http.ResponseWriter, r *http.Request) {
	var in struct {
		CanInvite bool `json:"can_invite"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if err := s.link.SetCanInvite(r.PathValue("id"), in.CanInvite); err != nil {
		deviceErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, s.devicesView())
}

func (s *Server) adminSetDownloads(w http.ResponseWriter, r *http.Request) {
	var in struct {
		CanDownload bool `json:"can_download"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	id := r.PathValue("id")
	_, err := s.store.Update(func(c *config.Config) error {
		d, ok := c.Devices[id]
		if !ok {
			return link.ErrUnknownCode
		}
		d.NoDownloads = !in.CanDownload
		c.Devices[id] = d
		return nil
	})
	if err != nil {
		deviceErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, s.devicesView())
}

func (s *Server) adminRemoveDevice(w http.ResponseWriter, r *http.Request) {
	if err := s.link.Remove(r.PathValue("id")); err != nil {
		deviceErr(w, err)
		return
	}
	s.events.dropDevice(r.PathValue("id"))
	writeJSON(w, http.StatusOK, s.devicesView())
}

func deviceErr(w http.ResponseWriter, err error) {
	if errors.Is(err, link.ErrUnknownCode) {
		writeErr(w, http.StatusNotFound, "Ukjent enhet.")
		return
	}
	writeErr(w, http.StatusInternalServerError, "Kunne ikke lagre: "+err.Error())
}

// ---- app API: /api/link -------------------------------------------------

type ctxKey struct{}

func bearer(r *http.Request) string {
	h := r.Header.Get("Authorization")
	if len(h) > 7 && strings.EqualFold(h[:7], "Bearer ") {
		return strings.TrimSpace(h[7:])
	}
	return ""
}

func (s *Server) requireDevice(h http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		dev, ok := s.link.Authenticate(bearer(r), clientIP(r))
		if !ok {
			writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "unpaired", "detail": "This device is not paired with AMC. Pair it again with a new code."})
			return
		}
		h(w, r.WithContext(context.WithValue(r.Context(), ctxKey{}, dev)))
	})
}

func deviceFrom(r *http.Request) config.Device { return r.Context().Value(ctxKey{}).(config.Device) }

type serverInfo struct {
	ServerID   string `json:"server_id"`
	ServerName string `json:"server_name"`
	Type       string `json:"type"` // always "SERVER", as in discovery
	API        int    `json:"api"`
	Version    string `json:"version,omitempty"` // AMC build version
}

func (s *Server) info() serverInfo {
	cfg := s.store.Get()
	return serverInfo{ServerID: cfg.ServerID, ServerName: cfg.ServerName, Type: link.DeviceType, API: APIVersion, Version: s.Version}
}

// linkInfo lets an app confirm an address (typed or discovered) is AMC.
func (s *Server) linkInfo(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.info())
}

type linkedDevice struct {
	DeviceID    string `json:"device_id"`
	Name        string `json:"name"`
	Type        string `json:"type"`
	CanInvite   bool   `json:"can_invite"`
	CanDownload bool   `json:"can_download"`
}

func linked(d config.Device) linkedDevice {
	return linkedDevice{DeviceID: d.ID, Name: d.Name, Type: d.Type, CanInvite: d.CanInvite, CanDownload: !d.NoDownloads}
}

func (s *Server) linkClaim(w http.ResponseWriter, r *http.Request) {
	ip := clientIP(r)
	if b, left := s.linkLimiter.Blocked(ip); b {
		w.Header().Set("Retry-After", strconv.Itoa(int(left.Seconds())+1))
		writeJSON(w, http.StatusTooManyRequests, map[string]string{"error": "too_many_attempts", "detail": "Too many wrong codes. Try again later."})
		return
	}
	var req link.ClaimRequest
	if !readJSON(w, r, &req) {
		return
	}
	token, dev, err := s.link.Claim(req, ip)
	switch {
	case errors.Is(err, link.ErrBadDevice):
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "bad_device", "detail": "device_id, name and type (PHONE, TABLET, TV, DESKTOP, AMP) are required."})
		return
	case errors.Is(err, link.ErrBadCode), errors.Is(err, link.ErrTooMany):
		s.linkLimiter.Fail(ip)
		writeJSON(w, http.StatusForbidden, map[string]string{"error": "wrong_code", "detail": "Wrong or expired code."})
		return
	case err != nil:
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	s.linkLimiter.Reset(ip)
	writeJSON(w, http.StatusOK, map[string]any{"token": token, "server": s.info(), "device": linked(dev)})
}

func (s *Server) linkMe(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{"server": s.info(), "device": linked(deviceFrom(r))})
}

// linkInvite gives a paired app (normally the phone) a code it can show,
// or hand to the TV over AuraConnect, to pair another device.
func (s *Server) linkInvite(w http.ResponseWriter, r *http.Request) {
	c, err := s.link.NewCode(deviceFrom(r).ID)
	if errors.Is(err, link.ErrNotAllowed) {
		writeJSON(w, http.StatusForbidden, map[string]string{"error": "not_allowed", "detail": "This device may not invite others. The admin can allow it on the AMC page."})
		return
	}
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"code": c.Code, "expires_at": c.ExpiresAt, "server": s.info()})
}

func (s *Server) linkForget(w http.ResponseWriter, r *http.Request) {
	if err := s.link.Remove(deviceFrom(r).ID); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	s.events.dropDevice(deviceFrom(r).ID)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}
