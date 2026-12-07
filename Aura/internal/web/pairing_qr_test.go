package web

import (
	"encoding/base64"
	"encoding/json"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
	"testing"
	"time"
)

func TestPairingQRContainsPinnedAddressAndExpiry(t *testing.T) {
	c := &auth.Code{Code: "123456", ExpiresAt: time.Now().Add(time.Minute)}
	text, image, err := makePairingQR(c, "core-1", "https://192.168.1.2:8990", base64.StdEncoding.EncodeToString(make([]byte, 32)), "https://core.example.ts.net")
	if err != nil {
		t.Fatal(err)
	}
	var p map[string]any
	if err = json.Unmarshal([]byte(text), &p); err != nil {
		t.Fatal(err)
	}
	if p["server_id"] != "core-1" || p["code"] != "123456" || p["address"] != "https://192.168.1.2:8990" || p["expires_at_ms"] == nil || p["tailscale_url"] != "https://core.example.ts.net" {
		t.Fatal("incomplete pairing payload")
	}
	if len(image) < 8 || string(image[1:4]) != "PNG" {
		t.Fatal("not a local QR image")
	}
	if _, _, err = makePairingQR(c, "core-1", "http://192.168.1.2:8989", ""); err == nil {
		t.Fatal("unsecured QR accepted")
	}
}
