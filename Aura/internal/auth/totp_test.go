package auth

import (
	"encoding/base32"
	"strings"
	"testing"
	"time"
)

func TestTOTPMatchesRFC6238(t *testing.T) {
	// RFC 6238 appendix B (SHA-1), last six digits of the eight-digit codes.
	secret := base32.StdEncoding.WithPadding(base32.NoPadding).EncodeToString([]byte("12345678901234567890"))
	for unix, want := range map[int64]string{59: "287082", 1111111109: "081804", 1111111111: "050471", 1234567890: "005924", 2000000000: "279037"} {
		got, err := TOTPCode(secret, TOTPCounter(time.Unix(unix, 0)))
		if err != nil || got != want {
			t.Errorf("at %d: %s, want %s (%v)", unix, got, want, err)
		}
	}
}

func TestVerifyTOTP(t *testing.T) {
	secret := NewTOTPSecret()
	now := time.Unix(1_800_000_000, 0)
	code, _ := TOTPCode(secret, TOTPCounter(now))
	if step, ok := VerifyTOTP(secret, code[:3]+" "+code[3:], now); !ok || step != TOTPCounter(now) {
		t.Fatal("the current code was refused")
	}
	if _, ok := VerifyTOTP(secret, code, now.Add(30*time.Second)); !ok {
		t.Fatal("a code from the step before should pass")
	}
	if _, ok := VerifyTOTP(secret, code, now.Add(2*time.Minute)); ok {
		t.Fatal("an old code passed")
	}
	if _, ok := VerifyTOTP(secret, "12345", now); ok {
		t.Fatal("a short code passed")
	}
}

func TestRecoveryCodes(t *testing.T) {
	codes, hashes := NewRecoveryCodes(8)
	if len(codes) != 8 || len(hashes) != 8 {
		t.Fatal("wrong count")
	}
	if HashRecoveryCode(strings.ToLower(strings.ReplaceAll(codes[0], "-", ""))) != hashes[0] {
		t.Fatal("a code typed in lower case without the dash should match")
	}
	if codes[0] == codes[1] {
		t.Fatal("codes repeat")
	}
}
