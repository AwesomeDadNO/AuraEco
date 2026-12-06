package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/x509"
	"encoding/asn1"
	"encoding/binary"
	"fmt"
	"io"
	"math/big"
	"os"
	"syscall"
	"unsafe"
)

const (
	keyMissing = 0x80090016
	keyExists  = 0x8009000f
	silent     = 0x40
)

var (
	ncrypt       = syscall.NewLazyDLL("ncrypt.dll")
	openProvider = ncrypt.NewProc("NCryptOpenStorageProvider")
	openKey      = ncrypt.NewProc("NCryptOpenKey")
	createKey    = ncrypt.NewProc("NCryptCreatePersistedKey")
	finalizeKey  = ncrypt.NewProc("NCryptFinalizeKey")
	freeObject   = ncrypt.NewProc("NCryptFreeObject")
	exportKey    = ncrypt.NewProc("NCryptExportKey")
	signHash     = ncrypt.NewProc("NCryptSignHash")
)

func wchar(s string) *uint16 {
	p, err := syscall.UTF16PtrFromString(s)
	if err != nil {
		panic(err)
	}
	return p
}

func loadKey(provider uintptr, name *uint16, create bool) (uintptr, error) {
	var key uintptr
	status, _, _ := openKey.Call(provider, uintptr(unsafe.Pointer(&key)), uintptr(unsafe.Pointer(name)), 0, silent)
	if status == keyMissing && create {
		algorithm := wchar("ECDSA_P256")
		status, _, _ = createKey.Call(provider, uintptr(unsafe.Pointer(&key)), uintptr(unsafe.Pointer(algorithm)), uintptr(unsafe.Pointer(name)), 0, 0)
		if status == keyExists {
			status, _, _ = openKey.Call(provider, uintptr(unsafe.Pointer(&key)), uintptr(unsafe.Pointer(name)), 0, silent)
		} else if status == 0 {
			status, _, _ = finalizeKey.Call(key, silent)
			if status != 0 {
				freeObject.Call(key)
			}
		}
	}
	if status != 0 {
		return 0, fmt.Errorf("device key unavailable: %x", status)
	}
	return key, nil
}

func publicKey(key uintptr) ([]byte, error) {
	var blob [72]byte
	var written uint32
	format := wchar("ECCPUBLICBLOB")
	status, _, _ := exportKey.Call(key, 0, uintptr(unsafe.Pointer(format)), 0, uintptr(unsafe.Pointer(&blob[0])), uintptr(len(blob)), uintptr(unsafe.Pointer(&written)), 0)
	if status != 0 || written != uint32(len(blob)) ||
		binary.LittleEndian.Uint32(blob[:4]) != 0x31534345 || binary.LittleEndian.Uint32(blob[4:8]) != 32 {
		return nil, fmt.Errorf("invalid TPM public key")
	}
	return x509.MarshalPKIXPublicKey(&ecdsa.PublicKey{Curve: elliptic.P256(), X: new(big.Int).SetBytes(blob[8:40]), Y: new(big.Int).SetBytes(blob[40:])})
}

func sign(key uintptr) ([]byte, error) {
	digest, err := io.ReadAll(io.LimitReader(os.Stdin, 33))
	if err != nil || len(digest) != 32 {
		return nil, fmt.Errorf("invalid digest")
	}
	defer clear(digest)
	var signature [64]byte
	var written uint32
	status, _, _ := signHash.Call(key, 0, uintptr(unsafe.Pointer(&digest[0])), uintptr(len(digest)), uintptr(unsafe.Pointer(&signature[0])), uintptr(len(signature)), uintptr(unsafe.Pointer(&written)), silent)
	if status != 0 || written != uint32(len(signature)) {
		return nil, fmt.Errorf("TPM signing failed")
	}
	return asn1.Marshal(struct{ R, S *big.Int }{new(big.Int).SetBytes(signature[:32]), new(big.Int).SetBytes(signature[32:])})
}

func run(operation, pin, scope string) error {
	if (operation != "public" && operation != "sign") || len(pin) != 64 || (scope != "box" && scope != "amp") {
		return fmt.Errorf("invalid operation")
	}
	for _, ch := range pin {
		if !(ch >= '0' && ch <= '9' || ch >= 'a' && ch <= 'f') {
			return fmt.Errorf("invalid fingerprint")
		}
	}
	var provider uintptr
	name := wchar("Microsoft Platform Crypto Provider")
	status, _, _ := openProvider.Call(uintptr(unsafe.Pointer(&provider)), uintptr(unsafe.Pointer(name)), 0)
	if status != 0 {
		return fmt.Errorf("TPM provider unavailable")
	}
	defer freeObject.Call(provider)
	key, err := loadKey(provider, wchar("no.aura."+scope+".desktop.auraguard.v1."+pin), operation == "public")
	if err != nil {
		return err
	}
	defer freeObject.Call(key)
	output := publicKey
	if operation == "sign" {
		output = sign
	}
	result, err := output(key)
	if err != nil {
		return err
	}
	_, err = os.Stdout.Write(result)
	return err
}

func main() {
	if len(os.Args) != 4 || run(os.Args[1], os.Args[2], os.Args[3]) != nil {
		os.Exit(1)
	}
}
