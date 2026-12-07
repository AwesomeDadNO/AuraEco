package web

// Two-factor login for the admin page: a code from an authenticator app (TOTP) after the password, or one of
// the one-time recovery codes. This machine (localhost) still gets in without logging in, as before.

import (
	"net/http"
	"net/url"
	"slices"
	"strings"
	"sync"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auth"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/config"
)

const recoveryCodeCount = 8

type twoFactorState struct {
	mu       sync.Mutex
	pending  string    // a secret shown to the admin, waiting for the first code
	until    time.Time // when the pending secret expires
	lastStep int64     // the last code used, so the same code cannot log in twice
}

// secondFactor checks the code for an admin with two-factor on. It writes the answer and returns false when the
// login must stop here.
func (s *Server) secondFactor(w http.ResponseWriter, admin *config.Admin, code, ip string) bool {
	if admin.TOTP == "" {
		return true
	}
	code = strings.TrimSpace(code)
	if code == "" {
		writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "code_needed",
			"detail": "Enter the code from your authenticator app."})
		return false
	}
	if step, ok := auth.VerifyTOTP(admin.TOTP, code, time.Now()); ok {
		s.twoFA.mu.Lock()
		fresh := step > s.twoFA.lastStep
		if fresh {
			s.twoFA.lastStep = step
		}
		s.twoFA.mu.Unlock()
		if fresh {
			return true
		}
	} else if s.useRecoveryCode(code) {
		s.guard.Record("login_recovery_code", ip, "a recovery code was used")
		return true
	}
	s.guard.Record("login_failed", ip, "wrong two-factor code")
	if s.guard.Fail("login:"+ip, 5, time.Minute) {
		s.guard.Record("login_locked", ip, "after 5 wrong codes")
	}
	writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "wrong_code", "detail": "The code is wrong or already used."})
	return false
}

// useRecoveryCode spends a recovery code if it is one of the admin's.
func (s *Server) useRecoveryCode(code string) bool {
	h := auth.HashRecoveryCode(code)
	used := false
	_, _ = s.store.Update(func(c *config.Config) error {
		if c.Admin == nil {
			return nil
		}
		i := slices.Index(c.Admin.RecoveryCodes, h)
		if i < 0 {
			return nil
		}
		a := *c.Admin
		a.RecoveryCodes = slices.Delete(slices.Clone(a.RecoveryCodes), i, i+1)
		c.Admin = &a
		used = true
		return nil
	})
	return used
}

// POST /api/v1/admin/2fa/start: a new secret for the authenticator app (not on until a code confirms it).
func (s *Server) twoFactorStart(w http.ResponseWriter, r *http.Request) {
	cfg := s.store.Get()
	if cfg.Admin == nil {
		writeErr(w, http.StatusConflict, "Set up the admin account first.")
		return
	}
	secret := auth.NewTOTPSecret()
	s.twoFA.mu.Lock()
	s.twoFA.pending, s.twoFA.until = secret, time.Now().Add(10*time.Minute)
	s.twoFA.mu.Unlock()
	issuer := "AuraCore"
	if n := strings.TrimSpace(cfg.ServerName); n != "" && n != issuer {
		issuer += " " + n
	}
	uri := "otpauth://totp/" + url.PathEscape(issuer+":"+cfg.Admin.Username) + "?" + url.Values{
		"secret": {secret}, "issuer": {issuer}, "digits": {"6"}, "period": {"30"}, "algorithm": {"SHA1"}}.Encode()
	writeJSON(w, http.StatusOK, map[string]any{"secret": secret, "uri": uri})
}

// POST /api/v1/admin/2fa/confirm {code}: turns two-factor on and returns the recovery codes, shown only now.
func (s *Server) twoFactorConfirm(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Code string `json:"code"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	s.twoFA.mu.Lock()
	secret, until := s.twoFA.pending, s.twoFA.until
	s.twoFA.mu.Unlock()
	if secret == "" || time.Now().After(until) {
		writeErr(w, http.StatusConflict, "Start again: the setup has expired.")
		return
	}
	step, ok := auth.VerifyTOTP(secret, in.Code, time.Now())
	if !ok {
		writeErr(w, http.StatusBadRequest, "That code does not match. Check the time on the phone and try the next code.")
		return
	}
	codes, hashes := auth.NewRecoveryCodes(recoveryCodeCount)
	_, err := s.store.Update(func(c *config.Config) error {
		if c.Admin == nil {
			return errNoAdmin
		}
		a := *c.Admin
		a.TOTP, a.RecoveryCodes = secret, hashes
		c.Admin = &a
		return nil
	})
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	s.twoFA.mu.Lock()
	s.twoFA.pending, s.twoFA.lastStep = "", step
	s.twoFA.mu.Unlock()
	s.guard.Record("two_factor_on", clientIP(r), "two-factor login turned on")
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "recovery_codes": codes})
}

// POST /api/v1/admin/2fa/off {password}: turns two-factor off; the password is asked again.
func (s *Server) twoFactorOff(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Password string `json:"password"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	ip := clientIP(r)
	if wait := s.guard.LockedFor("login:" + ip); wait > 0 {
		writeErr(w, http.StatusTooManyRequests, "Too many wrong passwords. Try again in "+wait.String()+".")
		return
	}
	admin := s.store.Get().Admin
	if admin == nil || !auth.VerifyPassword(in.Password, admin.PasswordHash, admin.Salt, admin.Iterations) {
		s.guard.Fail("login:"+ip, 5, time.Minute)
		writeErr(w, http.StatusForbidden, "Wrong password.") // not 401: the admin is logged in
		return
	}
	_, err := s.store.Update(func(c *config.Config) error {
		if c.Admin != nil {
			a := *c.Admin
			a.TOTP, a.RecoveryCodes = "", nil
			c.Admin = &a
		}
		return nil
	})
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	s.guard.Record("two_factor_off", ip, "two-factor login turned off")
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

type configErr string

func (e configErr) Error() string { return string(e) }

const errNoAdmin = configErr("there is no admin account")

// adminView is the admin account as the admin page sees it: never the password hash or the two-factor secret.
type adminView struct {
	Username      string `json:"username"`
	TwoFactor     bool   `json:"two_factor"`
	RecoveryCodes int    `json:"recovery_codes_left"`
}

// settingsView is the settings for the admin page, with the admin account shown as adminView.
type settingsView struct {
	config.Config
	Admin *adminView `json:"admin,omitempty"`
}

func viewSettings(cfg config.Config) settingsView {
	v := settingsView{Config: cfg}
	if a := cfg.Admin; a != nil {
		v.Admin = &adminView{Username: a.Username, TwoFactor: a.TOTP != "", RecoveryCodes: len(a.RecoveryCodes)}
	}
	return v
}
