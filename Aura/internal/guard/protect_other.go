//go:build !windows

package guard

// Off Windows the key file is protected by its file permissions (only AuraCore's account may read it).
const protectName = wrapNone

func protect(key []byte) ([]byte, error)      { return key, nil }
func unprotect(stored []byte) ([]byte, error) { return stored, nil }
