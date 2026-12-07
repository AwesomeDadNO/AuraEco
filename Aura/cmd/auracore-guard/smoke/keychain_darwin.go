//go:build darwin && cgo

package main

/*
#cgo LDFLAGS: -framework Security -framework CoreFoundation
#cgo CFLAGS: -Wno-deprecated-declarations
#include <Security/Security.h>
#include <stdlib.h>
#include <string.h>

static const char service[] = "no.aura.guard.smoke";

static OSStatus lookup(SecKeychainRef keychain, const char *account, UInt32 *size, void **data, SecKeychainItemRef *item) {
	return SecKeychainFindGenericPassword(keychain, sizeof(service) - 1, service,
		(UInt32)strlen(account), account, size, data, item);
}

static OSStatus write_item(SecKeychainRef keychain, const char *account, const void *data, UInt32 size) {
	SecKeychainItemRef item = NULL;
	OSStatus status = lookup(keychain, account, NULL, NULL, &item);
	if (status == errSecSuccess) {
		status = SecKeychainItemModifyAttributesAndData(item, NULL, size, data);
		CFRelease(item);
		return status;
	}
	if (status != errSecItemNotFound) return status;
	return SecKeychainAddGenericPassword(keychain, sizeof(service) - 1, service,
		(UInt32)strlen(account), account, size, data, NULL);
}

static void release_keychain(SecKeychainRef keychain) {
	if (keychain) CFRelease(keychain);
}
*/
import "C"

import (
	"encoding/json"
	"fmt"
	"unsafe"
)

type identityStore struct {
	path    string
	account string
}

func (s identityStore) withKeychain(fn func(C.SecKeychainRef, *C.char) error) error {
	var keychain C.SecKeychainRef
	if s.path != "default" {
		path := C.CString(s.path)
		defer C.free(unsafe.Pointer(path))
		if status := C.SecKeychainOpen(path, &keychain); status != C.errSecSuccess {
			return fmt.Errorf("open macOS Keychain: status %d", int(status))
		}
	}
	defer C.release_keychain(keychain)
	account := C.CString(s.account)
	defer C.free(unsafe.Pointer(account))
	return fn(keychain, account)
}

func (s identityStore) load() (*storedIdentity, error) {
	var saved *storedIdentity
	err := s.withKeychain(func(keychain C.SecKeychainRef, account *C.char) error {
		var size C.UInt32
		var data unsafe.Pointer
		status := C.lookup(keychain, account, &size, &data, nil)
		if status == C.errSecItemNotFound {
			return nil
		}
		if status != C.errSecSuccess {
			return fmt.Errorf("read macOS Keychain item: status %d", int(status))
		}
		defer C.SecKeychainItemFreeContent(nil, data)
		if size > 8192 {
			return fmt.Errorf("invalid macOS Keychain item size")
		}
		payload := C.GoBytes(data, C.int(size))
		defer clear(payload)
		var value storedIdentity
		if err := json.Unmarshal(payload, &value); err != nil {
			return fmt.Errorf("invalid AuraGuard identity in macOS Keychain")
		}
		saved = &value
		return nil
	})
	return saved, err
}

func (s identityStore) save(value storedIdentity) error {
	payload, err := json.Marshal(value)
	if err != nil {
		return err
	}
	defer clear(payload)
	return s.withKeychain(func(keychain C.SecKeychainRef, account *C.char) error {
		if status := C.write_item(keychain, account, unsafe.Pointer(&payload[0]), C.UInt32(len(payload))); status != C.errSecSuccess {
			return fmt.Errorf("write macOS Keychain item: status %d", int(status))
		}
		return nil
	})
}
