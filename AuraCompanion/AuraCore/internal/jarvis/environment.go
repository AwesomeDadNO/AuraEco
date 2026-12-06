package jarvis

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"runtime/debug"
	"sort"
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
	modules, err := a.localModules()
	if err != nil {
		return IntelSnapshot{}, fmt.Errorf("read local module information: %w", err)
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

func (a *Agent) localModules() ([]jarvisintel.Module, error) {
	provider := a.buildInfoProvider
	if provider == nil {
		provider = debug.ReadBuildInfo
	}
	info, ok := provider()
	return modulesForBuild(a.root, info, ok)
}

func modulesForBuild(root string, info *debug.BuildInfo, hasBuildInfo bool) ([]jarvisintel.Module, error) {
	if hasBuildInfo {
		if modules := modulesFromBuildInfo(info); len(modules) > 0 {
			return modules, nil
		}
	}
	return modulesFromGoMod(root)
}

func modulesFromBuildInfo(info *debug.BuildInfo) []jarvisintel.Module {
	if info == nil {
		return nil
	}
	byPath := make(map[string]string, len(info.Deps))
	for _, dep := range info.Deps {
		if dep == nil {
			continue
		}
		module := dep
		if dep.Replace != nil {
			module = dep.Replace
			if module.Version == "" {
				continue
			}
		}
		if module.Path != "" && jarvisintel.VersionInRange(module.Version, "= "+module.Version) {
			byPath[module.Path] = module.Version
		}
	}
	modules := make([]jarvisintel.Module, 0, len(byPath))
	for path, version := range byPath {
		modules = append(modules, jarvisintel.Module{Path: path, Version: version})
	}
	sort.Slice(modules, func(i, j int) bool { return modules[i].Path < modules[j].Path })
	return modules
}

func modulesFromGoMod(root string) ([]jarvisintel.Module, error) {
	dir, err := filepath.Abs(root)
	if err != nil {
		return nil, err
	}
	for {
		manifest, openErr := os.Open(filepath.Join(dir, "go.mod"))
		if openErr == nil {
			modules, parseErr := jarvisintel.ParseGoMod(manifest)
			closeErr := manifest.Close()
			if parseErr != nil {
				return nil, parseErr
			}
			if closeErr != nil {
				return nil, closeErr
			}
			return modules, nil
		}
		if !os.IsNotExist(openErr) {
			return nil, openErr
		}
		parent := filepath.Dir(dir)
		if parent == dir {
			return []jarvisintel.Module{}, nil
		}
		dir = parent
	}
}
