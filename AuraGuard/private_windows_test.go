//go:build windows

package auraguard

import (
	"testing"

	"golang.org/x/sys/windows"
)

func TestWindowsPrivatePathOwnerAllowlist(t *testing.T) {
	user, err := currentSID()
	if err != nil {
		t.Fatal(err)
	}
	admins, err := windows.CreateWellKnownSid(windows.WinBuiltinAdministratorsSid)
	if err != nil {
		t.Fatal(err)
	}
	system, err := windows.CreateWellKnownSid(windows.WinLocalSystemSid)
	if err != nil {
		t.Fatal(err)
	}
	other, err := windows.CreateWellKnownSid(windows.WinBuiltinUsersSid)
	if err != nil {
		t.Fatal(err)
	}
	for name, owner := range map[string]*windows.SID{"current user": user, "Administrators": admins, "SYSTEM": system} {
		t.Run(name, func(t *testing.T) {
			if !allowedPrivateOwner(owner, user, admins, system) {
				t.Fatal("expected owner SID to be accepted")
			}
		})
	}
	if allowedPrivateOwner(other, user, admins, system) {
		t.Fatal("ordinary BUILTIN\\Users owner must be rejected")
	}
	if allowedPrivateOwner(nil, user, admins, system) {
		t.Fatal("missing owner must be rejected")
	}
}
