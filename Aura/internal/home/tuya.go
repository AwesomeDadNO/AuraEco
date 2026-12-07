package home

import (
	"bytes"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"hash/crc32"
	"net"
	"regexp"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

const (
	tuyaPrefix = "tuya:"

	tuyaCmdUDPDiscovery   uint32 = 0x00
	tuyaCmdSet            uint32 = 0x07
	tuyaCmdStatus         uint32 = 0x08
	tuyaCmdHeartbeat      uint32 = 0x09
	tuyaCmdDPQuery        uint32 = 0x0a
	tuyaCmdControlNew     uint32 = 0x0d
	tuyaCmdDPQueryNew     uint32 = 0x10
	tuyaCmdUDPDiscovery34 uint32 = 0x23
)

var (
	tuyaPrefixMagic = []byte{0x00, 0x00, 0x55, 0xaa}
	tuyaSuffixMagic = []byte{0x00, 0x00, 0xaa, 0x55}
	tuyaIDRegexp    = regexp.MustCompile(`^[A-Za-z0-9_-]{8,40}$`)

	// 55aa55aa md5 key used for Tuya UDP 3.1-3.3 discovery payload decryption
	tuyaUDPKey = []byte("yGAdlopoPVvic5hg")
)

// TuyaStatus summarizes Tuya LAN integration in home snapshot.
type TuyaStatus struct {
	Configured bool   `json:"configured"`
	Connected  bool   `json:"connected"`
	Devices    int    `json:"devices"`
	Error      string `json:"error,omitempty"`
}

type tuyaLANState struct {
	mu           sync.Mutex
	discoIPs     map[string]string // deviceID -> ip
	deviceStatus map[string]bool   // deviceID -> on/off
	udpCancel    context.CancelFunc
}

var globalTuyaLAN = &tuyaLANState{
	discoIPs:     make(map[string]string),
	deviceStatus: make(map[string]bool),
}

// StartTuyaDiscovery starts UDP listeners on 6666 and 6667 for automatic device IP discovery.
func StartTuyaDiscovery(ctx context.Context) {
	globalTuyaLAN.mu.Lock()
	if globalTuyaLAN.udpCancel != nil {
		globalTuyaLAN.udpCancel()
	}
	discoCtx, cancel := context.WithCancel(ctx)
	globalTuyaLAN.udpCancel = cancel
	globalTuyaLAN.mu.Unlock()

	go listenTuyaUDP(discoCtx, 6666)
	go listenTuyaUDP(discoCtx, 6667)
}

func listenTuyaUDP(ctx context.Context, port int) {
	addr := net.UDPAddr{Port: port}
	conn, err := net.ListenUDP("udp4", &addr)
	if err != nil {
		return
	}
	defer conn.Close()

	go func() {
		<-ctx.Done()
		conn.Close()
	}()

	buf := make([]byte, 2048)
	for {
		n, remote, err := conn.ReadFromUDP(buf)
		if err != nil {
			if ctx.Err() != nil {
				return
			}
			select {
			case <-ctx.Done():
				return
			case <-time.After(100 * time.Millisecond):
				continue
			}
		}
		if n < 16 {
			continue
		}
		data := buf[:n]
		devID, ip := parseTuyaUDPBroadcast(data, remote.IP.String())
		if devID != "" {
			globalTuyaLAN.mu.Lock()
			if ip != "" {
				globalTuyaLAN.discoIPs[devID] = ip
			} else if remote.IP != nil {
				globalTuyaLAN.discoIPs[devID] = remote.IP.String()
			}
			globalTuyaLAN.mu.Unlock()
		}
	}
}

func parseTuyaUDPBroadcast(data []byte, remoteIP string) (deviceID, ip string) {
	if len(data) < 16 || !bytes.HasPrefix(data, tuyaPrefixMagic) {
		return "", ""
	}
	payloadLen := binary.BigEndian.Uint32(data[12:16])
	if int(payloadLen)+16 > len(data) {
		return "", ""
	}
	body := data[16 : 16+payloadLen]
	// strip suffix if present
	if len(body) >= 8 && bytes.HasSuffix(body, tuyaSuffixMagic) {
		body = body[:len(body)-8]
	}

	// Try plain JSON
	var parsed struct {
		IP  string `json:"ip"`
		Dev string `json:"gwId"`
		Dev2 string `json:"devId"`
	}
	if err := json.Unmarshal(body, &parsed); err == nil && (parsed.Dev != "" || parsed.Dev2 != "") {
		id := parsed.Dev
		if id == "" {
			id = parsed.Dev2
		}
		ipAddr := parsed.IP
		if ipAddr == "" {
			ipAddr = remoteIP
		}
		return id, ipAddr
	}

	// Try AES-ECB decrypt with default UDP key
	dec, err := aesECBDecrypt(body, tuyaUDPKey)
	if err == nil {
		dec = pkcs7Unpad(dec)
		if json.Unmarshal(dec, &parsed) == nil && (parsed.Dev != "" || parsed.Dev2 != "") {
			id := parsed.Dev
			if id == "" {
				id = parsed.Dev2
			}
			ipAddr := parsed.IP
			if ipAddr == "" {
				ipAddr = remoteIP
			}
			return id, ipAddr
		}
	}

	return "", ""
}

// tuyaLANMessage represents an encoded/decoded Tuya LAN protocol frame.
type tuyaLANMessage struct {
	Sequence uint32
	Command  uint32
	Version  string
	Payload  []byte
}

func encodeTuyaLANPacket(msg tuyaLANMessage, localKey []byte) ([]byte, error) {
	version := msg.Version
	if version == "" {
		version = "3.3"
	}

	var body []byte
	switch version {
	case "3.4", "3.5":
		// Payload encryption using AES-128-GCM
		// GCM nonce is 12 bytes
		nonce := make([]byte, 12)
		binary.BigEndian.PutUint32(nonce[8:12], msg.Sequence)
		block, err := aes.NewCipher(localKey)
		if err != nil {
			return nil, err
		}
		aesgcm, err := cipher.NewGCM(block)
		if err != nil {
			return nil, err
		}
		aad := make([]byte, 4)
		binary.BigEndian.PutUint32(aad, msg.Sequence)
		ciphertext := aesgcm.Seal(nil, nonce, msg.Payload, aad)

		// 3.4/3.5 header prefix in payload: 3.4/3.5 version string (3 bytes) + 12-byte zero/reserved
		verBytes := []byte(version)
		body = append(verBytes, make([]byte, 12)...)
		body = append(body, ciphertext...)

	default: // "3.3" or legacy
		if msg.Command == tuyaCmdDPQuery || msg.Command == tuyaCmdHeartbeat {
			body = msg.Payload
		} else {
			// In 3.3, encrypted payload has version prefix "3.3" + 12 bytes padding (or 0s) + AES-ECB encrypted payload
			enc, err := aesECBEncrypt(pkcs7Pad(msg.Payload, 16), localKey)
			if err != nil {
				return nil, err
			}
			body = append([]byte("3.3"), make([]byte, 12)...)
			body = append(body, enc...)
		}
	}

	buf := new(bytes.Buffer)
	buf.Write(tuyaPrefixMagic)
	_ = binary.Write(buf, binary.BigEndian, msg.Sequence)
	_ = binary.Write(buf, binary.BigEndian, msg.Command)

	// In 3.3/3.4: length is len(body) + 8 (4 bytes CRC + 4 bytes suffix magic)
	payloadLength := uint32(len(body) + 8)
	_ = binary.Write(buf, binary.BigEndian, payloadLength)
	buf.Write(body)

	// Checksum:
	// For version 3.4/3.5 or commands with HMAC, or standard CRC32:
	// Standard Tuya 3.1-3.3 uses CRC32 or HMAC-SHA256
	crc := crc32.ChecksumIEEE(buf.Bytes())
	_ = binary.Write(buf, binary.BigEndian, crc)
	buf.Write(tuyaSuffixMagic)

	return buf.Bytes(), nil
}

func decodeTuyaLANPacket(data []byte, localKey []byte, version string) (tuyaLANMessage, error) {
	if len(data) < 24 {
		return tuyaLANMessage{}, errors.New("tuya packet too short")
	}
	if !bytes.HasPrefix(data, tuyaPrefixMagic) {
		return tuyaLANMessage{}, errors.New("invalid tuya prefix")
	}
	if !bytes.HasSuffix(data, tuyaSuffixMagic) {
		return tuyaLANMessage{}, errors.New("invalid tuya suffix")
	}

	seq := binary.BigEndian.Uint32(data[4:8])
	cmd := binary.BigEndian.Uint32(data[8:12])
	length := binary.BigEndian.Uint32(data[12:16])

	if int(length)+16 > len(data) {
		return tuyaLANMessage{}, errors.New("tuya packet length mismatch")
	}

	body := data[16 : 16+length-8] // omit CRC + suffix

	// Check return code if present (4 bytes)
	if len(body) >= 4 && binary.BigEndian.Uint32(body[:4]) == 0 && len(body) > 4 {
		body = body[4:]
	}

	if len(body) == 0 {
		return tuyaLANMessage{Sequence: seq, Command: cmd, Version: version, Payload: nil}, nil
	}

	if version == "" {
		version = "3.3"
	}

	if bytes.HasPrefix(body, []byte("3.4")) || bytes.HasPrefix(body, []byte("3.5")) || version == "3.4" || version == "3.5" {
		if len(body) > 15 && (bytes.HasPrefix(body, []byte("3.4")) || bytes.HasPrefix(body, []byte("3.5"))) {
			body = body[15:] // strip "3.4" + 12 bytes
		}
		if len(body) >= 16 {
			nonce := make([]byte, 12)
			binary.BigEndian.PutUint32(nonce[8:12], seq)
			block, err := aes.NewCipher(localKey)
			if err == nil {
				aesgcm, err := cipher.NewGCM(block)
				if err == nil {
					aad := make([]byte, 4)
					binary.BigEndian.PutUint32(aad, seq)
					plaintext, err := aesgcm.Open(nil, nonce, body, aad)
					if err == nil {
						return tuyaLANMessage{Sequence: seq, Command: cmd, Version: version, Payload: plaintext}, nil
					}
				}
			}
		}
	}

	// Version 3.3
	if len(body) > 15 && bytes.HasPrefix(body, []byte("3.3")) {
		body = body[15:]
	}

	dec, err := aesECBDecrypt(body, localKey)
	if err == nil {
		unpadded := pkcs7Unpad(dec)
		if len(unpadded) > 0 {
			return tuyaLANMessage{Sequence: seq, Command: cmd, Version: version, Payload: unpadded}, nil
		}
	}

	// If already plain text (or decrypt failed but JSON valid)
	return tuyaLANMessage{Sequence: seq, Command: cmd, Version: version, Payload: body}, nil
}

// PKCS7 padding helpers
func pkcs7Pad(b []byte, blockSize int) []byte {
	pad := blockSize - (len(b) % blockSize)
	return append(b, bytes.Repeat([]byte{byte(pad)}, pad)...)
}

func pkcs7Unpad(b []byte) []byte {
	if len(b) == 0 {
		return b
	}
	pad := int(b[len(b)-1])
	if pad <= 0 || pad > len(b) || pad > 16 {
		return b
	}
	for i := len(b) - pad; i < len(b); i++ {
		if b[i] != byte(pad) {
			return b
		}
	}
	return b[:len(b)-pad]
}

// aesECBEncrypt encrypts multiple of 16-byte blocks using AES ECB
func aesECBEncrypt(src, key []byte) ([]byte, error) {
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	if len(src)%16 != 0 {
		return nil, errors.New("crypto/cipher: input not full blocks")
	}
	dst := make([]byte, len(src))
	for bs, be := 0, 16; bs < len(src); bs, be = bs+16, be+16 {
		block.Encrypt(dst[bs:be], src[bs:be])
	}
	return dst, nil
}

// aesECBDecrypt decrypts multiple of 16-byte blocks using AES ECB
func aesECBDecrypt(src, key []byte) ([]byte, error) {
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	if len(src)%16 != 0 {
		return nil, errors.New("crypto/cipher: input not full blocks")
	}
	dst := make([]byte, len(src))
	for bs, be := 0, 16; bs < len(src); bs, be = bs+16, be+16 {
		block.Decrypt(dst[bs:be], src[bs:be])
	}
	return dst, nil
}

// SendTuyaLANCommand sends an on/off command to a local Tuya device over TCP port 6668.
func (s *Service) SendTuyaLANCommand(ctx context.Context, dev config.TuyaDevice, on bool) error {
	ip := dev.IP
	if ip == "" {
		globalTuyaLAN.mu.Lock()
		ip = globalTuyaLAN.discoIPs[dev.DeviceID]
		globalTuyaLAN.mu.Unlock()
	}
	if ip == "" {
		return fmt.Errorf("device %s IP unknown (wait for UDP discovery or set IP manually)", dev.DeviceID)
	}

	key := []byte(dev.LocalKey)
	if len(key) != 16 {
		return errors.New("tuya local key must be 16 bytes")
	}

	ver := dev.Version
	if ver == "" {
		ver = "3.3"
	}

	// Payload with both DPS 1 and DPS 20 for standard Ledvance / Tuya Wi-Fi plugs
	now := time.Now().Unix()
	dpsPayload := map[string]any{
		"1":  on,
		"20": on,
	}
	cmdMap := map[string]any{
		"devId": dev.DeviceID,
		"uid":   dev.DeviceID,
		"t":     now,
		"dps":   dpsPayload,
	}
	body, err := json.Marshal(cmdMap)
	if err != nil {
		return err
	}

	packet, err := encodeTuyaLANPacket(tuyaLANMessage{
		Sequence: 1,
		Command:  tuyaCmdSet,
		Version:  ver,
		Payload:  body,
	}, key)
	if err != nil {
		return err
	}

	d := net.Dialer{Timeout: 3 * time.Second}
	conn, err := d.DialContext(ctx, "tcp", net.JoinHostPort(ip, "6668"))
	if err != nil {
		return fmt.Errorf("tuya device %s (%s:6668) unreachable: %w", dev.DeviceID, ip, err)
	}
	defer conn.Close()

	if deadline, ok := ctx.Deadline(); ok {
		_ = conn.SetDeadline(deadline)
	} else {
		_ = conn.SetDeadline(time.Now().Add(5 * time.Second))
	}

	if _, err := conn.Write(packet); err != nil {
		return err
	}

	// Read response
	respBuf := make([]byte, 1024)
	n, _ := conn.Read(respBuf)
	if n > 0 {
		_, _ = decodeTuyaLANPacket(respBuf[:n], key, ver)
	}

	globalTuyaLAN.mu.Lock()
	globalTuyaLAN.deviceStatus[dev.DeviceID] = on
	globalTuyaLAN.mu.Unlock()

	return nil
}

// tuyaPart integrates Tuya LAN plugs into the home snapshot.
func (s *Service) tuyaPart(ctx context.Context, devs []config.TuyaDevice, snap *Snapshot) {
	if len(devs) == 0 {
		return
	}
	globalTuyaLAN.mu.Lock()
	defer globalTuyaLAN.mu.Unlock()

	for _, d := range devs {
		ip := d.IP
		if ip == "" {
			ip = globalTuyaLAN.discoIPs[d.DeviceID]
		}
		dev := Device{
			ID:        tuyaPrefix + d.DeviceID,
			Name:      d.Name,
			Kind:      "switch",
			Available: ip != "",
			On:        globalTuyaLAN.deviceStatus[d.DeviceID],
		}
		if dev.Name == "" {
			dev.Name = "Ledvance Plug " + d.DeviceID
		}
		snap.Devices = append(snap.Devices, dev)
	}
}

// tuyaDo handles action for Tuya devices.
func (s *Service) tuyaDo(ctx context.Context, a Action) error {
	id := strings.TrimPrefix(a.EntityID, tuyaPrefix)
	var found *config.TuyaDevice
	for _, d := range s.settings().Tuya {
		if d.DeviceID == id {
			found = &d
			break
		}
	}
	if found == nil {
		return errors.New("tuya device not found")
	}

	on := false
	switch a.Action {
	case "on":
		on = true
	case "off":
		on = false
	case "toggle":
		globalTuyaLAN.mu.Lock()
		cur := globalTuyaLAN.deviceStatus[found.DeviceID]
		globalTuyaLAN.mu.Unlock()
		on = !cur
	default:
		return ErrBadArgs
	}

	return s.SendTuyaLANCommand(ctx, *found, on)
}
