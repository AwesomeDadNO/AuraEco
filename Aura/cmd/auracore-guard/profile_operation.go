package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auraconnect"
)

const (
	testProfileID      = "p_guard_preview"
	testOtherProfileID = "p_guard_other"
)

type profileBindings string

func (b profileBindings) file(pin [sha256.Size]byte) string {
	return filepath.Join(string(b), hex.EncodeToString(pin[:])+".profile")
}

func (b profileBindings) bindPreview(pin [sha256.Size]byte) error {
	file, err := os.CreateTemp(string(b), ".pending-profile-")
	if err != nil {
		return err
	}
	defer os.Remove(file.Name())
	defer file.Close()
	if _, err := file.WriteString(testProfileID); err != nil {
		return err
	}
	if err := file.Sync(); err != nil {
		return err
	}
	if err := file.Close(); err != nil {
		return err
	}
	if err := os.Rename(file.Name(), b.file(pin)); err != nil {
		return err
	}
	dir, err := os.Open(string(b))
	if err != nil {
		return err
	}
	defer dir.Close()
	return dir.Sync()
}

func (b profileBindings) profile(pin [sha256.Size]byte) (string, error) {
	path := b.file(pin)
	info, err := os.Lstat(path)
	if err != nil || !info.Mode().IsRegular() || info.Mode().Perm()&0077 != 0 ||
		info.Size() != int64(len(testProfileID)) {
		return "", errors.New("device has no test profile grant")
	}
	raw, err := os.ReadFile(path)
	if err != nil || string(raw) != testProfileID {
		return "", errors.New("invalid test profile grant")
	}
	return string(raw), nil
}

func seedTestProfiles(store *auraconnect.Store) error {
	secretMarker := "fixture-credential-must-not-be-returned"
	now := time.Now().UnixMilli()
	_, err := store.MergeAndSave(auraconnect.AuraSnapshot{Core: auraconnect.CoreBundle{
		ActiveProfileID: testOtherProfileID,
		Profiles: []auraconnect.AuraProfile{
			{ID: testProfileID, Name: "AuraGuard Preview", Role: "MEMBER", UpdatedAt: now,
				Credentials: auraconnect.ProfileCredentials{TorboxAPIKey: &secretMarker, UpdatedAt: now}},
			{ID: testOtherProfileID, Name: "Other test profile", Role: "MEMBER", UpdatedAt: now},
		},
	}})
	return err
}

type profileSummary struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}

func coreReadOnlyOperation(hub *auraconnect.Hub, bindings profileBindings) func([sha256.Size]byte, []byte) ([]byte, error) {
	return func(pin [sha256.Size]byte, request []byte) ([]byte, error) {
		profileID, err := bindings.profile(pin)
		if err != nil {
			return nil, err
		}
		switch string(request) {
		case "core.hello":
			hello, err := hub.Hello()
			if err != nil {
				return nil, err
			}
			hello.ActiveProfileID = profileID
			return json.Marshal(hello)
		case "profile.read":
			snapshot, err := hub.Store().GetSnapshot()
			if err != nil {
				return nil, err
			}
			for _, profile := range snapshot.Core.Profiles {
				if profile.ID == profileID {
					return json.Marshal(profileSummary{ID: profile.ID, Name: profile.Name})
				}
			}
			return nil, errors.New("assigned test profile missing")
		default:
			return nil, errors.New("unsupported test operation")
		}
	}
}

func coreTestOperation(hub *auraconnect.Hub, bindings profileBindings, playback *testPlayback) func([sha256.Size]byte, []byte) ([]byte, error) {
	read := coreReadOnlyOperation(hub, bindings)
	return func(pin [sha256.Size]byte, request []byte) ([]byte, error) {
		operation := string(request)
		if playback == nil || (operation != testPlaybackPause && operation != testPlaybackState) {
			return read(pin, request)
		}
		if _, err := bindings.profile(pin); err != nil {
			return nil, err
		}
		return playback.operate(pin, operation)
	}
}
