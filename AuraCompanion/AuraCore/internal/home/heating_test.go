package home

import (
	"bufio"
	"context"
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// fakeNobo is a Nobø hub on 127.0.0.1 with two zones.
type fakeNobo struct {
	ln       net.Listener
	serial   string
	mu       sync.Mutex
	commands []string
	comfort  string
	override string // mode of the living room's override, "" = none
}

func startFakeNobo(t *testing.T) *fakeNobo {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	f := &fakeNobo{ln: ln, serial: "123456789012", comfort: "22"}
	t.Cleanup(func() { ln.Close() })
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go f.serve(c)
		}
	}()
	return f
}

func (f *fakeNobo) serve(c net.Conn) {
	defer c.Close()
	r := bufio.NewReader(c)
	send := func(s string) { _, _ = c.Write([]byte(s + "\r")) }
	for {
		line, err := r.ReadString('\r')
		if err != nil {
			return
		}
		fields := strings.Fields(strings.TrimSpace(line))
		if len(fields) == 0 {
			continue
		}
		f.mu.Lock()
		switch fields[0] {
		case "HELLO":
			if len(fields) < 3 || fields[2] != f.serial {
				send("REJECT0 2")
				f.mu.Unlock()
				return
			}
			send("HELLO 1.1")
		case "HANDSHAKE":
			send("HANDSHAKE")
		case "G00":
			send("H00")
			send("H01 1 Stue 1 " + f.comfort + " 16 1 -1")
			send("H01 2 Soverom 1 2 20 15 1 -1")
			send("H02 186170024143 0 Ovn stue 0 1 -1 1")
			send("H02 186170024144 0 Ovn soverom 0 2 -1 2")
			if f.override != "" {
				send("H04 7 " + f.override + " 3 -1 -1 1 1")
			}
			send("H05 123456789 Hjem 2 0 115 11123610_rev._1 20190419")
			send("Y02 186170024143 21.5")
		case "A03":
			f.commands = append(f.commands, strings.Join(fields, " "))
			f.override = fields[2]
			send("B03 " + strings.Join(fields[1:], " "))
		case "U00":
			f.commands = append(f.commands, strings.Join(fields, " "))
			f.comfort = fields[4]
			send("V00 " + strings.Join(fields[1:], " "))
		}
		f.mu.Unlock()
	}
}

func TestNoboHub(t *testing.T) {
	fake := startFakeNobo(t)
	noboPortForTest = fake.ln.Addr().(*net.TCPAddr).Port
	defer func() { noboPortForTest = 27779 }()
	store, err := config.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	s := New(store)
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()

	if _, err := s.ConnectNobo(ctx, "123456789000", "127.0.0.1"); err == nil || !strings.Contains(err.Error(), "serial") {
		t.Fatalf("wrong serial: %v", err)
	}
	n, err := s.ConnectNobo(ctx, "123456789012", "127.0.0.1")
	if err != nil || n != 2 {
		t.Fatalf("connect: %d %v", n, err)
	}
	snap := Snapshot{}
	s.noboPart(ctx, store.Get().SmartHome.Nobo, &snap)
	by := map[string]Device{}
	for _, d := range snap.Devices {
		by[d.ID] = d
	}
	stue, sov := by["nobo:1"], by["nobo:2"]
	if stue.Name != "Stue" || stue.Mode != "normal" || *stue.Target != 22 || stue.Value == nil || *stue.Value != 21.5 {
		t.Fatalf("stue: %+v", stue)
	}
	if sov.Name != "Soverom 1" || sov.Value != nil {
		t.Fatalf("soverom: %+v", sov)
	}

	do := func(a Action) {
		t.Helper()
		if err := s.Do(ctx, a); err != nil {
			t.Fatalf("%+v: %v", a, err)
		}
	}
	do(Action{EntityID: "nobo:1", Action: "mode", Option: "eco"})
	v := 23.0
	do(Action{EntityID: "nobo:1", Action: "temperature", Value: &v})
	do(Action{EntityID: "nobo:1", Action: "off"})
	fake.mu.Lock()
	cmds := strings.Join(fake.commands, " | ")
	fake.mu.Unlock()
	if cmds != "A03 1 2 3 -1 -1 1 1 | U00 1 Stue 1 23 16 1 -1 | A03 1 3 3 -1 -1 1 1" {
		t.Fatalf("commands: %s", cmds)
	}
	snap = Snapshot{}
	s.noboPart(ctx, store.Get().SmartHome.Nobo, &snap)
	for _, d := range snap.Devices {
		if d.ID == "nobo:1" && (d.Mode != "away" || d.On) {
			t.Fatalf("after off: %+v", d)
		}
	}
	if err := s.Do(ctx, Action{EntityID: "nobo:1", Action: "mode", Option: "party"}); err != ErrBadArgs {
		t.Fatalf("unknown mode: %v", err)
	}
}

func TestNoboDiscovery(t *testing.T) {
	probe, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	port := probe.LocalAddr().(*net.UDPAddr).Port
	probe.Close()
	noboDiscoveryPort = port
	defer func() { noboDiscoveryPort = 10000 }()
	go func() {
		time.Sleep(200 * time.Millisecond)
		c, err := net.Dial("udp4", "127.0.0.1:"+strconv.Itoa(port))
		if err == nil {
			_, _ = c.Write([]byte("__NOBOHUB__123456789"))
			c.Close()
		}
	}()
	found, err := DiscoverNobo(context.Background(), time.Second)
	if err != nil || found["123456789"] != "127.0.0.1" {
		t.Fatalf("discovery: %v %v", found, err)
	}
}

func TestAdaxAndMill(t *testing.T) {
	var mu sync.Mutex
	var sent []string
	mux := http.NewServeMux()
	// Adax
	mux.HandleFunc("/adax/auth/token", func(w http.ResponseWriter, r *http.Request) {
		_ = r.ParseForm()
		if r.Form.Get("username") != "12345" || r.Form.Get("password") != "cred" {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		_ = json.NewEncoder(w).Encode(map[string]any{"access_token": "at", "expires_in": 3600})
	})
	mux.HandleFunc("/adax/rest/v1/content/", func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(map[string]any{"rooms": []map[string]any{{"id": 77, "name": "Bad", "targetTemperature": 2200, "temperature": 2075, "heatingEnabled": true}}})
	})
	mux.HandleFunc("/adax/rest/v1/control/", func(w http.ResponseWriter, r *http.Request) {
		var b json.RawMessage
		_ = json.NewDecoder(r.Body).Decode(&b)
		mu.Lock()
		sent = append(sent, "adax "+string(b))
		mu.Unlock()
	})
	// Mill
	mux.HandleFunc("/mill/customer/auth/sign-in", func(w http.ResponseWriter, r *http.Request) {
		var in map[string]string
		_ = json.NewDecoder(r.Body).Decode(&in)
		if in["password"] != "right" {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		_ = json.NewEncoder(w).Encode(map[string]any{"idToken": "id1", "refreshToken": "rf1"})
	})
	mux.HandleFunc("/mill/customer/auth/refresh", func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(map[string]any{"idToken": "id2", "refreshToken": "rf1"})
	})
	mux.HandleFunc("/mill/houses", func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(map[string]any{"ownHouses": []map[string]any{{"id": "h1"}}})
	})
	mux.HandleFunc("/mill/houses/h1/devices", func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode([]map[string]any{{"roomName": "Kjøkken", "devices": []map[string]any{
			{"deviceId": "m-1", "customName": "Panelovn", "isEnabled": true, "isConnected": true,
				"deviceType":  map[string]any{"parentType": map[string]any{"name": "Heaters"}},
				"lastMetrics": map[string]any{"temperatureAmbient": 19.5}, "deviceSettings": map[string]any{"reported": map[string]any{"temperature_normal": 21}}},
			{"deviceId": "s-1", "customName": "Stikk", "deviceType": map[string]any{"parentType": map[string]any{"name": "Sockets"}}},
		}}})
	})
	mux.HandleFunc("/mill/devices/m-1/settings", func(w http.ResponseWriter, r *http.Request) {
		var b json.RawMessage
		_ = json.NewDecoder(r.Body).Decode(&b)
		mu.Lock()
		sent = append(sent, r.Method+" mill "+string(b))
		mu.Unlock()
	})
	srv := httptest.NewServer(mux)
	defer srv.Close()
	AdaxAPI, MillAPI = srv.URL+"/adax", srv.URL+"/mill"
	defer func() { AdaxAPI, MillAPI = "https://api-1.adax.no/client-api", "https://api.millnorwaycloud.com" }()

	store, err := config.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	s := New(store)
	ctx := context.Background()
	if _, err := s.ConnectAdax(ctx, config.AdaxAccount{AccountID: "12345", Secret: "wrong"}); err == nil {
		t.Fatal("wrong Adax credential accepted")
	}
	if n, err := s.ConnectAdax(ctx, config.AdaxAccount{AccountID: "12345", Secret: "cred"}); err != nil || n != 1 {
		t.Fatalf("adax: %d %v", n, err)
	}
	if _, err := s.ConnectMill(ctx, "me@example.com", "wrong"); err == nil {
		t.Fatal("wrong Mill password accepted")
	}
	if n, err := s.ConnectMill(ctx, "me@example.com", "right"); err != nil || n != 2 {
		t.Fatalf("mill: %d %v", n, err)
	}
	if m := store.Get().SmartHome.Mill; m.Refresh != "rf1" || m.User != "me@example.com" {
		t.Fatalf("mill saved: %+v", m)
	}

	snap := s.Snapshot(ctx)
	by := map[string]Device{}
	for _, d := range snap.Devices {
		by[d.ID] = d
	}
	if a := by["adax:77"]; a.Kind != "climate" || *a.Target != 22 || *a.Value != 20.75 || !a.On {
		t.Fatalf("adax: %+v", a)
	}
	if m := by["mill:m-1"]; *m.Target != 21 || *m.Value != 19.5 || m.Room != "Kjøkken" {
		t.Fatalf("mill: %+v", m)
	}
	if _, ok := by["mill:s-1"]; ok {
		t.Fatal("Mill sockets are not heaters")
	}
	v := 21.5
	for _, a := range []Action{{EntityID: "adax:77", Action: "temperature", Value: &v}, {EntityID: "adax:77", Action: "toggle"},
		{EntityID: "mill:m-1", Action: "temperature", Value: &v}, {EntityID: "mill:m-1", Action: "off"}} {
		if err := s.Do(ctx, a); err != nil {
			t.Fatalf("%+v: %v", a, err)
		}
	}
	mu.Lock()
	got := strings.Join(sent, " | ")
	mu.Unlock()
	want := `adax {"rooms":[{"id":77,"targetTemperature":"2150"}]} | adax {"rooms":[{"heatingEnabled":false,"id":77}]} | ` +
		`PATCH mill {"deviceType":"Heaters","enabled":true,"settings":{"operation_mode":"control_individually","temperature_normal":21.5}} | ` +
		`PATCH mill {"deviceType":"Heaters","enabled":false}`
	if got != want {
		t.Fatalf("commands:\n%s\nwant\n%s", got, want)
	}
	if err := s.Do(ctx, Action{EntityID: "mill:../x", Action: "on"}); err != ErrBadArgs {
		t.Fatalf("bad id: %v", err)
	}
}
