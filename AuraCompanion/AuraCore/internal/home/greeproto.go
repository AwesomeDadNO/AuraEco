package home

// Gree's local protocol, spoken by Gree heat pumps and air conditioners and the many brands built on them
// (controlled by the EWPE Smart / Gree+ apps). JSON over UDP port 7000 on the home network, no cloud:
//
//	scan:   broadcast {"t":"scan"}                → {"t":"pack", "pack": enc(device info)}
//	bind:   {"t":"pack","pack":enc({"t":"bind"})} → {"t":"bindok","key": device key}
//	status: {"t":"pack","pack":enc({"t":"status","cols":[…]})} → {"t":"dat","cols":[…],"dat":[…]}
//	cmd:    {"t":"pack","pack":enc({"t":"cmd","opt":[…],"p":[…]})} → {"t":"res",…}
//
// Older firmware encrypts with AES-128-ECB, newer (v2) with AES-128-GCM; both start with a well-known
// generic key and switch to the device's own key after binding.

import (
	"bytes"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"strings"
	"time"
)

const greePort = 7000

var (
	greeGenericECB = []byte("a3K8Bx%2r8Y7#xDh")
	greeGenericGCM = []byte("{yxAHAY_Lm6pbC/<")
	greeGCMNonce   = []byte{0x54, 0x40, 0x78, 0x44, 0x49, 0x67, 0x5a, 0x51, 0x6c, 0x5e, 0x63, 0x13}
	greeGCMAAD     = []byte("qualcomm-test")
	errGreeReply   = errors.New("the heat pump gave no usable answer")
)

type greeCipher string

const (
	greeECB greeCipher = "ecb"
	greeGCM greeCipher = "gcm"
)

func greeEncrypt(kind greeCipher, key, plain []byte) (pack, tag string, err error) {
	block, err := aes.NewCipher(key)
	if err != nil {
		return "", "", err
	}
	if kind == greeGCM {
		gcm, err := cipher.NewGCM(block)
		if err != nil {
			return "", "", err
		}
		sealed := gcm.Seal(nil, greeGCMNonce, plain, greeGCMAAD)
		n := len(sealed) - gcm.Overhead()
		return base64.StdEncoding.EncodeToString(sealed[:n]), base64.StdEncoding.EncodeToString(sealed[n:]), nil
	}
	pad := aes.BlockSize - len(plain)%aes.BlockSize
	data := append(append([]byte{}, plain...), bytes.Repeat([]byte{byte(pad)}, pad)...)
	out := make([]byte, len(data))
	for i := 0; i < len(data); i += aes.BlockSize {
		block.Encrypt(out[i:i+aes.BlockSize], data[i:i+aes.BlockSize])
	}
	return base64.StdEncoding.EncodeToString(out), "", nil
}

func greeDecrypt(kind greeCipher, key []byte, pack, tag string) ([]byte, error) {
	data, err := base64.StdEncoding.DecodeString(pack)
	if err != nil {
		return nil, err
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	if kind == greeGCM {
		t, err := base64.StdEncoding.DecodeString(tag)
		if err != nil {
			return nil, err
		}
		gcm, err := cipher.NewGCM(block)
		if err != nil {
			return nil, err
		}
		return gcm.Open(nil, greeGCMNonce, append(data, t...), greeGCMAAD)
	}
	if len(data) == 0 || len(data)%aes.BlockSize != 0 {
		return nil, errGreeReply
	}
	out := make([]byte, len(data))
	for i := 0; i < len(data); i += aes.BlockSize {
		block.Decrypt(out[i:i+aes.BlockSize], data[i:i+aes.BlockSize])
	}
	// Some firmware pads with zeros instead of PKCS7: cut at the end of the JSON either way.
	if end := bytes.LastIndexByte(out, '}'); end >= 0 {
		return out[:end+1], nil
	}
	return nil, errGreeReply
}

// greePacket is the outer message every request and answer travels in.
type greePacket struct {
	T    string `json:"t"`
	CID  string `json:"cid,omitempty"`
	I    int    `json:"i"`
	UID  int    `json:"uid"`
	TCID string `json:"tcid,omitempty"`
	Pack string `json:"pack,omitempty"`
	Tag  string `json:"tag,omitempty"`
}

// greeFound is what a heat pump says about itself when scanned.
type greeFound struct {
	MAC   string `json:"mac"`
	Name  string `json:"name"`
	Brand string `json:"brand"`
	Model string `json:"model"`
	Ver   string `json:"ver"`
	IP    string `json:"ip"`
}

// greeExchange sends one packet to addr and returns the first answer's decrypted inner JSON.
func greeExchange(ctx context.Context, addr string, kind greeCipher, key []byte, outer greePacket, inner any) ([]byte, error) {
	plain, err := json.Marshal(inner)
	if err != nil {
		return nil, err
	}
	outer.Pack, outer.Tag, err = greeEncrypt(kind, key, plain)
	if err != nil {
		return nil, err
	}
	msg, _ := json.Marshal(outer)
	conn, err := net.ListenPacket("udp4", ":0")
	if err != nil {
		return nil, err
	}
	defer conn.Close()
	to, err := net.ResolveUDPAddr("udp4", addr)
	if err != nil {
		return nil, err
	}
	deadline := time.Now().Add(3 * time.Second)
	if d, ok := ctx.Deadline(); ok && d.Before(deadline) {
		deadline = d
	}
	_ = conn.SetDeadline(deadline)
	if _, err := conn.WriteTo(msg, to); err != nil {
		return nil, err
	}
	buf := make([]byte, 8192)
	for {
		n, _, err := conn.ReadFrom(buf)
		if err != nil {
			return nil, fmt.Errorf("the heat pump at %s did not answer", addr)
		}
		var reply greePacket
		if json.Unmarshal(buf[:n], &reply) != nil || reply.Pack == "" {
			continue
		}
		if data, err := greeDecrypt(kind, key, reply.Pack, reply.Tag); err == nil {
			return data, nil
		}
		return nil, errGreeReply
	}
}

// greeScan broadcasts a scan (or asks the given targets directly) and collects the answers for wait.
func greeScan(ctx context.Context, targets []string, wait time.Duration) ([]greeFound, error) {
	conn, err := net.ListenPacket("udp4", ":0")
	if err != nil {
		return nil, err
	}
	defer conn.Close()
	if pc, ok := conn.(*net.UDPConn); ok {
		_ = enableBroadcast(pc)
	}
	if len(targets) == 0 {
		targets = broadcastAddresses()
	}
	send := func() {
		for _, t := range targets {
			if to, err := net.ResolveUDPAddr("udp4", t); err == nil {
				_, _ = conn.WriteTo([]byte(`{"t":"scan"}`), to)
			}
		}
	}
	// UDP gets lost and heat pumps do not always answer the first scan: ask three times.
	send()
	go func() {
		for i := 0; i < 2; i++ {
			time.Sleep(wait / 4)
			send()
		}
	}()
	deadline := time.Now().Add(wait)
	if d, ok := ctx.Deadline(); ok && d.Before(deadline) {
		deadline = d
	}
	_ = conn.SetDeadline(deadline)
	seen := map[string]bool{}
	var out []greeFound
	buf := make([]byte, 8192)
	for {
		n, from, err := conn.ReadFrom(buf)
		if err != nil {
			break
		}
		var reply greePacket
		if json.Unmarshal(buf[:n], &reply) != nil || reply.Pack == "" {
			continue
		}
		// Scan answers use the generic ECB key, also on GCM firmware.
		data, err := greeDecrypt(greeECB, greeGenericECB, reply.Pack, reply.Tag)
		if err != nil {
			continue
		}
		var f greeFound
		if json.Unmarshal(data, &f) != nil {
			continue
		}
		if f.MAC == "" {
			f.MAC = reply.CID
		}
		f.MAC = strings.ToLower(f.MAC)
		if f.MAC == "" || seen[f.MAC] {
			continue
		}
		seen[f.MAC] = true
		if ua, ok := from.(*net.UDPAddr); ok {
			f.IP = ua.IP.String()
		}
		out = append(out, f)
	}
	return out, nil
}

// greeBind asks a heat pump for its own key. It tries the older ECB firmware first, then GCM (firmware V3 and
// newer; checked against a real unit). Both use the ordinary "pack" envelope.
func greeBind(ctx context.Context, ip string, port int, mac string) (key string, kind greeCipher, err error) {
	addr := net.JoinHostPort(ip, fmt.Sprint(port))
	for _, k := range []greeCipher{greeECB, greeGCM} {
		generic := greeGenericECB
		if k == greeGCM {
			generic = greeGenericGCM
		}
		outer := greePacket{T: "pack", CID: "app", I: 1, TCID: mac}
		data, err := greeExchange(ctx, addr, k, generic, outer, map[string]any{"mac": mac, "t": "bind", "uid": 0})
		if err != nil {
			continue
		}
		var ok struct {
			T   string `json:"t"`
			Key string `json:"key"`
		}
		if json.Unmarshal(data, &ok) == nil && ok.T == "bindok" && len(ok.Key) == 16 {
			return ok.Key, k, nil
		}
	}
	return "", "", fmt.Errorf("could not pair with the heat pump at %s", ip)
}

// greeColumns AuraCore reads from a heat pump.
var greeColumns = []string{"Pow", "Mod", "SetTem", "TemUn", "TemSen", "WdSpd", "SwUpDn", "Tur", "Quiet"}

func greeStatus(ctx context.Context, addr string, kind greeCipher, key, mac string) (map[string]int, error) {
	data, err := greeExchange(ctx, addr, kind, []byte(key), greePacket{T: "pack", CID: "app", TCID: mac},
		map[string]any{"cols": greeColumns, "mac": mac, "t": "status"})
	if err != nil {
		return nil, err
	}
	var dat struct {
		T    string   `json:"t"`
		Cols []string `json:"cols"`
		Dat  []int    `json:"dat"`
	}
	if json.Unmarshal(data, &dat) != nil || dat.T != "dat" || len(dat.Cols) != len(dat.Dat) {
		return nil, errGreeReply
	}
	out := map[string]int{}
	for i, c := range dat.Cols {
		out[c] = dat.Dat[i]
	}
	return out, nil
}

func greeCommand(ctx context.Context, addr string, kind greeCipher, key, mac string, opt []string, p []int) error {
	data, err := greeExchange(ctx, addr, kind, []byte(key), greePacket{T: "pack", CID: "app", TCID: mac},
		map[string]any{"opt": opt, "p": p, "t": "cmd"})
	if err != nil {
		return err
	}
	var res struct {
		T string `json:"t"`
		R int    `json:"r"`
	}
	if json.Unmarshal(data, &res) != nil || res.T != "res" || (res.R != 0 && res.R != 200) {
		return errors.New("the heat pump did not accept the change")
	}
	return nil
}

// broadcastAddresses are the IPv4 broadcast addresses of this machine's networks (and the general one).
func broadcastAddresses() []string {
	out := []string{}
	ifaces, _ := net.Interfaces()
	for _, i := range ifaces {
		if i.Flags&net.FlagUp == 0 || i.Flags&net.FlagBroadcast == 0 || i.Flags&net.FlagLoopback != 0 {
			continue
		}
		addrs, _ := i.Addrs()
		for _, a := range addrs {
			n, ok := a.(*net.IPNet)
			if !ok || n.IP.To4() == nil {
				continue
			}
			ip := n.IP.To4()
			b := make(net.IP, 4)
			for k := range b {
				b[k] = ip[k] | ^n.Mask[k]
			}
			out = append(out, net.JoinHostPort(b.String(), fmt.Sprint(greePort)))
		}
	}
	return append(out, net.JoinHostPort("255.255.255.255", fmt.Sprint(greePort)))
}
