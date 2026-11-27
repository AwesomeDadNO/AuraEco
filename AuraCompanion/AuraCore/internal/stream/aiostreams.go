// Package stream implements AIOStreams aggregator engine for AuraCore and AuraBox.
package stream

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/database"
)

// StreamItem represents a resolved stream option for AuraBox / AuraAmp.
type StreamItem struct {
	ID             string            `json:"id"`
	Title          string            `json:"title"`
	Quality        string            `json:"quality"` // 4K, 1080p, 720p, FLAC, MP3 320
	Source         string            `json:"source"`  // Torbox, Real-Debrid, Local, YouTube
	Format         string            `json:"format"`
	Size           int64             `json:"size,omitempty"`
	URL            string            `json:"url"`
	IsDebrid       bool              `json:"is_debrid"`
	IsDirect       bool              `json:"is_direct"`
	ProviderID     string            `json:"provider_id"`
	RequestHeaders map[string]string `json:"request_headers,omitempty"`
}

// Engine manages stream aggregation and device profile syncing.
type Engine struct {
	store   *config.Store
	db      *database.DB
	http    *http.Client
	runtime *Runtime
	mu      sync.RWMutex
}

func NewEngine(store *config.Store, db *database.DB, managed ...*Runtime) *Engine {
	var bundled *Runtime
	if len(managed) > 0 {
		bundled = managed[0]
	}
	return &Engine{
		store:   store,
		db:      db,
		runtime: bundled,
		http:    &http.Client{Timeout: 15 * time.Second, CheckRedirect: func(_ *http.Request, _ []*http.Request) error { return http.ErrUseLastResponse }},
	}
}

func (e *Engine) DB() *database.DB {
	return e.db
}

// ResolveStreams aggregates available stream sources for a media ID.
func (e *Engine) ResolveStreams(ctx context.Context, mediaID string, imdbIDs ...string) ([]StreamItem, error) {
	imdbID := ""
	if len(imdbIDs) > 0 {
		imdbID = strings.TrimSpace(imdbIDs[0])
	}
	return e.resolveStreams(ctx, mediaID, imdbID, "", "")
}

func (e *Engine) resolveStreams(ctx context.Context, mediaID, imdbID, preferredAudio, preferredSubtitles string) ([]StreamItem, error) {
	if e.db == nil {
		return nil, fmt.Errorf("AuraStreams storage is unavailable")
	}
	config, err := e.db.GetAIOConfig(ctx)
	if err != nil {
		return nil, fmt.Errorf("could not load AuraStreams settings: %w", err)
	}
	if !config.Enabled {
		return nil, fmt.Errorf("AuraStreams is disabled in AuraCore")
	}
	base := ""
	if e.runtime != nil {
		base = e.runtime.URL()
	}
	if base == "" {
		// Retain compatibility with older AuraCore installs while the bundled
		// runtime is not present in an existing package.
		base, err = normalizeAIOBase(config.UpstreamURL)
	}
	if err != nil || base == "" {
		// Fallback to direct Debrid stream provider links
		var localStreams []StreamItem
		cfg := e.store.Get()
		for id, acc := range cfg.Debrid {
			if acc.Enabled && acc.Token != "" {
				localStreams = append(localStreams, StreamItem{
					ID:         fmt.Sprintf("st_%s_%s", id, mediaID),
					Title:      fmt.Sprintf("AuraStream via %s", id),
					Quality:    "Best",
					Source:     id,
					Format:     "STREAM",
					URL:        fmt.Sprintf("/api/v1/stream/%s?provider=%s", mediaID, id),
					IsDebrid:   true,
					IsDirect:   true,
					ProviderID: id,
				})
			}
		}
		if len(localStreams) > 0 {
			return localStreams, nil
		}
		if strings.TrimSpace(config.UpstreamURL) == "" {
			return nil, fmt.Errorf("AuraCore-admin must configure the AIOStreams server URL in the AuraCore web dashboard")
		}
		return nil, fmt.Errorf("AuraCore-admin configured an invalid AIOStreams server URL; check the AuraCore web dashboard")
	}
	accounts, err := e.db.GetDebridAccounts(ctx)
	if err != nil {
		return nil, fmt.Errorf("could not load Debrid provider settings: %w", err)
	}
	userdata, err := buildUserData(config.UpstreamUserData, config.EnabledScrapers, accounts, preferredAudio, preferredSubtitles)
	if err != nil {
		return nil, err
	}
	resource, id, err := parseMediaID(mediaID, imdbID)
	if err != nil {
		return nil, err
	}

	query := url.Values{}
	query.Set("type", resource)
	query.Set("id", id)
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, base+"/api/v1/search?"+query.Encode(), nil)
	if err != nil {
		return nil, fmt.Errorf("could not create AIOStreams search request: %w", err)
	}
	req.Header.Set("Accept", "application/json")
	req.Header.Set("x-aiostreams-user-data", userdata)

	e.mu.RLock()
	client := e.http
	e.mu.RUnlock()
	response, err := client.Do(req)
	if err != nil {
		return nil, fmt.Errorf("AIOStreams search failed: %w", err)
	}
	defer response.Body.Close()
	body, err := io.ReadAll(io.LimitReader(response.Body, 4<<20))
	if err != nil {
		return nil, fmt.Errorf("could not read AIOStreams response: %w", err)
	}
	if response.StatusCode < 200 || response.StatusCode >= 300 {
		return nil, fmt.Errorf("AIOStreams search returned HTTP %d", response.StatusCode)
	}
	var result struct {
		Success bool `json:"success"`
		Error   *struct {
			Message string `json:"message"`
		} `json:"error"`
		Data *struct {
			Results []struct {
				URL            string            `json:"url"`
				Filename       string            `json:"filename"`
				FolderName     string            `json:"folderName"`
				Service        string            `json:"service"`
				Addon          string            `json:"addon"`
				Indexer        string            `json:"indexer"`
				Size           int64             `json:"size"`
				RequestHeaders map[string]string `json:"requestHeaders"`
			} `json:"results"`
		} `json:"data"`
	}
	if err := json.Unmarshal(body, &result); err != nil {
		return nil, fmt.Errorf("AIOStreams returned invalid search data: %w", err)
	}
	if !result.Success {
		if result.Error != nil && strings.TrimSpace(result.Error.Message) != "" {
			return nil, fmt.Errorf("AIOStreams: %s", strings.TrimSpace(result.Error.Message))
		}
		return nil, fmt.Errorf("AIOStreams could not search for this title")
	}
	if result.Data == nil {
		return nil, fmt.Errorf("AIOStreams returned no search data")
	}

	streams := make([]StreamItem, 0, len(result.Data.Results))
	seen := map[string]bool{}
	for i, item := range result.Data.Results {
		streamURL := strings.TrimSpace(item.URL)
		parsed, parseErr := url.ParseRequestURI(streamURL)
		if parseErr != nil || parsed == nil || (parsed.Scheme != "http" && parsed.Scheme != "https") || parsed.Host == "" || parsed.User != nil {
			continue
		}
		if config.FilterDupes && seen[streamURL] {
			continue
		}
		seen[streamURL] = true
		title := strings.TrimSpace(item.Filename)
		if title == "" {
			title = strings.TrimSpace(item.FolderName)
		}
		if title == "" {
			title = strings.TrimSpace(item.Addon)
		}
		if title == "" {
			title = fmt.Sprintf("Stream %d", i+1)
		}
		source := strings.TrimSpace(item.Service)
		if source == "" {
			source = strings.TrimSpace(item.Addon)
		}
		if source == "" {
			source = strings.TrimSpace(item.Indexer)
		}
		if source == "" {
			source = "AIOStreams"
		}
		streams = append(streams, StreamItem{
			ID: fmt.Sprintf("aio_%d", i+1), Title: title, Quality: "STREAM", Source: source,
			Format: "STREAM", Size: item.Size, URL: streamURL, IsDebrid: item.Service != "",
			IsDirect: true, ProviderID: source, RequestHeaders: sanitizeHeaders(item.RequestHeaders),
		})
		if len(streams) == 60 {
			break
		}
	}
	if len(streams) == 0 {
		return nil, nil
	}
	return streams, nil
}

var ErrRestricted = fmt.Errorf("innholdet er aldersbegrenset for denne profilen")

// ResolveStreamsForProfile aggregates streams applying user profile restrictions & preferences.
func (e *Engine) ResolveStreamsForProfile(ctx context.Context, mediaID string, profileID string, imdbIDs ...string) ([]StreamItem, error) {
	return e.ResolveStreamsForProfileWithPreferences(ctx, mediaID, profileID, "", "", imdbIDs...)
}

// ResolveStreamsForProfileWithPreferences applies the active AuraBox playback
// language defaults unless this profile has explicit AuraStreams preferences.
func (e *Engine) ResolveStreamsForProfileWithPreferences(ctx context.Context, mediaID string, profileID, deviceAudio, deviceSubtitles string, imdbIDs ...string) ([]StreamItem, error) {
	if e.db == nil {
		return nil, fmt.Errorf("AuraStreams storage is unavailable")
	}
	if profileID != "" && e.db != nil {
		rules, err := e.db.GetProfileTMDBRules(ctx, profileID)
		if err == nil && rules != nil {
			profiles, _ := e.db.GetUserProfiles(ctx)
			isKids := false
			for _, p := range profiles {
				if p.ProfileID == profileID && p.IsKids {
					isKids = true
					break
				}
			}
			if isKids && isAdultMedia(mediaID) {
				return nil, ErrRestricted
			}
		}
	}

	config, err := e.db.GetAIOConfig(ctx)
	if err != nil {
		return nil, fmt.Errorf("could not load AuraStreams settings: %w", err)
	}
	preferredAudio, preferredSubtitles := config.PreferredAudio, config.PreferredSubtitles
	if profileID != "" {
		prefs, prefsErr := e.db.GetProfileAIOPrefs(ctx, profileID)
		if prefsErr == nil && prefs != nil && prefs.UseCustom {
			preferredAudio, preferredSubtitles = prefs.PreferredAudio, prefs.PreferredSubtitles
		} else {
			if strings.TrimSpace(deviceAudio) != "" {
				preferredAudio = deviceAudio
			}
			if strings.TrimSpace(deviceSubtitles) != "" {
				preferredSubtitles = deviceSubtitles
			}
		}
	} else {
		if strings.TrimSpace(deviceAudio) != "" {
			preferredAudio = deviceAudio
		}
		if strings.TrimSpace(deviceSubtitles) != "" {
			preferredSubtitles = deviceSubtitles
		}
	}
	imdbID := ""
	if len(imdbIDs) > 0 {
		imdbID = strings.TrimSpace(imdbIDs[0])
	}
	streams, err := e.resolveStreams(ctx, mediaID, imdbID, preferredAudio, preferredSubtitles)
	if err != nil {
		return nil, err
	}

	if profileID != "" && e.db != nil {
		prefs, err := e.db.GetProfileAIOPrefs(ctx, profileID)
		if err == nil && prefs != nil && prefs.UseCustom && prefs.MaxResolution != "any" {
			streams = filterByResolution(streams, prefs.MaxResolution)
		}
	}

	return streams, nil
}

func isAdultMedia(mediaID string) bool {
	lower := strings.ToLower(mediaID)
	return strings.Contains(lower, "adult") || strings.Contains(lower, "xxx")
}

func filterByResolution(streams []StreamItem, maxRes string) []StreamItem {
	filtered := make([]StreamItem, 0, len(streams))
	for _, s := range streams {
		titleUpper := strings.ToUpper(s.Title)
		if maxRes == "1080p" && strings.Contains(titleUpper, "4K") {
			continue
		}
		if maxRes == "720p" && (strings.Contains(titleUpper, "4K") || strings.Contains(titleUpper, "1080P")) {
			continue
		}
		filtered = append(filtered, s)
	}
	if len(filtered) == 0 {
		return streams
	}
	return filtered
}

func normalizeAIOBase(raw string) (string, error) {
	raw = strings.TrimRight(strings.TrimSpace(raw), "/")
	if raw == "" {
		return "", nil
	}
	u, err := url.Parse(raw)
	if err != nil || u == nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" {
		return "", fmt.Errorf("configure a valid AIOStreams server URL in AuraStreams settings")
	}
	if strings.HasSuffix(u.Path, "/api/v1") {
		u.Path = strings.TrimSuffix(u.Path, "/api/v1")
	}
	return strings.TrimRight(u.String(), "/"), nil
}

func buildUserData(raw string, enabledScrapers []string, accounts []database.DebridDBAccount, preferredAudio, preferredSubtitles string) (string, error) {
	raw = strings.TrimSpace(raw)
	var decoded []byte
	if raw == "" {
		var err error
		decoded, err = json.Marshal(defaultUserData(enabledScrapers))
		if err != nil {
			return "", fmt.Errorf("could not create AuraStreams defaults: %w", err)
		}
	} else if strings.HasPrefix(raw, "{") {
		decoded = []byte(raw)
	} else {
		var err error
		decoded, err = base64.StdEncoding.DecodeString(raw)
		if err != nil {
			decoded, err = base64.RawStdEncoding.DecodeString(raw)
		}
		if err != nil {
			return "", fmt.Errorf("AIOStreams user data must be exported JSON or base64-encoded JSON")
		}
	}
	var object map[string]any
	if err := json.Unmarshal(decoded, &object); err != nil || len(object) == 0 {
		return "", fmt.Errorf("AIOStreams user data must contain a valid JSON object")
	}
	if err := mergeProviderCredentials(object, accounts); err != nil {
		return "", err
	}
	mergeEnabledScrapers(object, enabledScrapers)
	applyPreferredLanguages(object, preferredAudio, preferredSubtitles)
	merged, err := json.Marshal(object)
	if err != nil {
		return "", fmt.Errorf("could not prepare AIOStreams user data: %w", err)
	}
	return base64.StdEncoding.EncodeToString(merged), nil
}

func applyPreferredLanguages(userData map[string]any, audio, subtitles string) {
	if language := normalizePreferredLanguage(audio); language != "" {
		prependPreference(userData, "preferredLanguages", language)
		prioritizeLanguageSort(userData)
	}
	if language := normalizePreferredLanguage(subtitles); language != "" {
		prependPreference(userData, "preferredSubtitles", language)
	}
}

func normalizePreferredLanguage(value string) string {
	switch strings.ToLower(strings.TrimSpace(value)) {
	case "", "any", "off", "false", "none":
		return ""
	case "original", "original language":
		return "Original"
	case "en", "eng", "english":
		return "English"
	case "no", "nb", "nn", "nor", "norwegian", "norsk":
		return "Norwegian"
	case "ru", "rus", "russian":
		return "Russian"
	default:
		return ""
	}
}

func prependPreference(userData map[string]any, key, preferred string) {
	items, _ := userData[key].([]any)
	merged := make([]any, 0, len(items)+1)
	merged = append(merged, preferred)
	for _, item := range items {
		value, ok := item.(string)
		if ok && strings.EqualFold(strings.TrimSpace(value), preferred) {
			continue
		}
		merged = append(merged, item)
	}
	userData[key] = merged
}

func prioritizeLanguageSort(userData map[string]any) {
	sortCriteria, _ := userData["sortCriteria"].(map[string]any)
	if sortCriteria == nil {
		sortCriteria = map[string]any{}
		userData["sortCriteria"] = sortCriteria
	}
	global, _ := sortCriteria["global"].([]any)
	ordered := make([]any, 0, len(global)+1)
	ordered = append(ordered, map[string]any{"key": "language", "direction": "desc"})
	for _, item := range global {
		row, ok := item.(map[string]any)
		if ok && strings.EqualFold(fmt.Sprint(row["key"]), "language") {
			continue
		}
		ordered = append(ordered, item)
	}
	sortCriteria["global"] = ordered
}

// defaultUserData is the small, safe AuraStreams configuration used until the
// AuraCore administrator changes provider and built-in settings. AIOStreams
// supplies the defaults for each preset's options.
func defaultUserData(enabledScrapers []string) map[string]any {
	selected := make(map[string]bool, len(enabledScrapers))
	for _, id := range enabledScrapers {
		selected[strings.ToLower(strings.TrimSpace(id))] = true
	}
	aliases := []struct {
		key    string
		typeID string
		name   string
	}{
		{key: "torrentio", typeID: "torrentio", name: "Torrentio"},
		{key: "comet", typeID: "comet", name: "Comet"},
		{key: "mediafusion", typeID: "mediafusion", name: "MediaFusion"},
		{key: "knaben", typeID: "knaben", name: "Knaben"},
		// Preserve legacy toggles while creating the corresponding supported preset.
		{key: "annatar", typeID: "torrentio", name: "Torrentio"},
		{key: "knightcrawler", typeID: "comet", name: "Comet"},
	}
	seen := map[string]bool{}
	presets := make([]any, 0, len(aliases))
	for _, preset := range aliases {
		if !selected[preset.key] || seen[preset.typeID] {
			continue
		}
		seen[preset.typeID] = true
		presets = append(presets, map[string]any{
			"type": preset.typeID, "instanceId": "aura-" + preset.typeID, "enabled": true,
			// AIOStreams validates this required option for every preset.
			"options": map[string]any{"name": preset.name},
		})
	}
	return map[string]any{
		"presets":      presets,
		"services":     []any{},
		"sortCriteria": map[string]any{"global": []any{map[string]any{"key": "quality", "direction": "desc"}}},
		"formatter":    map[string]any{"id": "prism"},
	}
}

func mergeProviderCredentials(userData map[string]any, accounts []database.DebridDBAccount) error {
	configured := make(map[string]database.DebridDBAccount, len(accounts))
	for _, account := range accounts {
		configured[account.ProviderID] = account
	}
	services, _ := userData["services"].([]any)
	result := make([]any, 0, len(services)+4)
	managed := map[string]bool{"torbox": true, "realdebrid": true, "alldebrid": true, "premiumize": true}
	seen := make(map[string]bool, len(services))
	for _, raw := range services {
		service, ok := raw.(map[string]any)
		if !ok {
			continue
		}
		id, _ := service["id"].(string)
		if !managed[id] {
			result = append(result, service)
			continue
		}
		seen[id] = true
		if account, ok := configured[id]; ok {
			service["enabled"] = account.Enabled
			if account.Enabled && strings.TrimSpace(account.APIKey) != "" {
				credentials, _ := service["credentials"].(map[string]any)
				if credentials == nil {
					credentials = map[string]any{}
					service["credentials"] = credentials
				}
				credentials["apiKey"] = strings.TrimSpace(account.APIKey)
			}
		}
		result = append(result, service)
	}
	for id, account := range configured {
		if !managed[id] || seen[id] || !account.Enabled || strings.TrimSpace(account.APIKey) == "" {
			continue
		}
		result = append(result, map[string]any{"id": id, "enabled": true, "credentials": map[string]any{"apiKey": strings.TrimSpace(account.APIKey)}})
	}
	userData["services"] = result
	return nil
}

func mergeEnabledScrapers(userData map[string]any, enabledScrapers []string) {
	selected := make(map[string]bool, len(enabledScrapers))
	for _, id := range enabledScrapers {
		selected[strings.ToLower(strings.TrimSpace(id))] = true
	}
	known := map[string]bool{"torrentio": true, "knightcrawler": true, "comet": true, "annatar": true, "mediafusion": true, "knaben": true, "prowlarr": true}
	presets, ok := userData["presets"].([]any)
	if !ok {
		return
	}
	for _, raw := range presets {
		preset, ok := raw.(map[string]any)
		if !ok {
			continue
		}
		typ, _ := preset["type"].(string)
		typ = strings.ToLower(strings.TrimSpace(typ))
		if known[typ] {
			preset["enabled"] = selected[typ]
		}
	}
}

func parseMediaID(mediaID string, imdbID string) (resource, upstreamID string, err error) {
	imdbID = validIMDbID(imdbID)
	parts := strings.Split(mediaID, ":")
	if len(parts) == 3 && parts[0] == "tmdb" && parts[1] == "movie" {
		if _, parseErr := strconv.Atoi(parts[2]); parseErr == nil {
			if imdbID != "" {
				return "movie", imdbID, nil
			}
			return "movie", "tmdb:" + parts[2], nil
		}
	}
	if len(parts) == 4 && parts[0] == "tmdb" && parts[1] == "tv" {
		id, idErr := strconv.Atoi(parts[2])
		season, episode, episodeErr := 0, 0, error(nil)
		if strings.HasPrefix(parts[3], "s") && strings.Contains(parts[3], "e") {
			indices := strings.SplitN(strings.TrimPrefix(parts[3], "s"), "e", 2)
			if len(indices) == 2 {
				season, episodeErr = strconv.Atoi(indices[0])
				if episodeErr == nil {
					episode, episodeErr = strconv.Atoi(indices[1])
				}
			}
		} else {
			episodeErr = fmt.Errorf("invalid episode id")
		}
		if idErr == nil && episodeErr == nil && id > 0 && season > 0 && episode > 0 {
			if imdbID != "" {
				return "series", fmt.Sprintf("%s:%d:%d", imdbID, season, episode), nil
			}
			return "series", fmt.Sprintf("tmdb:%d:%d:%d", id, season, episode), nil
		}
	}
	return "", "", fmt.Errorf("unsupported AuraStreams media ID %q", mediaID)
}

func validIMDbID(raw string) string {
	if len(raw) < 4 || len(raw) > 12 || !strings.HasPrefix(raw, "tt") {
		return ""
	}
	for _, digit := range raw[2:] {
		if digit < '0' || digit > '9' {
			return ""
		}
	}
	return raw
}

func sanitizeHeaders(input map[string]string) map[string]string {
	out := map[string]string{}
	for key, value := range input {
		key, value = strings.TrimSpace(key), strings.TrimSpace(value)
		if key == "" || value == "" || strings.ContainsAny(key+value, "\r\n") || strings.EqualFold(key, "Host") {
			continue
		}
		out[key] = value
	}
	return out
}

// GetDeviceSyncProfile generates the AIOStreams sync manifest for a newly paired device.
func (e *Engine) GetDeviceSyncProfile(ctx context.Context, deviceID string) (map[string]any, error) {
	cfg := e.store.Get()
	dev, ok := cfg.Devices[deviceID]
	if !ok {
		dev = config.Device{
			ID:          deviceID,
			Name:        "Aura Device",
			CanStream:   true,
			CanDownload: true,
		}
	}

	aioCfg := &database.AIOConfigDB{}
	if e.db != nil {
		aioCfg, _ = e.db.GetAIOConfig(ctx)
	}

	debridList := []database.DebridDBAccount{}
	if e.db != nil {
		debridList, _ = e.db.GetDebridAccounts(ctx)
	}

	activeDebrid := []string{}
	for _, acc := range debridList {
		if acc.Enabled && acc.APIKey != "" {
			activeDebrid = append(activeDebrid, acc.ProviderID)
		}
	}
	for id, acc := range cfg.Debrid {
		if acc.Enabled && acc.Token != "" {
			dup := false
			for _, d := range activeDebrid {
				if d == id {
					dup = true
					break
				}
			}
			if !dup {
				activeDebrid = append(activeDebrid, id)
			}
		}
	}

	return map[string]any{
		"server_id":       cfg.ServerID,
		"server_name":     cfg.ServerName,
		"device_id":       dev.ID,
		"aiostreams":      publicAIOConfig(aioCfg),
		"debrid_services": activeDebrid,
		"can_stream":      dev.CanStream,
		"can_download":    dev.CanDownload,
	}, nil
}

func publicAIOConfig(cfg *database.AIOConfigDB) map[string]any {
	if cfg == nil {
		return map[string]any{}
	}
	return map[string]any{
		"enabled":                cfg.Enabled,
		"sync_on_pairing":        cfg.SyncOnPairing,
		"max_resolution":         cfg.MaxResolution,
		"preferred_audio":        cfg.PreferredAudio,
		"preferred_subtitles":    cfg.PreferredSubtitles,
		"enabled_scrapers":       cfg.EnabledScrapers,
		"sorter_keys":            cfg.SorterKeys,
		"filter_dupes":           cfg.FilterDupes,
		"has_upstream_url":       strings.TrimSpace(cfg.UpstreamURL) != "",
		"has_upstream_user_data": strings.TrimSpace(cfg.UpstreamUserData) != "",
		"updated_at":             cfg.UpdatedAt,
	}
}
