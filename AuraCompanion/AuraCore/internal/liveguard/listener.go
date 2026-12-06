// Package liveguard provides the explicitly enabled AuraGuard listener in AuraCore.
package liveguard

import (
	"bytes"
	"context"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"strings"

	"auraguard"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auraconnect"
	"github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/tlscert"
)

var errDenied = errors.New("AuraGuard operation denied")

type Hello func(deviceID, token string) (auraconnect.Hello, error)

// Start opens the opt-in AuraGuard pilot on loopback and closes it when ctx ends.
func Start(ctx context.Context, address, directory string, hello Hello) (net.Addr, error) {
	if hello == nil {
		return nil, errors.New("AuraGuard pilot requires AuraConnect")
	}
	if err := requireLoopback(address); err != nil {
		return nil, err
	}
	config, registry, err := loadTLS(directory, nil)
	if err != nil {
		return nil, err
	}
	reply, err := guardedHello(filepath.Join(directory, "device-links.json"), hello)
	if err != nil {
		return nil, err
	}
	listener, err := net.Listen("tcp", address)
	if err != nil {
		return nil, err
	}
	go serve(ctx, listener, config, registry, reply)
	return listener.Addr(), nil
}

func requireLoopback(address string) error {
	host, _, err := net.SplitHostPort(address)
	if err != nil {
		return err
	}
	if ip := net.ParseIP(host); ip == nil || !ip.IsLoopback() {
		return errors.New("AuraGuard pilot requires a literal loopback IP address")
	}
	return nil
}

var tailnetIPv4 = netip.MustParsePrefix("100.64.0.0/10")

func requireLocalBind(address string) error {
	host, _, err := net.SplitHostPort(address)
	if err != nil {
		return err
	}
	ip, err := netip.ParseAddr(host)
	if err != nil {
		return errors.New("AuraGuard requires an explicit local IP address")
	}
	ip = ip.Unmap()
	if ip.IsLoopback() || ip.IsPrivate() || tailnetIPv4.Contains(ip) {
		return nil
	}
	return errors.New("AuraGuard requires a loopback, private LAN or tailnet address")
}

func loadTLS(directory string, vault tlscert.Sealer) (*tls.Config, *auraguard.DeviceRegistry, error) {
	info, err := os.Lstat(directory)
	if err != nil {
		return nil, nil, err
	}
	if !info.IsDir() || auraguard.PrivatePath(directory, info) != nil {
		return nil, nil, errors.New("AuraGuard pilot requires a private directory")
	}
	cert, err := loadIdentity(directory, "server", vault)
	if err != nil {
		return nil, nil, err
	}
	ca, err := os.ReadFile(filepath.Join(directory, "device-ca.pem"))
	if err != nil {
		return nil, nil, err
	}
	trust := x509.NewCertPool()
	if !trust.AppendCertsFromPEM(ca) {
		return nil, nil, errors.New("AuraGuard device CA is invalid")
	}
	registry, err := auraguard.OpenDeviceRegistry(filepath.Join(directory, "registry"))
	if err != nil {
		return nil, nil, err
	}
	config, err := auraguard.ServerTLS(cert, trust, registry.Authorize)
	if err != nil {
		return nil, nil, err
	}
	return config, registry, nil
}

func privateFile(path string, maxSize int64) error {
	info, err := os.Lstat(path)
	if err != nil {
		return err
	}
	if !info.Mode().IsRegular() || auraguard.PrivatePath(path, info) != nil || info.Size() > maxSize {
		return fmt.Errorf("invalid AuraGuard file %s", filepath.Base(path))
	}
	return nil
}

func loadLinks(grantFile string) (map[string]string, error) {
	if err := privateFile(grantFile, 128<<10); err != nil {
		return nil, err
	}
	data, err := os.ReadFile(grantFile)
	if err != nil {
		return nil, err
	}
	var grants map[string]string
	if err := json.Unmarshal(data, &grants); err != nil || grants == nil {
		return nil, errors.New("invalid AuraGuard device links")
	}
	for pin, device := range grants {
		decoded, err := hex.DecodeString(pin)
		if err != nil || len(decoded) != sha256.Size || hex.EncodeToString(decoded) != pin ||
			device == "" || len(device) > 128 || strings.TrimSpace(device) != device {
			return nil, errors.New("invalid AuraGuard device link")
		}
	}
	return grants, nil
}

func guardedHello(grantFile string, hello Hello) (func([sha256.Size]byte, []byte) ([]byte, error), error) {
	grants, err := loadLinks(grantFile)
	if err != nil {
		return nil, err
	}
	return func(pin [sha256.Size]byte, payload []byte) ([]byte, error) {
		defer clear(payload)
		deviceID := grants[hex.EncodeToString(pin[:])]
		if deviceID == "" || len(payload) > 2048 {
			return nil, errDenied
		}
		var call struct {
			Operation string `json:"operation"`
			Token     string `json:"token"`
		}
		decoder := json.NewDecoder(bytes.NewReader(payload))
		decoder.DisallowUnknownFields()
		if decoder.Decode(&call) != nil || decoder.Decode(new(any)) != io.EOF ||
			call.Operation != "core.hello" || call.Token == "" || len(call.Token) > 512 {
			return nil, errDenied
		}
		result, err := hello(deviceID, call.Token)
		if err != nil {
			return nil, errDenied
		}
		return json.Marshal(result)
	}, nil
}

func serve(ctx context.Context, listener net.Listener, config *tls.Config, registry *auraguard.DeviceRegistry, reply func([sha256.Size]byte, []byte) ([]byte, error)) {
	stop := context.AfterFunc(ctx, func() { _ = listener.Close() })
	defer stop()
	defer listener.Close()
	slots := make(chan struct{}, 8)
	for {
		conn, err := listener.Accept()
		if err != nil {
			if ctx.Err() == nil {
				log.Printf("AuraGuard pilot stopped: %v", err)
			}
			return
		}
		select {
		case slots <- struct{}{}:
			go func() {
				defer func() { <-slots }()
				stopConn := context.AfterFunc(ctx, func() { _ = conn.Close() })
				defer stopConn()
				_ = auraguard.ServeRecordTransportForDevice(conn, config, registry, 0, reply)
			}()
		default:
			_ = conn.Close()
		}
	}
}
