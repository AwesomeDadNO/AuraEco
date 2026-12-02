package config

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"log"
	"reflect"
	"strings"
)

// Sealer encrypts the settings marked `secret:"true"` (tokens, keys, passwords) before they are written to
// config.json, and decrypts them when it is read. AuraGuard's vault is the one AuraCore uses.
type Sealer interface {
	SealString(plain, purpose string) (string, error)
	OpenString(sealed, purpose string) (string, error)
}

const sealedPrefix = "aura1:" // the vault's mark on an encrypted value

// eachSecret calls fn for every string field marked secret in v (a pointer), with its path ("Energy.TibberToken")
// as the purpose, so a value cannot be moved to another setting.
func eachSecret(v reflect.Value, path string, fn func(path string, s *string)) {
	switch v.Kind() {
	case reflect.Pointer:
		if !v.IsNil() {
			eachSecret(v.Elem(), path, fn)
		}
	case reflect.Struct:
		t := v.Type()
		for i := range t.NumField() {
			f := t.Field(i)
			if !f.IsExported() {
				continue
			}
			p := strings.TrimPrefix(path+"."+f.Name, ".")
			if f.Tag.Get("secret") == "true" && f.Type.Kind() == reflect.String {
				fn(p, v.Field(i).Addr().Interface().(*string))
				continue
			}
			eachSecret(v.Field(i), p, fn)
		}
	case reflect.Slice:
		for i := range v.Len() {
			eachSecret(v.Index(i), path+"[]", fn)
		}
	case reflect.Map:
		if v.Type().Elem().Kind() != reflect.Struct {
			return
		}
		for _, k := range v.MapKeys() {
			e := reflect.New(v.Type().Elem()).Elem()
			e.Set(v.MapIndex(k))
			eachSecret(e, path+"{}", fn)
			v.SetMapIndex(k, e)
		}
	}
}

// openSecrets decrypts the secret settings in place. One that cannot be decrypted (the key is gone) is kept as
// it is, so it is not lost if the key comes back, and logged.
func openSecrets(cfg *Config, s Sealer) {
	eachSecret(reflect.ValueOf(cfg), "", func(path string, v *string) {
		if !strings.HasPrefix(*v, sealedPrefix) {
			return
		}
		plain, err := s.OpenString(*v, "config:"+path)
		if err != nil {
			log.Printf("Settings: %s cannot be decrypted (%v); set it again", path, err)
			return
		}
		*v = plain
	})
}

// sealedCopy is cfg with its secrets encrypted, as it goes into config.json. cfg itself is not changed.
func sealedCopy(cfg Config, s Sealer) (Config, error) {
	b, err := json.Marshal(cfg) // a deep copy: nothing shared with the settings in memory
	if err != nil {
		return cfg, err
	}
	var out Config
	if err := json.Unmarshal(b, &out); err != nil {
		return cfg, err
	}
	var failed error
	eachSecret(reflect.ValueOf(&out), "", func(path string, v *string) {
		if *v == "" || strings.HasPrefix(*v, sealedPrefix) || failed != nil {
			return
		}
		sealed, err := s.SealString(*v, "config:"+path)
		if err != nil {
			failed = err
			return
		}
		*v = sealed
	})
	return out, failed
}

// hasPlainSecrets reports whether cfg, as read from disk, holds a secret that is not encrypted yet.
func hasPlainSecrets(cfg *Config) bool {
	found := false
	eachSecret(reflect.ValueOf(cfg), "", func(_ string, v *string) {
		if *v != "" && !strings.HasPrefix(*v, sealedPrefix) {
			found = true
		}
	})
	return found
}

// TokenHashPrefix marks an AuraSync token stored as its SHA-256 hash. The token is only ever compared, so
// AuraGuard keeps the hash, not the token: a copy of config.json gives nobody access.
const TokenHashPrefix = "sha256:"

// HashToken is how an AuraSync token is stored.
func HashToken(token string) string {
	sum := sha256.Sum256([]byte(token))
	return TokenHashPrefix + hex.EncodeToString(sum[:])
}

// hashSyncTokens replaces plain AuraSync tokens with their hashes, and reports whether there were any.
func hashSyncTokens(cfg *Config) bool {
	changed := false
	for tok, profile := range cfg.AuraSync.Tokens {
		if strings.HasPrefix(tok, TokenHashPrefix) {
			continue
		}
		delete(cfg.AuraSync.Tokens, tok)
		cfg.AuraSync.Tokens[HashToken(tok)] = profile
		changed = true
	}
	return changed
}
