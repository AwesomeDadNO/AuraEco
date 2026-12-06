//go:build !darwin || !cgo

package main

import "errors"

type identityStore struct {
	path    string
	account string
}

func (identityStore) load() (*storedIdentity, error) {
	return nil, errors.New("optional test identity storage requires macOS Keychain")
}

func (identityStore) save(storedIdentity) error {
	return errors.New("optional test identity storage requires macOS Keychain")
}
