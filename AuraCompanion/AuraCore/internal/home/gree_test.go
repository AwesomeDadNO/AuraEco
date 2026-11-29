package home

import (
	"context"
	"encoding/json"
	"net"
	"path/filepath"
	"strconv"
	"sync"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// fakeGree is a heat pump on 127.0.0.1 speaking Gree's protocol with the given cipher.
type fakeGree struct {
	conn  net.PacketConn
	kind  greeCipher
	mac   string
	key   string
	mu    sync.Mutex
	state map[string]int
}

func startFakeGree(t *testing.T, kind greeCipher) *fakeGree {
	t.Helper()
	c, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	f := &fakeGree{conn: c, kind: kind, mac: "502cc6f77af3", key: "ABCDEFGHabcdefgh",
		state: map[string]int{"Pow": 0, "Mod": 4, "SetTem": 20, "TemUn": 0, "TemSen": 62, "WdSpd": 1, "SwUpDn": 0, "Tur": 0, "Quiet": 0}}
	t.Cleanup(func() { c.Close() })
	go f.serve()
	return f
}

func (f *fakeGree) port() int { return f.conn.LocalAddr().(*net.UDPAddr).Port }

func (f *fakeGree) reply(to net.Addr, key []byte, kind greeCipher, inner any) {
	plain, _ := json.Marshal(inner)
	pack, tag, _ := greeEncrypt(kind, key, plain)
	msg, _ := json.Marshal(greePacket{T: "pack", CID: f.mac, TCID: "app", Pack: pack, Tag: tag})
	_, _ = f.conn.WriteTo(msg, to)
}

func (f *fakeGree) serve() {
	buf := make([]byte, 8192)
	generic := greeGenericECB
	if f.kind == greeGCM {
		generic = greeGenericGCM
	}
	for {
		n, from, err := f.conn.ReadFrom(buf)
		if err != nil {
			return
		}
		var in greePacket
		if json.Unmarshal(buf[:n], &in) != nil {
			continue
		}
		if in.T == "scan" {
			f.reply(from, greeGenericECB, greeECB, map[string]any{"t": "dev", "mac": f.mac, "name": "", "brand": "gree", "ver": "V3.4.M"})
			continue
		}
		// A real unit only answers in its own cipher; the wrong one gets silence.
		if data, err := greeDecrypt(f.kind, generic, in.Pack, in.Tag); err == nil {
			var m map[string]any
			if json.Unmarshal(data, &m) == nil && m["t"] == "bind" {
				f.reply(from, generic, f.kind, map[string]any{"t": "bindok", "mac": f.mac, "key": f.key, "r": 200})
			}
			continue
		}
		data, err := greeDecrypt(f.kind, []byte(f.key), in.Pack, in.Tag)
		if err != nil {
			continue
		}
		var req struct {
			T    string   `json:"t"`
			Cols []string `json:"cols"`
			Opt  []string `json:"opt"`
			P    []int    `json:"p"`
		}
		_ = json.Unmarshal(data, &req)
		f.mu.Lock()
		switch req.T {
		case "status":
			dat := make([]int, len(req.Cols))
			for i, c := range req.Cols {
				dat[i] = f.state[c]
			}
			f.reply(from, []byte(f.key), f.kind, map[string]any{"t": "dat", "mac": f.mac, "r": 200, "cols": req.Cols, "dat": dat})
		case "cmd":
			for i, o := range req.Opt {
				f.state[o] = req.P[i]
			}
			f.reply(from, []byte(f.key), f.kind, map[string]any{"t": "res", "mac": f.mac, "r": 200, "opt": req.Opt, "p": req.P})
		}
		f.mu.Unlock()
	}
}

func (f *fakeGree) get(k string) int { f.mu.Lock(); defer f.mu.Unlock(); return f.state[k] }

func TestGreeHeatPump(t *testing.T) {
	for _, kind := range []greeCipher{greeECB, greeGCM} {
		t.Run(string(kind), func(t *testing.T) {
			fake := startFakeGree(t, kind)
			greePortForTest = fake.port()
			defer func() { greePortForTest = greePort }()
			store, err := config.Open(filepath.Join(t.TempDir(), "config.json"))
			if err != nil {
				t.Fatal(err)
			}
			s := New(store)
			ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
			defer cancel()

			found, err := s.scanGree(ctx, []string{"127.0.0.1:" + strconv.Itoa(fake.port())})
			if err != nil || len(found) != 1 || found[0].MAC != fake.mac {
				t.Fatalf("scan: %v %v", found, err)
			}
			saved := store.Get().SmartHome.Gree
			if len(saved) != 1 || saved[0].Key != fake.key || saved[0].Cipher != string(kind) || saved[0].IP != "127.0.0.1" {
				t.Fatalf("paired unit not saved right: %+v", saved)
			}

			snap := Snapshot{}
			s.greePart(ctx, saved, &snap)
			if len(snap.Devices) != 1 {
				t.Fatalf("devices: %+v", snap.Devices)
			}
			d := snap.Devices[0]
			if d.ID != "gree:"+fake.mac || d.Kind != "climate" || !d.Available || d.On || d.Mode != "heat" ||
				*d.Target != 20 || *d.Value != 22 || d.Fan != "1" || d.Name != "Heat pump" {
				t.Fatalf("device: %+v", d)
			}

			do := func(a Action) {
				t.Helper()
				if err := s.Do(ctx, a); err != nil {
					t.Fatalf("%+v: %v", a, err)
				}
			}
			v := 23.0
			do(Action{EntityID: d.ID, Action: "on"})
			do(Action{EntityID: d.ID, Action: "temperature", Value: &v})
			do(Action{EntityID: d.ID, Action: "mode", Option: "cool"})
			do(Action{EntityID: d.ID, Action: "fan", Option: "auto"})
			if fake.get("Pow") != 1 || fake.get("SetTem") != 23 || fake.get("Mod") != 1 || fake.get("WdSpd") != 0 {
				t.Fatalf("state after commands: %v", fake.state)
			}
			do(Action{EntityID: d.ID, Action: "toggle"})
			if fake.get("Pow") != 0 {
				t.Fatal("toggle did not turn it off")
			}
			hot := 31.0
			for _, bad := range []Action{
				{EntityID: d.ID, Action: "temperature", Value: &hot},
				{EntityID: d.ID, Action: "mode", Option: "turbo"},
				{EntityID: "gree:000000000000", Action: "on"},
				{EntityID: "gree:../x", Action: "on"},
			} {
				if err := s.Do(ctx, bad); err != ErrBadArgs {
					t.Fatalf("%+v should be refused, got %v", bad, err)
				}
			}

			if err := s.UpdateGree(fake.mac, "Varmepumpe", "Stue"); err != nil {
				t.Fatal(err)
			}
			if g := store.Get().SmartHome.Gree[0]; g.Name != "Varmepumpe" || g.Room != "Stue" {
				t.Fatalf("rename: %+v", g)
			}
			// Scanning again keeps the paired unit (and its name) instead of pairing it twice.
			if _, err := s.scanGree(ctx, []string{"127.0.0.1:" + strconv.Itoa(fake.port())}); err != nil {
				t.Fatal(err)
			}
			if g := store.Get().SmartHome.Gree; len(g) != 1 || g[0].Name != "Varmepumpe" {
				t.Fatalf("rescan: %+v", g)
			}
			if err := s.RemoveGree(fake.mac); err != nil || len(store.Get().SmartHome.Gree) != 0 {
				t.Fatalf("remove: %v %+v", err, store.Get().SmartHome.Gree)
			}
		})
	}
}

func TestGreeOfflineUnitIsUnavailable(t *testing.T) {
	d := greeDevice(config.GreeDevice{MAC: "502cc6f77af3", Name: "Varmepumpe", Room: "Stue"}, nil)
	if d.Available || d.Name != "Varmepumpe" || d.Room != "Stue" || d.Kind != "climate" {
		t.Fatalf("%+v", d)
	}
}
