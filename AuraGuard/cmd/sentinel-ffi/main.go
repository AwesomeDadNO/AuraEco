//go:build go1.27

package main

/*
#include <stdint.h>
#include <stdlib.h>
*/
import "C"
import (
	"crypto/ecdh"
	"crypto/ed25519"
	"crypto/mldsa"
	"crypto/mlkem"
	"crypto/rand"
	"crypto/sha256"
	"errors"
	"sync"
	"unsafe"
)

var (
	mu          sync.RWMutex
	edPriv      ed25519.PrivateKey
	edPub       ed25519.PublicKey
	pqPrivate   *mldsa.PrivateKey
	revokedDevs = make(map[string]bool)
)

func init() {
	pqPrivate, _ = mldsa.GenerateKey(mldsa.MLDSA65())
	pub, priv, err := ed25519.GenerateKey(rand.Reader)
	if err == nil {
		edPub = pub
		edPriv = priv
	}
}

//export sentinel_hybrid_rekey
func sentinel_hybrid_rekey(
	deviceIdPtr *C.char,
	reasonPtr *C.char,
	epoch C.uint64_t,
	outKeyPtr *C.uint8_t,
) C.int {
	if deviceIdPtr == nil || outKeyPtr == nil {
		return -1
	}
	devId := C.GoString(deviceIdPtr)
	mu.RLock()
	isRevoked := revokedDevs[devId]
	mu.RUnlock()
	if isRevoked {
		return -2
	}

	// Local-state key construction only: both ephemeral keys belong to this worker.
	// This is not the AuraCore/client network handshake.
	xPrivA, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		return -3
	}
	xPrivB, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		return -4
	}
	xShared, err := xPrivA.ECDH(xPrivB.PublicKey())
	if err != nil {
		return -5
	}

	// Add independent local ML-KEM entropy; no peer identity is admitted here.
	dk, err := mlkem.GenerateKey768()
	if err != nil {
		return -6
	}
	ek := dk.EncapsulationKey()
	kemShared, ct := ek.Encapsulate()
	decShared, err := dk.Decapsulate(ct)
	if err != nil || len(decShared) != len(kemShared) {
		return -7
	}

	reason := ""
	if reasonPtr != nil {
		reason = C.GoString(reasonPtr)
	}

	h := sha256.New()
	h.Write(xShared)
	h.Write(decShared)
	h.Write([]byte(devId))
	h.Write([]byte(reason))
	var ebuf [8]byte
	for i := 0; i < 8; i++ {
		ebuf[i] = byte(uint64(epoch) >> (8 * i))
	}
	h.Write(ebuf[:])
	derived := h.Sum(nil)

	out := unsafe.Slice((*byte)(unsafe.Pointer(outKeyPtr)), 32)
	copy(out, derived[:32])
	return 0
}

const signatureSize = ed25519.SignatureSize + mldsa.MLDSA65SignatureSize
const signatureContext = "AuraGuard/Jarvis/local-payload/v2"

func signPayload(payload []byte) ([]byte, error) {
	if pqPrivate == nil || len(edPriv) != ed25519.PrivateKeySize {
		return nil, errors.New("signature keys unavailable")
	}
	bound := append([]byte(signatureContext+"\x00"), payload...)
	pq, err := pqPrivate.Sign(rand.Reader, bound, &mldsa.Options{Context: signatureContext})
	if err != nil {
		return nil, err
	}
	return append(ed25519.Sign(edPriv, bound), pq...), nil
}

func verifyPayload(payload, signature []byte) bool {
	if pqPrivate == nil || len(edPub) != ed25519.PublicKeySize || len(signature) != signatureSize {
		return false
	}
	bound := append([]byte(signatureContext+"\x00"), payload...)
	return ed25519.Verify(edPub, bound, signature[:ed25519.SignatureSize]) &&
		mldsa.Verify(pqPrivate.PublicKey(), bound, signature[ed25519.SignatureSize:], &mldsa.Options{Context: signatureContext}) == nil
}

// Legacy ABI cannot safely fit a real ML-DSA-65 signature in its 128-byte buffer.
//
//export sentinel_hybrid_sign
func sentinel_hybrid_sign(payloadPtr *C.uint8_t, payloadLen C.int, outSigPtr *C.uint8_t) C.int {
	return -8
}

//export sentinel_hybrid_verify
func sentinel_hybrid_verify(payloadPtr *C.uint8_t, payloadLen C.int, sigPtr *C.uint8_t, sigLen C.int) C.int {
	return 0
}

//export sentinel_hybrid_sign_v2
func sentinel_hybrid_sign_v2(payloadPtr *C.uint8_t, payloadLen C.int, outSigPtr *C.uint8_t, capacity C.int) C.int {
	if payloadPtr == nil || payloadLen <= 0 || payloadLen > 16<<20 || outSigPtr == nil || capacity < signatureSize {
		return -1
	}
	signature, err := signPayload(C.GoBytes(unsafe.Pointer(payloadPtr), payloadLen))
	if err != nil {
		return -2
	}
	copy(unsafe.Slice((*byte)(unsafe.Pointer(outSigPtr)), signatureSize), signature)
	return C.int(signatureSize)
}

//export sentinel_hybrid_verify_v2
func sentinel_hybrid_verify_v2(payloadPtr *C.uint8_t, payloadLen C.int, sigPtr *C.uint8_t, sigLen C.int) C.int {
	if payloadPtr == nil || payloadLen <= 0 || payloadLen > 16<<20 || sigPtr == nil || sigLen != signatureSize {
		return 0
	}
	if verifyPayload(C.GoBytes(unsafe.Pointer(payloadPtr), payloadLen), C.GoBytes(unsafe.Pointer(sigPtr), sigLen)) {
		return 1
	}
	return 0
}

//export sentinel_revoke_device
func sentinel_revoke_device(deviceIdPtr *C.char) C.int {
	if deviceIdPtr == nil {
		return -1
	}
	devId := C.GoString(deviceIdPtr)
	mu.Lock()
	revokedDevs[devId] = true
	mu.Unlock()
	return 0
}

func main() {}
