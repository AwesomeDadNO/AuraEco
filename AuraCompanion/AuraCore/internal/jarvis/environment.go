package jarvis

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/jarvisintel"
)

type TailscaleStatus = jarvisintel.TailscaleStatus

type IntelSnapshot struct {
	CheckedAt   time.Time            `json:"checked_at"`
	ModuleCount int                  `json:"module_count"`
	Tailscale   TailscaleStatus      `json:"tailscale"`
	Records     []jarvisintel.Record `json:"records"`
	Alerts      []jarvisintel.Alert  `json:"alerts"`
}

func (a *Agent) IntelSnapshot(ctx context.Context) (IntelSnapshot, error) {
	manifest, err := os.Open(filepath.Join(a.root, "go.mod"))
	if err != nil {
		return IntelSnapshot{}, fmt.Errorf("read local go.mod: %w", err)
	}
	defer manifest.Close()
	modules, err := jarvisintel.ParseGoMod(manifest)
	if err != nil {
		return IntelSnapshot{}, fmt.Errorf("parse local go.mod: %w", err)
	}
	status := TailscaleStatus{Error: "local Tailscale status is not connected to Jarvis"}
	a.mu.Lock()
	provider := a.tailscaleStatusProvider
	a.mu.Unlock()
	if provider != nil {
		status = provider()
		status.Available = true
	}
	for _, module := range modules {
		if module.Path == "tailscale.com" {
			status.Version = module.Version
			break
		}
	}
	store, err := jarvisintel.NewStore(a.memory.DB)
	if err != nil {
		return IntelSnapshot{}, err
	}
	now := time.Now().UTC()
	records, err := store.Recent(ctx, now, 100)
	if err != nil {
		return IntelSnapshot{}, err
	}
	alerts := jarvisintel.MatchEnvironment(records, modules, status, now)
	created, cleared, err := store.SyncAlerts(ctx, alerts, now)
	if err != nil {
		return IntelSnapshot{}, err
	}
	for _, alert := range created {
		event := fmt.Sprintf("Security alert created: %s affects %s@%s (%s).", alert.AdvisoryID, alert.Module, alert.InstalledVersion, alert.VersionRange)
		if _, err := a.memory.ExecContext(ctx, "INSERT INTO jarvis_audit_log(event) VALUES(?)", event); err != nil {
			return IntelSnapshot{}, err
		}
	}
	for _, alert := range cleared {
		event := fmt.Sprintf("Security alert cleared: %s no longer matches %s@%s.", alert.AdvisoryID, alert.Module, alert.InstalledVersion)
		if _, err := a.memory.ExecContext(ctx, "INSERT INTO jarvis_audit_log(event) VALUES(?)", event); err != nil {
			return IntelSnapshot{}, err
		}
	}
	return IntelSnapshot{CheckedAt: now, ModuleCount: len(modules), Tailscale: status, Records: records, Alerts: alerts}, nil
}
