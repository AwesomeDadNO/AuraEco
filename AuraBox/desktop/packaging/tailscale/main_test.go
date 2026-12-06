package main

import (
	"context"
	"errors"
	"io"
	"net"
	"net/url"
	"strings"
	"testing"
	"time"
)

func TestGuardTCPRouteForwardsOpaqueBytesOnlyToConfiguredCorePort(t *testing.T) {
	echo, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer echo.Close()
	go func() {
		c, err := echo.Accept()
		if err == nil {
			defer c.Close()
			_, _ = io.Copy(c, c)
		}
	}()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	destination := make(chan string, 1)
	routes, err := openGuardTCPRoutes(ctx, "100.90.1.2", []int{9443}, func(ctx context.Context, network, address string) (net.Conn, error) {
		destination <- address
		return (&net.Dialer{}).DialContext(ctx, network, echo.Addr().String())
	})
	if err != nil {
		t.Fatal(err)
	}
	conn, err := net.DialTimeout("tcp", routes["9443"], time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(time.Second))
	data := []byte{0x16, 0x03, 0x03, 0, 3, 1, 2, 3}
	if _, err = conn.Write(data); err != nil {
		t.Fatal(err)
	}
	got := make([]byte, len(data))
	if _, err = io.ReadFull(conn, got); err != nil || string(got) != string(data) {
		t.Fatalf("TLS bytes changed: %v", err)
	}
	if <-destination != "100.90.1.2:9443" {
		t.Fatal("route escaped its Core endpoint")
	}
}
func TestGuardTCPRouteRejectsInvalidOrExcessivePorts(t *testing.T) {
	for _, ports := range [][]int{{0}, {-1}, {65536}, {80}, {443}, {9443, 9443}, {1, 2, 3, 4, 5}} {
		ctx, cancel := context.WithCancel(context.Background())
		_, err := openGuardTCPRoutes(ctx, "100.90.1.2", ports, nil)
		cancel()
		if err == nil {
			t.Fatalf("accepted invalid ports %v", ports)
		}
	}
}

func TestJoinDiagnosticNeverExposesCredentials(t *testing.T) {
	key := "tskey-auth-fake-secret_123456"
	got := safeJoinError(errors.New("login failed for "+key+" and tskey-client-other_secret\ncontrol error"), key)
	if strings.Contains(got, key) || strings.Contains(got, "other_secret") || strings.Contains(got, "\n") {
		t.Fatal("unsafe diagnostic")
	}
	if !strings.Contains(got, "login failed") {
		t.Fatal("diagnostic lost failure context")
	}
}

func TestAndroidPlatformResolverIsPreservedAcrossNetworkChanges(t *testing.T) {
	previous := net.DefaultResolver
	t.Cleanup(func() { net.DefaultResolver = previous })
	platform := &net.Resolver{PreferGo: true, Dial: func(context.Context, string, string) (net.Conn, error) { return nil, errors.New("fixture") }}
	net.DefaultResolver = platform
	configureDNS([]string{"192.168.10.1"}, true)
	if net.DefaultResolver != platform {
		t.Fatal("Android resolver replaced with stale Wi-Fi DNS")
	}
}

func TestHTTPSRetargetingRemainsBoundToTheSameCore(t *testing.T) {
	current, _ := url.Parse("http://core.tail123.ts.net")
	if next, err := updatedTarget(current, "https://core.tail123.ts.net"); err != nil || next.Scheme != "https" {
		t.Fatal("HTTPS migration rejected")
	}
	for _, address := range []string{"https://evil.tail123.ts.net", "https://user:secret@core.tail123.ts.net", "https://core.tail123.ts.net/path", "https://core.tail123.ts.net?secret=value"} {
		if _, err := updatedTarget(current, address); err == nil {
			t.Fatal("unsafe retarget accepted")
		}
	}
}
