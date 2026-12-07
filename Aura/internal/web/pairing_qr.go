package web

import (
	"encoding/base64"
	"encoding/json"
	"errors"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/network"
	qrcode "github.com/skip2/go-qrcode"
)

func makePairingQR(code *auth.Code, serverID, address, pin string, tailnet ...string) (string, []byte, error) {
	parsed, err := url.Parse(address)
	key, keyErr := base64.StdEncoding.DecodeString(pin)
	if err != nil || parsed.Scheme != "https" || parsed.Hostname() == "" || parsed.User != nil || keyErr != nil || len(key) != 32 || code == nil || time.Now().After(code.ExpiresAt) {
		return "", nil, errors.New("secure pairing unavailable")
	}
	fields := map[string]any{"type": "auracore-pairing", "version": 1, "address": address, "pin": pin, "server_id": serverID, "code": code.Code, "expires_at_ms": code.ExpiresAt.UnixMilli()}
	if len(tailnet) > 0 {
		if endpoint := network.DiscoveryTailnetAddress(tailnet[0]); endpoint != "" {
			fields["tailscale_url"] = endpoint
		}
	}
	payload, err := json.Marshal(fields)
	if err != nil {
		return "", nil, err
	}
	png, err := qrcode.Encode(string(payload), qrcode.Medium, 512)
	return string(payload), png, err
}

func pairingHost(requestHost string) string {
	host := requestHost
	if h, _, err := net.SplitHostPort(host); err == nil {
		host = h
	}
	if ip := net.ParseIP(host); ip != nil && !ip.IsLoopback() && !ip.IsUnspecified() {
		return host
	}
	if host != "localhost" && net.ParseIP(host) == nil && host != "" {
		return host
	}
	addresses, _ := net.InterfaceAddrs()
	for _, address := range addresses {
		ip, _, err := net.ParseCIDR(address.String())
		if err == nil && ip.To4() != nil && !ip.IsLoopback() && (ip.IsPrivate() || ip.To4()[0] == 100 && ip.To4()[1] >= 64 && ip.To4()[1] <= 127) {
			return ip.String()
		}
	}
	return ""
}

func (s *Server) writePairingCode(w http.ResponseWriter, r *http.Request, code *auth.Code) {
	result := map[string]any{"code": code.Code, "expires_at": code.ExpiresAt}
	endpoint := s.advertisedTailnet()
	if endpoint != "" {
		result["tailscale_url"] = endpoint
	}
	port, pin, problem := s.TLSStatus()
	if host := pairingHost(r.Host); host != "" && port > 0 {
		address := "https://" + net.JoinHostPort(host, strconv.Itoa(port))
		payload, png, err := makePairingQR(code, s.store.Get().ServerID, address, pin, endpoint)
		if err == nil {
			result["pairing_payload"] = payload
			result["qr_png"] = "data:image/png;base64," + base64.StdEncoding.EncodeToString(png)
		}
	}
	if _, ok := result["qr_png"]; !ok {
		if problem == "" {
			problem = "Enable HTTPS in Security to show the pairing QR code."
		}
		result["qr_error"] = problem
	}
	w.Header().Set("Cache-Control", "no-store")
	writeJSON(w, http.StatusOK, result)
}
