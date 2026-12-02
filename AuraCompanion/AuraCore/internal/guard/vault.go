package guard

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"encoding/base64"
	"errors"
	"strings"
)

// sealPrefix marks a value the vault encrypted, so stored data can hold both (old values are read as they
// are and encrypted the next time they are saved).
const sealPrefix = "aura1:"

// Vault encrypts and decrypts with AuraCore's own key (AES-256-GCM). Each value is bound to its purpose (the
// setting it belongs to, "event" for the event log), so an encrypted value cannot be moved somewhere else.
type Vault struct {
	aead cipher.AEAD
	key  []byte
}

// NewVault uses a 32-byte key.
func NewVault(key []byte) (*Vault, error) {
	if len(key) != 32 {
		return nil, errors.New("the AuraGuard key must be 32 bytes")
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	aead, err := cipher.NewGCM(block)
	if err != nil {
		return nil, err
	}
	return &Vault{aead: aead, key: append([]byte(nil), key...)}, nil
}

// IsSealed reports whether s is a value the vault encrypted.
func IsSealed(s string) bool { return strings.HasPrefix(s, sealPrefix) }

// Seal encrypts plain for purpose.
func (v *Vault) Seal(plain []byte, purpose string) string {
	nonce := make([]byte, v.aead.NonceSize())
	if _, err := rand.Read(nonce); err != nil {
		panic("guard: no randomness: " + err.Error()) // the operating system is broken; nothing is safe
	}
	return sealPrefix + base64.RawStdEncoding.EncodeToString(v.aead.Seal(nonce, nonce, plain, []byte(purpose)))
}

// Open decrypts a value Seal made for the same purpose.
func (v *Vault) Open(sealed, purpose string) ([]byte, error) {
	if !IsSealed(sealed) {
		return nil, errors.New("not an encrypted value")
	}
	b, err := base64.RawStdEncoding.DecodeString(sealed[len(sealPrefix):])
	n := v.aead.NonceSize()
	if err != nil || len(b) < n+v.aead.Overhead() {
		return nil, errors.New("damaged encrypted value")
	}
	plain, err := v.aead.Open(nil, b[:n], b[n:], []byte(purpose))
	if err != nil {
		return nil, errors.New("cannot decrypt: another key, or damaged")
	}
	return plain, nil
}

// SealString and OpenString are Seal and Open for text (the settings use them).
func (v *Vault) SealString(plain, purpose string) (string, error) {
	return v.Seal([]byte(plain), purpose), nil
}

func (v *Vault) OpenString(sealed, purpose string) (string, error) {
	b, err := v.Open(sealed, purpose)
	return string(b), err
}

// KeyFileForBackup is the key as a key file that works on any machine (not tied to this one), for the
// password-protected backup: a restored server must be able to read what this one encrypted.
func (v *Vault) KeyFileForBackup() []byte {
	b, _ := encodeKeyFile(v.key, wrapNone, v.key)
	return b
}

// SealBytes is Seal for large binary values (photos): nonce and ciphertext as raw bytes, without the text
// prefix and base64 that settings use.
func (v *Vault) SealBytes(plain []byte, purpose string) []byte {
	nonce := make([]byte, v.aead.NonceSize(), v.aead.NonceSize()+len(plain)+v.aead.Overhead())
	if _, err := rand.Read(nonce); err != nil {
		panic("guard: no randomness: " + err.Error())
	}
	return v.aead.Seal(nonce, nonce, plain, []byte(purpose))
}

// OpenBytes decrypts what SealBytes made for the same purpose.
func (v *Vault) OpenBytes(sealed []byte, purpose string) ([]byte, error) {
	n := v.aead.NonceSize()
	if len(sealed) < n+v.aead.Overhead() {
		return nil, errors.New("damaged encrypted value")
	}
	plain, err := v.aead.Open(nil, sealed[:n], sealed[n:], []byte(purpose))
	if err != nil {
		return nil, errors.New("cannot decrypt: another key, or damaged")
	}
	return plain, nil
}
