// Package signurl makes and checks signed links (stream, cover, poster) that Aura apps and players can open
// without an Authorization header. A link is bound to one paired device and expires.
package signurl

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"fmt"
	"hash"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

// TTL is how long a signed link works at least.
const TTL = 24 * time.Hour

// Signer signs paths for one device and expiry. It is not safe for concurrent use.
type Signer struct {
	mac  hash.Hash
	tail string
	dev  string
	exp  int64
}

func New(secret, deviceID string, exp int64) *Signer {
	return &Signer{
		mac:  hmac.New(sha256.New, []byte(secret)),
		dev:  deviceID,
		exp:  exp,
		tail: "?d=" + url.QueryEscape(deviceID) + "&e=" + strconv.FormatInt(exp, 10) + "&s=",
	}
}

// Sum is the signature of path.
func (g *Signer) Sum(path string) string {
	g.mac.Reset()
	fmt.Fprintf(g.mac, "%s\n%s\n%d", path, g.dev, g.exp)
	var b [32]byte
	return base64.RawURLEncoding.EncodeToString(g.mac.Sum(b[:0])[:18])
}

// URL is path with the signature appended.
func (g *Signer) URL(path string) string { return path + g.tail + g.Sum(path) }

// Expiry is a whole hour at least TTL from now, so links made within the same hour are identical (cacheable).
func Expiry() int64 { return time.Now().Add(TTL).Truncate(time.Hour).Add(time.Hour).Unix() }

// Secret returns the server's signing secret, making it the first time.
func Secret(store *config.Store) string {
	if s := store.Get().URLSecret; s != "" {
		return s
	}
	c, err := store.Update(func(c *config.Config) error {
		if c.URLSecret == "" {
			var b [32]byte
			if _, err := rand.Read(b[:]); err != nil {
				return err
			}
			c.URLSecret = base64.RawURLEncoding.EncodeToString(b[:])
		}
		return nil
	})
	if err != nil {
		return ""
	}
	return c.URLSecret
}

// For signs links for the device behind a request ("admin" for the admin page).
func For(store *config.Store, deviceID string) *Signer {
	return New(Secret(store), deviceID, Expiry())
}

// Verify checks a signed request and returns the device it was signed for.
func Verify(store *config.Store, r *http.Request) (config.Device, bool) {
	q := r.URL.Query()
	d, sig := q.Get("d"), q.Get("s")
	exp, err := strconv.ParseInt(q.Get("e"), 10, 64)
	if d == "" || sig == "" || err != nil || time.Now().Unix() > exp {
		return config.Device{}, false
	}
	cfg := store.Get()
	if cfg.URLSecret == "" || !hmac.Equal([]byte(sig), []byte(New(cfg.URLSecret, d, exp).Sum(r.URL.Path))) {
		return config.Device{}, false
	}
	if d == "admin" {
		return config.Device{ID: "admin", Name: "Admin", CanStream: true}, true
	}
	dev, ok := cfg.Devices[d]
	return dev, ok
}

// GuardedLibraryURL creates a link that is valid only on AuraGuard transport.
func (g *Signer) GuardedLibraryURL(path string) string {
	return path + "?e=" + strconv.FormatInt(g.exp, 10) + "&ag=" + g.Sum("AuraGuard library v1 "+path)
}

// VerifyGuardedLibrary checks a link against the device already authenticated by AuraGuard.
func VerifyGuardedLibrary(store *config.Store, r *http.Request, deviceID string) bool {
	query := r.URL.Query()
	exp, err := strconv.ParseInt(query.Get("e"), 10, 64)
	secret := store.Get().URLSecret
	if err != nil || time.Now().Unix() > exp || secret == "" || deviceID == "" {
		return false
	}
	path := strings.Replace(r.URL.Path, "/api/v1/library/", "/api/library/", 1)
	expected := New(secret, deviceID, exp).Sum("AuraGuard library v1 " + path)
	return hmac.Equal([]byte(query.Get("ag")), []byte(expected))
}
