package network

import (
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/config"
)

func TestTailscaleNodeInit(t *testing.T) {
	cfg := config.Tailscale{
		Enabled:  false,
		Hostname: "amc-test",
		AuthKey:  "",
	}
	node := NewTailscaleNode(cfg, t.TempDir())
	st := node.Status()
	if st.Running {
		t.Error("expected node not running when disabled")
	}
	if st.Hostname != "amc-test" {
		t.Errorf("expected hostname 'amc-test', got '%s'", st.Hostname)
	}
}
