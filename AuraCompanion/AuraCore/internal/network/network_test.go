package network

import (
	"testing"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

func TestTailscaleNodeInit(t *testing.T) {
	cfg := config.Tailscale{
		Enabled:  false,
		Hostname: "auracore-test",
	}
	node := NewTailscaleNode(cfg, t.TempDir())
	st := node.Status()
	if st.Running {
		t.Error("expected node not running when disabled")
	}
	if st.Hostname != "auracore-test" {
		t.Errorf("expected hostname 'auracore-test', got '%s'", st.Hostname)
	}
}
