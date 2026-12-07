package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/ed25519"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"time"

	"auraguard"
)

func require(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

type storedIdentity struct {
	Seed        []byte
	Certificate []byte
	ServerPin   [sha256.Size]byte
}

func main() {
	if len(os.Args) == 5 && os.Args[1] == "--core-hello" {
		require(pilotHello(os.Args[2], os.Args[3], os.Args[4]))
		return
	}
	if len(os.Args) != 2 {
		log.Fatal("usage: guard-smoke <private-test-directory>")
	}
	dir, err := filepath.Abs(os.Args[1])
	require(err)
	server, err := os.ReadFile(filepath.Join(dir, "server.pem"))
	require(err)
	roots := x509.NewCertPool()
	if !roots.AppendCertsFromPEM(server) {
		log.Fatal("invalid server trust fixture")
	}
	store := identityStore{path: os.Getenv("AURA_GUARD_TEST_KEYCHAIN"), account: fmt.Sprintf("%x", sha256.Sum256([]byte(dir)))}
	var identity *storedIdentity
	if store.path != "" {
		identity, err = store.load()
		require(err)
	}
	alreadyPaired := identity != nil
	if identity == nil {
		identity = enroll(dir, roots)
	}
	if len(identity.Seed) != ed25519.SeedSize || len(identity.Certificate) == 0 {
		log.Fatal("incomplete AuraGuard test identity")
	}
	defer clear(identity.Seed)
	signer := ed25519.NewKeyFromSeed(identity.Seed)
	defer clear(signer)
	der := identity.Certificate
	for _, endpoint := range []string{"/ready", "/renew", "/ready"} {
		certificate := tls.Certificate{Certificate: [][]byte{der}, PrivateKey: signer}
		config, err := auraguard.ClientTLS(certificate, roots, "localhost", identity.ServerPin)
		require(err)
		client := &http.Client{Timeout: 5 * time.Second, Transport: &http.Transport{TLSClientConfig: config}}
		if endpoint == "/renew" {
			res, err := client.Post("https://localhost:19444/renew", "application/octet-stream", nil)
			require(err)
			der = response(res, 200)
		} else {
			res, err := client.Get("https://localhost:19444/ready")
			require(err)
			response(res, 204)
		}
	}
	checkRecordTransport(tls.Certificate{Certificate: [][]byte{der}, PrivateKey: signer}, roots, identity.ServerPin)
	if store.path != "" {
		identity.Certificate = der
		require(store.save(*identity))
	}
	if alreadyPaired {
		fmt.Println("macOS Keychain identity reused, authenticated endpoint, renewal, authenticated reconnect passed")
	} else {
		fmt.Println("QR enrollment, authenticated endpoint, renewal, authenticated reconnect passed")
	}
}

func enroll(dir string, roots *x509.CertPool) *storedIdentity {
	offerBytes, err := os.ReadFile(filepath.Join(dir, "pairing-offer.json"))
	require(err)
	defer clear(offerBytes)
	var offer auraguard.PairingOffer
	require(json.Unmarshal(offerBytes, &offer))
	defer clear(offer.Token[:])
	config, err := auraguard.PairingClientTLS(roots, "localhost", offer.ServerPin)
	require(err)
	dialer := net.Dialer{Timeout: 5 * time.Second}
	pairConn, err := tls.DialWithDialer(&dialer, "tcp", "127.0.0.1:19443", config)
	require(err)
	defer pairConn.Close()
	_, signer, err := ed25519.GenerateKey(nil)
	require(err)
	defer clear(signer)
	proof, err := auraguard.SignPairing(pairConn.ConnectionState(), offer, signer)
	require(err)
	payload, err := json.Marshal(proof)
	require(err)
	pairClient := &http.Client{Timeout: 5 * time.Second, Transport: &http.Transport{
		DialTLSContext: func(context.Context, string, string) (net.Conn, error) {
			return pairConn, nil
		},
	}}
	res, err := pairClient.Post("https://localhost:19443/pair", "application/json", bytes.NewReader(payload))
	require(err)
	return &storedIdentity{Seed: signer.Seed(), Certificate: response(res, 200), ServerPin: offer.ServerPin}
}

func response(res *http.Response, want int) []byte {
	defer res.Body.Close()
	body, err := io.ReadAll(io.LimitReader(res.Body, 8192))
	require(err)
	if res.StatusCode != want {
		log.Fatalf("unexpected status %d", res.StatusCode)
	}
	return body
}

func checkRecordTransport(certificate tls.Certificate, roots *x509.CertPool, pin [sha256.Size]byte) {
	config, err := auraguard.ClientTLS(certificate, roots, "localhost", pin)
	require(err)
	conn, err := net.DialTimeout("tcp", "127.0.0.1:19445", 5*time.Second)
	require(err)
	client, err := auraguard.OpenRecordTransport(conn, config)
	require(err)
	defer client.Close()
	playback := os.Getenv("AURA_GUARD_TEST_PLAYBACK") == "1"
	const messages = 25
	for i := 0; i < messages; i++ {
		if playback {
			switch i {
			case 0:
				checkPlayback(client, "playback.state", true)
				continue
			case 7:
				previous := client.Generation()
				checkPlayback(client, "playback.pause", false)
				if client.Generation() != previous+1 {
					log.Fatal("pause was not confirmed across a key change")
				}
				if os.Getenv("AURA_GUARD_TEST_VLC_PAUSE") == "1" {
					fmt.Println("AURAGUARD_TEST_PAUSE")
					scanner := bufio.NewScanner(os.Stdin)
					if !scanner.Scan() || scanner.Text() != "AURAGUARD_TEST_PAUSED" {
						log.Fatal("AuraBox did not confirm local player pause")
					}
				}
				continue
			case 8:
				checkPlayback(client, "playback.state", false)
				continue
			}
		}
		if i%2 != 0 {
			response, err := client.Exchange([]byte("profile.read"))
			require(err)
			if !bytes.Equal(response, []byte(`{"id":"p_guard_preview","name":"AuraGuard Preview"}`)) {
				log.Fatal("record transport returned an unexpected profile response")
			}
			continue
		}
		response, err := client.Exchange([]byte("core.hello"))
		require(err)
		var hello struct {
			Protocol        string
			Role            string
			ActiveProfileID string
			Capabilities    []string
		}
		require(json.Unmarshal(response, &hello))
		if hello.Protocol != "AuraConnect/1.0" || hello.Role != "core" ||
			hello.ActiveProfileID != "p_guard_preview" || len(hello.Capabilities) == 0 {
			log.Fatal("record transport returned an unexpected AuraCore hello response")
		}
	}
	generation := client.Generation()
	if generation < 2 {
		log.Fatal("record transport did not rotate keys")
	}
	if playback {
		if _, err := client.Exchange([]byte("playback.pause other-receiver")); err == nil {
			log.Fatal("record transport allowed selecting a different receiver")
		}
		fmt.Printf("%d operations passed across key generations 1–%d; test playback paused during key change and other receiver rejected\n", messages, generation)
		return
	}
	if _, err := client.Exchange([]byte("profile.read p_guard_other")); err == nil {
		log.Fatal("record transport allowed selecting a different profile")
	}
	fmt.Printf("%d AuraCore and profile responses passed across key generations 1–%d; other profile rejected\n", messages, generation)
}

func checkPlayback(client *auraguard.RecordClient, operation string, playing bool) {
	response, err := client.Exchange([]byte(operation))
	require(err)
	expected := []byte(fmt.Sprintf(`{"playing":%t}`, playing))
	if !bytes.Equal(response, expected) {
		log.Fatal("unexpected test playback state")
	}
}
