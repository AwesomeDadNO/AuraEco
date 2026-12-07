package auraconnect

import (
	"encoding/json"
	"net/http"
	"strings"
)

// MainProfile is the default primary household profile ID.
const MainProfile = "p_admin"

// AuraSnapshot is the 1-to-1 ecosystem snapshot contract matching Kotlin's AuraSnapshot.kt.
type AuraSnapshot struct {
	SchemaVersion  int                        `json:"schemaVersion"`
	SnapshotID     string                     `json:"snapshotId"`
	CreatedAt      int64                      `json:"createdAt"`
	SourceApp      string                     `json:"sourceApp"`
	SourceDeviceID string                     `json:"sourceDeviceId"`
	Core           CoreBundle                 `json:"core"`
	Modules        map[string]json.RawMessage `json:"modules"`
}

type CoreBundle struct {
	ActiveProfileID   string              `json:"activeProfileId"`
	Profiles          []AuraProfile       `json:"profiles"`
	PairedCore        *PairedCoreInfo     `json:"pairedCore,omitempty"`
	TrustedPeers      []TrustedPeerDevice `json:"trustedPeers"`
	GlobalPreferences GlobalPreferences   `json:"globalPreferences"`
}

type AuraProfile struct {
	ID                 string             `json:"id"`
	Name               string             `json:"name"`
	Role               string             `json:"role"` // ADMIN, MEMBER, GUEST
	AvatarKey          *string            `json:"avatarKey,omitempty"`
	CustomAvatarBase64 *string            `json:"customAvatarBase64,omitempty"`
	UpdatedAt          int64              `json:"updatedAt"`
	Credentials        ProfileCredentials `json:"credentials"`
}

type ProfileCredentials struct {
	DeezerArl           *string `json:"deezerArl,omitempty"`
	SpotifyRefreshToken *string `json:"spotifyRefreshToken,omitempty"`
	TorboxAPIKey        *string `json:"torboxApiKey,omitempty"`
	SimklToken          *string `json:"simklToken,omitempty"`
	UpdatedAt           int64   `json:"updatedAt"`
}

type PairedCoreInfo struct {
	CoreDeviceID           string  `json:"coreDeviceId"`
	CoreName               string  `json:"coreName"`
	LanURL                 string  `json:"lanUrl"`
	TailscaleURL           *string `json:"tailscaleUrl,omitempty"`
	ClientPrivateKeyBase64 string  `json:"clientPrivateKeyBase64"`
	CorePublicKeyBase64    string  `json:"corePublicKeyBase64"`
	TLSCertFingerprint     *string `json:"tlsCertFingerprint,omitempty"`
}

type TrustedPeerDevice struct {
	DeviceID           string `json:"deviceId"`
	Name               string `json:"name"`
	Platform           string `json:"platform"`
	SharedSecretBase64 string `json:"sharedSecretBase64"`
	Host               string `json:"host,omitempty"`
	Port               int    `json:"port,omitempty"`
}

type GlobalPreferences struct {
	ThemeID                string `json:"themeId"`
	Language               string `json:"language"`
	ScreensaverIdleSeconds int    `json:"screensaverIdleSeconds"`
	UpdatedAt              int64  `json:"updatedAt"`
}

// Envelope is the single message envelope routed across AuraConnect.
type Envelope struct {
	guardedProfile string
	ID             string          `json:"id"`
	Timestamp      int64           `json:"timestamp"`
	SenderID       string          `json:"senderId"`
	TargetID       string          `json:"targetId"` // "core", "broadcast", or specific deviceId
	Module         string          `json:"module"`   // "sync", "play", "remote", "backup", "music", "media", "home", "sports"
	Action         string          `json:"action"`   // e.g. "snapshotUpdated", "cast", "command", "sceneTrigger"
	Payload        json.RawMessage `json:"payload"`
	ReplyTo        *string         `json:"replyTo,omitempty"`
}

// CanonicalProfile maps default/main aliases onto MainProfile.
func CanonicalProfile(id string) string {
	clean := strings.TrimSpace(id)
	if clean == "" || clean == "default" || clean == "main" {
		return MainProfile
	}
	return clean
}

// AllowsProfile reports whether a device's granted profile list permits access to target.
func AllowsProfile(granted []string, target string) bool {
	want := CanonicalProfile(target)
	for _, g := range granted {
		if g == "*" || CanonicalProfile(g) == want {
			return true
		}
	}
	return false
}

// SelectProfile resolves the requested profile from X-Profile-ID or query string against a device's grants.
func SelectProfile(r *http.Request, granted []string, isAdmin bool) (string, int) {
	reqID := strings.TrimSpace(r.Header.Get("X-Profile-ID"))
	if q := strings.TrimSpace(r.URL.Query().Get("profile_id")); q != "" {
		if reqID != "" && CanonicalProfile(reqID) != CanonicalProfile(q) {
			return "", http.StatusBadRequest
		}
		reqID = q
	}
	if reqID == "" {
		if isAdmin {
			return MainProfile, http.StatusOK
		}
		if len(granted) == 0 {
			return "", http.StatusForbidden
		}
		return CanonicalProfile(granted[0]), http.StatusOK
	}
	canonical := CanonicalProfile(reqID)
	if !isAdmin && !AllowsProfile(granted, canonical) {
		return "", http.StatusForbidden
	}
	return canonical, http.StatusOK
}
