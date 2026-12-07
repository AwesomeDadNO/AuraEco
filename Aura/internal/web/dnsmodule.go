package web

import (
	"context"
	"log"
	"net"
	"net/http"
	"net/netip"
	"slices"
	"strconv"
	"strings"
	"sync"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/core"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/dnsfilter"
)

// dnsModule is AuraGuard's DNS filter (like Pi-hole): AuraCore answers DNS for the home network and blocks ads,
// trackers, malware and phishing for everyone, and adult and gambling sites for children's devices. It is off
// until the owner switches it on, as the router has to be told to use it.
type dnsModule struct{ s *Server }

func (dnsModule) ID() string   { return "dns" }
func (dnsModule) Name() string { return "AuraGuard DNS filter" }

// EnabledByDefault: off; it does nothing until the router hands out AuraCore as DNS.
func (dnsModule) EnabledByDefault() bool { return false }

type dnsState struct {
	mu   sync.Mutex
	host *core.Host
	f    *dnsfilter.Filter
}

func (m dnsModule) Register(h *core.Host) error {
	s := m.s
	dir, err := h.DataDir()
	if err != nil {
		return err
	}
	f := dnsfilter.New(dir)
	var cfg dnsfilter.Config
	if err := h.LoadSettings(&cfg); err != nil {
		log.Printf("DNS filter: settings could not be read: %v", err)
	}
	f.Apply(cfg)
	f.OnNewDevice = func(ip, name string) {
		h.Emit(core.Event{Kind: "guard.new_device", Subject: ip, Data: map[string]any{"ip": ip, "name": name}})
	}
	f.OnListsUpdated = func(domains int, errs []string) {
		data := map[string]any{"domains": domains}
		if len(errs) > 0 {
			data["errors"] = errs
		}
		h.Emit(core.Event{Kind: "guard.dns_lists", Data: data})
	}
	s.dns.mu.Lock()
	s.dns.host, s.dns.f = h, f
	s.dns.mu.Unlock()

	h.Handle("GET", "", core.Admin, s.getDNS)
	h.Handle("PUT", "/settings", core.Admin, s.putDNS)
	h.Handle("PUT", "/devices", core.Admin, s.putDNSDevice)
	h.Handle("POST", "/devices/known", core.Admin, s.knownDNSDevices)
	h.Handle("POST", "/lists/refresh", core.Admin, s.refreshDNSLists)
	h.Handle("GET", "/queries", core.Admin, s.getDNSQueries)
	h.Handle("GET", "/check", core.Admin, s.checkDNS)
	return nil
}

// Run answers DNS while the module is on.
func (m dnsModule) Run(ctx context.Context) {
	if f := m.s.dnsFilter(); f != nil {
		f.Run(ctx)
	}
}

func (s *Server) dnsFilter() *dnsfilter.Filter {
	s.dns.mu.Lock()
	defer s.dns.mu.Unlock()
	return s.dns.f
}

func (s *Server) getDNS(w http.ResponseWriter, r *http.Request) {
	f := s.dnsFilter()
	if f == nil {
		writeErr(w, http.StatusServiceUnavailable, "The DNS filter is not available.")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"settings":          f.Config(),
		"status":            f.Status(),
		"stats":             f.Stats(),
		"devices":           f.Devices(),
		"addresses":         lanAddresses(false),
		"addresses_v6":      lanAddresses(true),
		"default_lists":     dnsfilter.DefaultLists(),
		"default_upstreams": dnsfilter.DefaultUpstreams,
	})
}

// saveDNS checks, stores and applies new settings.
func (s *Server) saveDNS(w http.ResponseWriter, c dnsfilter.Config) bool {
	if err := dnsfilter.Check(c); err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return false
	}
	s.dns.mu.Lock()
	h, f := s.dns.host, s.dns.f
	s.dns.mu.Unlock()
	if err := h.SaveSettings(c); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return false
	}
	f.Apply(c)
	return true
}

func (s *Server) putDNS(w http.ResponseWriter, r *http.Request) {
	var c dnsfilter.Config
	if !readJSON(w, r, &c) {
		return
	}
	c.Block, c.Allow = cleanDomains(c.Block), cleanDomains(c.Allow)
	if s.saveDNS(w, c) {
		s.getDNS(w, r)
	}
}

// cleanDomains trims, lower-cases and de-duplicates a domain list (people paste URLs and blank lines).
func cleanDomains(in []string) []string {
	out := []string{}
	for _, d := range in {
		d = strings.ToLower(strings.TrimSpace(d))
		d = strings.TrimPrefix(strings.TrimPrefix(d, "https://"), "http://")
		if i := strings.IndexAny(d, "/:?#"); i >= 0 {
			d = d[:i]
		}
		d = strings.TrimSuffix(d, ".")
		if d != "" && !slices.Contains(out, d) {
			out = append(out, d)
		}
	}
	return out
}

// putDNSDevice sets one device's name and setting; mode "" puts it back on the default.
func (s *Server) putDNSDevice(w http.ResponseWriter, r *http.Request) {
	var in dnsfilter.Device
	if !readJSON(w, r, &in) {
		return
	}
	a, err := netip.ParseAddr(strings.TrimSpace(in.IP))
	if err != nil {
		writeErr(w, http.StatusBadRequest, "Not an IP address.")
		return
	}
	in.IP, in.Name = a.Unmap().String(), strings.TrimSpace(in.Name)
	c := s.dnsFilter().Config()
	c.Known = addKnown(c.Known, in.IP)
	c.Devices = slices.DeleteFunc(slices.Clone(c.Devices), func(d dnsfilter.Device) bool { return d.IP == in.IP })
	if in.Mode != "" || in.Name != "" {
		if in.Mode == "" {
			in.Mode = c.DefaultMode
		}
		c.Devices = append(c.Devices, in)
	}
	if s.saveDNS(w, c) {
		s.getDNS(w, r)
	}
}

// knownDNSDevices marks devices as looked at: {"ips": [...]}, or every device seen so far with {"all": true}.
func (s *Server) knownDNSDevices(w http.ResponseWriter, r *http.Request) {
	var in struct {
		IPs []string `json:"ips"`
		All bool     `json:"all"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	f := s.dnsFilter()
	if in.All {
		for _, d := range f.Devices() {
			in.IPs = append(in.IPs, d.IP)
		}
	}
	c := f.Config()
	for _, ip := range in.IPs {
		a, err := netip.ParseAddr(strings.TrimSpace(ip))
		if err != nil {
			writeErr(w, http.StatusBadRequest, "Not an IP address.")
			return
		}
		c.Known = addKnown(c.Known, a.Unmap().String())
	}
	if s.saveDNS(w, c) {
		s.getDNS(w, r)
	}
}

// addKnown adds ip to the known list once, keeping it at most 2000 long (the oldest go first).
func addKnown(list []string, ip string) []string {
	if slices.Contains(list, ip) {
		return list
	}
	list = append(slices.Clone(list), ip)
	if len(list) > 2000 {
		list = list[len(list)-2000:]
	}
	return list
}

func (s *Server) refreshDNSLists(w http.ResponseWriter, r *http.Request) {
	s.dnsFilter().RefreshLists()
	writeJSON(w, http.StatusAccepted, map[string]any{"ok": true})
}

func (s *Server) getDNSQueries(w http.ResponseWriter, r *http.Request) {
	n, _ := strconv.Atoi(r.URL.Query().Get("n"))
	if n <= 0 || n > 1000 {
		n = 200
	}
	f := s.dnsFilter()
	list := f.Recent(r.URL.Query().Get("client"), r.URL.Query().Get("blocked") == "1", n)
	writeJSON(w, http.StatusOK, map[string]any{"queries": list, "hidden": f.Config().HideQueries})
}

func (s *Server) checkDNS(w http.ResponseWriter, r *http.Request) {
	name := cleanDomains([]string{r.URL.Query().Get("name")})
	if len(name) == 0 || dnsfilter.NormalizeName(name[0]) == "" {
		writeErr(w, http.StatusBadRequest, "Not a domain name.")
		return
	}
	mode := r.URL.Query().Get("mode")
	if mode == "" {
		mode = s.dnsFilter().Config().DefaultMode
	}
	writeJSON(w, http.StatusOK, s.dnsFilter().Check(name[0], mode))
}

// lanAddresses are this machine's addresses on the home network: what the router should hand out as DNS
// (IPv4, or the IPv6 local addresses with v6).
func lanAddresses(v6 bool) []string {
	var out []string
	ifs, err := net.Interfaces()
	if err != nil {
		return out
	}
	for _, i := range ifs {
		if i.Flags&net.FlagUp == 0 || i.Flags&net.FlagLoopback != 0 {
			continue
		}
		addrs, _ := i.Addrs()
		for _, a := range addrs {
			p, err := netip.ParsePrefix(a.String())
			if err != nil {
				continue
			}
			ip := p.Addr()
			if ip.IsPrivate() && (ip.Is4() && !v6 || ip.Is6() && v6) {
				out = append(out, ip.String())
			}
		}
	}
	slices.Sort(out)
	return slices.Compact(out)
}
