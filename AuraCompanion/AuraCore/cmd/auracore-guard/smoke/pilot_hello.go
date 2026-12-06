package main

import (
	"bytes"
	"crypto/ed25519"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"strconv"
	"time"

	"auraguard"
)

// pilotHello keeps the existing AuraCore token out of arguments and logs.
// Only loopback is supported by the ordinary AuraCore pilot.
func pilotHello(directory, address, fingerprint string) error {
	dir, err := filepath.Abs(directory)
	if err != nil {
		return err
	}
	host, port, err := net.SplitHostPort(address)
	if err != nil {
		return errors.New("invalid AuraGuard pilot address")
	}
	if ip := net.ParseIP(host); ip == nil || !ip.IsLoopback() {
		return errors.New("AuraGuard pilot requires a loopback address")
	}
	if value, err := strconv.Atoi(port); err != nil || value < 1 || value > 65535 {
		return errors.New("invalid AuraGuard pilot port")
	}
	expected, err := base64.StdEncoding.DecodeString(fingerprint)
	if err != nil || len(expected) != sha256.Size {
		return errors.New("invalid paired server fingerprint")
	}
	store := identityStore{path: os.Getenv("AURA_GUARD_TEST_KEYCHAIN"), account: fmt.Sprintf("%x", sha256.Sum256([]byte(dir)))}
	if store.path == "" {
		return errors.New("AuraGuard pilot needs an enrolled macOS Keychain identity")
	}
	identity, err := store.load()
	if err != nil {
		return err
	}
	if identity == nil {
		return errors.New("AuraGuard pilot identity is missing")
	}
	defer clear(identity.Seed)
	if len(identity.Seed) != ed25519.SeedSize || !bytes.Equal(identity.ServerPin[:], expected) {
		return errors.New("AuraGuard pilot identity does not belong to the currently paired server")
	}
	trust, err := os.ReadFile(filepath.Join(dir, "server.pem"))
	if err != nil {
		return err
	}
	roots := x509.NewCertPool()
	if !roots.AppendCertsFromPEM(trust) {
		return errors.New("AuraGuard pilot server certificate is invalid")
	}
	signer := ed25519.NewKeyFromSeed(identity.Seed)
	defer clear(signer)
	config, err := auraguard.ClientTLS(tls.Certificate{Certificate: [][]byte{identity.Certificate}, PrivateKey: signer},
		roots, "localhost", identity.ServerPin)
	if err != nil {
		return err
	}
	token, err := io.ReadAll(io.LimitReader(os.Stdin, 513))
	if err != nil {
		return err
	}
	defer clear(token)
	if len(token) == 0 || len(token) > 512 {
		return errors.New("AuraCore token is missing or invalid")
	}
	payload, err := json.Marshal(map[string]string{"operation": "core.hello", "token": string(token)})
	if err != nil {
		return err
	}
	defer clear(payload)
	conn, err := net.DialTimeout("tcp", address, 3*time.Second)
	if err != nil {
		return err
	}
	client, err := auraguard.OpenRecordTransport(conn, config)
	if err != nil {
		return err
	}
	defer client.Close()
	response, err := client.Exchange(payload)
	if err != nil {
		return err
	}
	if !json.Valid(response) || len(response) > 4096 {
		return errors.New("invalid AuraCore pilot response")
	}
	_, err = os.Stdout.Write(response)
	return err
}
