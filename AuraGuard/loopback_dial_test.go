package auraguard

import (
	"context"
	"crypto/tls"
	"net"
	"net/http"
	"testing"
	"time"
)

func TestLoopbackDialKeepsPinnedTLSIdentity(t *testing.T) {
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	config := &tls.Config{ServerName: "auracore.example", CurvePreferences: []tls.CurveID{tls.X25519MLKEM768}}
	client := &DeviceHTTP{transport: &http.Transport{TLSClientConfig: config}}
	if err = client.UseLoopbackDial(listener.Addr().String()); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	conn, err := client.transport.DialContext(ctx, "tcp", "192.168.10.90:9443")
	if err != nil {
		t.Fatal(err)
	}
	conn.Close()
	if client.transport.TLSClientConfig != config || config.ServerName != "auracore.example" || config.InsecureSkipVerify || len(config.CurvePreferences) != 1 || config.CurvePreferences[0] != tls.X25519MLKEM768 {
		t.Fatal("dial routing changed TLS identity or suite checks")
	}
}
func TestLoopbackDialRejectsRemoteAndInvalidTargets(t *testing.T) {
	for _, address := range []string{"192.168.1.2:9443", "100.90.1.2:9443", "localhost:9443", "127.0.0.1:0", "127.0.0.1:65536", "http://127.0.0.1:9443"} {
		client := &DeviceHTTP{transport: &http.Transport{}}
		if client.UseLoopbackDial(address) == nil {
			t.Fatalf("accepted unsafe dial target %q", address)
		}
	}
}
