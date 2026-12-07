package network

import (
	"context"
	"errors"
	"net"
	"net/http"
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/tsnet"
)

func TestFailedHTTPSPreflightLeavesWorkingTailnetUntouched(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	original := config.Tailscale{Enabled: true, AuthKey: "fixture", Hostname: "core"}
	node := NewTailscaleNode(original, t.TempDir())
	node.running = true
	node.ln = ln
	node.srv = &tsnet.Server{}
	node.httpsCheck = func(context.Context, *tsnet.Server) error { return errors.New("HTTPS certificates are not enabled") }
	requested := original
	requested.HTTPS = true
	if err = node.UpdateConfig(context.Background(), requested, http.NewServeMux()); err == nil {
		t.Fatal("invalid HTTPS configuration accepted")
	}
	if !node.running || node.ln != ln || node.cfg.HTTPS {
		t.Fatal("working connection was disrupted")
	}
	conn, err := net.Dial("tcp", ln.Addr().String())
	if err != nil {
		t.Fatal("previous listener was closed")
	}
	conn.Close()
}
func TestHTTPSUsesActualMagicDNSIdentityAndRequiresCertificates(t *testing.T) {
	st := &ipnstate.Status{}
	if _, err := tailnetHTTPSDomain(st); err == nil {
		t.Fatal("MagicDNS requirement bypassed")
	}
	st.CurrentTailnet = &ipnstate.TailnetStatus{MagicDNSEnabled: true}
	if _, err := tailnetHTTPSDomain(st); err == nil {
		t.Fatal("certificate prerequisite bypassed")
	}
	st.Self = &ipnstate.PeerStatus{DNSName: "core-2.tail123.ts.net."}
	st.CertDomains = []string{"core-2.tail123.ts.net"}
	if name, err := tailnetHTTPSDomain(st); err != nil || name != "core-2.tail123.ts.net" {
		t.Fatalf("wrong identity: %s %v", name, err)
	}
}
