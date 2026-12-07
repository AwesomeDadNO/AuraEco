package auth

// Two-factor login with an authenticator app (TOTP, RFC 6238: HMAC-SHA1, 6 digits, 30 seconds), and one-time
// recovery codes for when the phone is lost.

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha1"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base32"
	"encoding/binary"
	"encoding/hex"
	"fmt"
	"strings"
	"time"
)

const totpPeriod = 30

var b32 = base32.StdEncoding.WithPadding(base32.NoPadding)

// NewTOTPSecret returns a new random secret, base32 as authenticator apps take it.
func NewTOTPSecret() string {
	var b [20]byte
	_, _ = rand.Read(b[:])
	return b32.EncodeToString(b[:])
}

// TOTPCode is the 6-digit code for secret at counter (the 30-second step since 1970).
func TOTPCode(secret string, counter int64) (string, error) {
	key, err := b32.DecodeString(strings.ToUpper(strings.ReplaceAll(secret, " ", "")))
	if err != nil || len(key) == 0 {
		return "", fmt.Errorf("bad TOTP secret")
	}
	return totpFromKey(key, counter), nil
}

func totpFromKey(key []byte, counter int64) string {
	var msg [8]byte
	binary.BigEndian.PutUint64(msg[:], uint64(counter))
	m := hmac.New(sha1.New, key)
	m.Write(msg[:])
	sum := m.Sum(nil)
	off := sum[len(sum)-1] & 0x0f
	bin := binary.BigEndian.Uint32(sum[off:off+4]) & 0x7fffffff
	return fmt.Sprintf("%06d", bin%1_000_000)
}

// TOTPCounter is the step now falls in.
func TOTPCounter(now time.Time) int64 { return now.Unix() / totpPeriod }

// VerifyTOTP checks code against the steps around now (one before and one after, for clocks a little off). It
// returns the step that matched, so the caller can refuse the same code twice.
func VerifyTOTP(secret, code string, now time.Time) (int64, bool) {
	code = strings.TrimSpace(strings.ReplaceAll(code, " ", ""))
	if len(code) != 6 {
		return 0, false
	}
	c := TOTPCounter(now)
	for _, step := range []int64{c, c - 1, c + 1} {
		want, err := TOTPCode(secret, step)
		if err != nil {
			return 0, false
		}
		if subtle.ConstantTimeCompare([]byte(want), []byte(code)) == 1 {
			return step, true
		}
	}
	return 0, false
}

// NewRecoveryCodes returns n one-time codes to show the admin once ("ABCDE-FGHJK"), and their hashes to keep.
func NewRecoveryCodes(n int) (codes, hashes []string) {
	const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // no 0/O, 1/I
	for range n {
		var b [10]byte
		_, _ = rand.Read(b[:])
		var sb strings.Builder
		for i, x := range b {
			if i == 5 {
				sb.WriteByte('-')
			}
			sb.WriteByte(alphabet[int(x)%len(alphabet)])
		}
		codes = append(codes, sb.String())
		hashes = append(hashes, HashRecoveryCode(sb.String()))
	}
	return codes, hashes
}

// HashRecoveryCode is how a recovery code is kept: typed with or without the dash, any case.
func HashRecoveryCode(code string) string {
	norm := strings.ToUpper(strings.NewReplacer("-", "", " ", "").Replace(strings.TrimSpace(code)))
	sum := sha256.Sum256([]byte("aura-recovery:" + norm))
	return hex.EncodeToString(sum[:])
}
