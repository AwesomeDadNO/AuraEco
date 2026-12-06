// auracore-guard is an isolated loopback test host for the AuraGuard protocol.
package main

import (
	"context"
	"crypto"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"time"

	"auraguard"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auraconnect"
)

type connKey struct{}

func main() {
	if err := run(); err != nil {
		log.Fatal(err)
	}
}

func run() error {
	data := flag.String("data", "", "private directory for test identity, registry and one-time offer")
	pairAddr := flag.String("pair", "127.0.0.1:19443", "loopback pairing address")
	authAddr := flag.String("auth", "127.0.0.1:19444", "loopback authenticated address")
	recordAddr := flag.String("record", "127.0.0.1:19445", "loopback record transport address")
	enablePlayback := flag.Bool("test-playback", false, "enable an isolated synthetic playback receiver")
	flag.Parse()
	if *data == "" {
		return errors.New("specify -data with a private test directory")
	}
	dir, err := os.Lstat(*data)
	if err != nil {
		return err
	}
	if !dir.IsDir() || dir.Mode().Perm()&0077 != 0 {
		return errors.New("test directory must be private")
	}
	for _, name := range []string{"server.key", "device-ca.key"} {
		info, err := os.Lstat(filepath.Join(*data, name))
		if err != nil {
			return err
		}
		if !info.Mode().IsRegular() || info.Mode().Perm()&0077 != 0 {
			return fmt.Errorf("%s must be a private regular file", name)
		}
	}

	serverCert, err := tls.LoadX509KeyPair(filepath.Join(*data, "server.pem"), filepath.Join(*data, "server.key"))
	if err != nil {
		return err
	}
	authority, err := tls.LoadX509KeyPair(filepath.Join(*data, "device-ca.pem"), filepath.Join(*data, "device-ca.key"))
	if err != nil {
		return err
	}
	serverCert.Leaf, err = x509.ParseCertificate(serverCert.Certificate[0])
	if err != nil {
		return err
	}
	authority.Leaf, err = x509.ParseCertificate(authority.Certificate[0])
	if err != nil {
		return err
	}
	if !authority.Leaf.IsCA || !authority.Leaf.BasicConstraintsValid ||
		authority.Leaf.KeyUsage&x509.KeyUsageCertSign == 0 {
		return errors.New("device-ca.pem must be a certificate authority")
	}
	signer, ok := authority.PrivateKey.(crypto.Signer)
	if !ok {
		return errors.New("device CA private key does not support signing")
	}
	registryDir := filepath.Join(*data, "registry")
	if err := os.MkdirAll(registryDir, 0700); err != nil {
		return err
	}
	coreStore, err := auraconnect.Open(filepath.Join(*data, "test-auraconnect.db"))
	if err != nil {
		return err
	}
	defer coreStore.Close()
	if err := seedTestProfiles(coreStore); err != nil {
		return err
	}
	bindings := profileBindings(filepath.Join(*data, "profile-grants"))
	if err := os.Mkdir(string(bindings), 0700); err != nil && !errors.Is(err, os.ErrExist) {
		return err
	}
	bindingDir, err := os.Lstat(string(bindings))
	if err != nil || !bindingDir.IsDir() || bindingDir.Mode().Perm()&0077 != 0 {
		return errors.New("test profile grants directory must be private")
	}
	hub := auraconnect.NewHub(coreStore)
	registry, err := auraguard.OpenDeviceRegistry(registryDir)
	if err != nil {
		return err
	}
	pin := auraguard.PublicKeyPin(serverCert.Leaf)
	pairing, offer, err := auraguard.BeginQRPairing(pin, registry)
	if err != nil {
		return err
	}
	pairTLS, err := auraguard.PairingServerTLS(serverCert)
	if err != nil {
		return err
	}
	clientRoots := x509.NewCertPool()
	clientRoots.AddCert(authority.Leaf)
	authTLS, err := auraguard.ServerTLS(serverCert, clientRoots, registry.Authorize)
	if err != nil {
		return err
	}
	pairListener, err := listenLoopback(*pairAddr)
	if err != nil {
		return err
	}
	defer pairListener.Close()
	authListener, err := listenLoopback(*authAddr)
	if err != nil {
		return err
	}
	defer authListener.Close()
	recordListener, err := listenLoopback(*recordAddr)
	if err != nil {
		return err
	}
	defer recordListener.Close()

	offerFile := filepath.Join(*data, "pairing-offer.json")
	if err := writeOffer(offerFile, offer); err != nil {
		return err
	}
	defer os.Remove(offerFile)
	expireOffer := time.AfterFunc(2*time.Minute, func() { _ = os.Remove(offerFile) })
	defer expireOffer.Stop()
	pairMux := http.NewServeMux()
	pairMux.HandleFunc("POST /pair", func(w http.ResponseWriter, r *http.Request) {
		if r.TLS == nil {
			http.Error(w, "TLS required", http.StatusForbidden)
			return
		}
		var proof auraguard.PairingProof
		decoder := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096))
		decoder.DisallowUnknownFields()
		if decoder.Decode(&proof) != nil || decoder.Decode(new(any)) != io.EOF {
			http.Error(w, "invalid pairing proof", http.StatusBadRequest)
			return
		}
		der, err := pairing.ClaimCertificate(*r.TLS, proof, authority.Leaf, signer)
		if err != nil {
			http.Error(w, "pairing rejected", http.StatusForbidden)
			return
		}
		clientCert, err := x509.ParseCertificate(der)
		if err != nil || bindings.bindPreview(auraguard.PublicKeyPin(clientCert)) != nil {
			http.Error(w, "profile assignment failed", http.StatusInternalServerError)
			return
		}
		_ = os.Remove(offerFile)
		writeCertificate(w, der)
	})
	authMux := http.NewServeMux()
	authMux.HandleFunc("GET /ready", func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	})
	authMux.HandleFunc("POST /renew", func(w http.ResponseWriter, r *http.Request) {
		conn, _ := r.Context().Value(connKey{}).(*tls.Conn)
		der, err := registry.RenewCertificate(conn, authority.Leaf, signer)
		if err != nil {
			http.Error(w, "renewal rejected", http.StatusForbidden)
			return
		}
		writeCertificate(w, der)
	})
	pairServer := server(pairTLS, pairMux)
	authServer := server(authTLS, authenticated(registry, authMux))
	defer pairServer.Close()
	defer authServer.Close()
	failures := make(chan error, 3)
	go func() { failures <- pairServer.ServeTLS(pairListener, "", "") }()
	go func() { failures <- authServer.ServeTLS(authListener, "", "") }()
	var playback *testPlayback
	if *enablePlayback {
		playback = new(testPlayback)
	}
	go func() { failures <- serveRecords(recordListener, authTLS, registry, hub, bindings, playback) }()
	log.Printf("AuraGuard test endpoints listening on %s, %s and %s", pairListener.Addr(), authListener.Addr(), recordListener.Addr())
	return <-failures
}

func server(config *tls.Config, handler http.Handler) *http.Server {
	s := &http.Server{
		TLSConfig: config, Handler: handler,
		ReadHeaderTimeout: 3 * time.Second, ReadTimeout: 5 * time.Second, WriteTimeout: 5 * time.Second,
		Protocols: new(http.Protocols),
		ConnContext: func(ctx context.Context, conn net.Conn) context.Context {
			return context.WithValue(ctx, connKey{}, conn)
		},
	}
	s.Protocols.SetHTTP1(true)
	s.SetKeepAlivesEnabled(false)
	return s
}

func authenticated(registry *auraguard.DeviceRegistry, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		conn, ok := r.Context().Value(connKey{}).(*tls.Conn)
		if !ok {
			http.Error(w, "TLS required", http.StatusForbidden)
			return
		}
		cleanup, err := registry.Track(conn)
		if err != nil {
			return
		}
		defer cleanup()
		next.ServeHTTP(w, r)
	})
}

func listenLoopback(address string) (net.Listener, error) {
	host, _, err := net.SplitHostPort(address)
	if err != nil {
		return nil, err
	}
	if ip := net.ParseIP(host); ip == nil || !ip.IsLoopback() {
		return nil, errors.New("AuraGuard test listeners require a loopback IP address")
	}
	return net.Listen("tcp", address)
}

func writeOffer(path string, offer auraguard.PairingOffer) error {
	file, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
	if err != nil {
		return err
	}
	if err := json.NewEncoder(file).Encode(offer); err != nil {
		_ = file.Close()
		_ = os.Remove(path)
		return err
	}
	return file.Close()
}

func writeCertificate(w http.ResponseWriter, der []byte) {
	w.Header().Set("Content-Type", "application/pkix-cert")
	w.Header().Set("Cache-Control", "no-store")
	_, _ = w.Write(der)
}

func serveRecords(listener net.Listener, config *tls.Config, registry *auraguard.DeviceRegistry, hub *auraconnect.Hub, bindings profileBindings, playback *testPlayback) error {
	const testRotationInterval = 8
	slots := make(chan struct{}, 8)
	for {
		conn, err := listener.Accept()
		if err != nil {
			return err
		}
		select {
		case slots <- struct{}{}:
			go func() {
				defer func() { <-slots }()
				_ = auraguard.ServeRecordTransportForDevice(conn, config, registry, testRotationInterval, coreTestOperation(hub, bindings, playback))
			}()
		default:
			_ = conn.Close()
		}
	}
}
