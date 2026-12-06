// auraguard-client lets a platform app use AuraGuard while retaining its
// signing key in the platform keystore. Its private channel is inherited stdio.
package main

import (
	"bufio"
	"context"
	"crypto"
	"crypto/ecdsa"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"os"
	"strings"
	"time"

	"auraguard"
)

type command struct {
	Operation         string
	Code              string
	Origin            string
	DialAddress       string
	Token             string
	Pin               string
	ServerCertificate []byte
	DeviceAuthority   []byte
	DeviceCertificate []byte
	PublicKey         []byte
	Offer             auraguard.PairingOffer
	Method            string
	Path              string
	Headers           http.Header
	Body              string
}

type message struct {
	Kind        string            `json:"kind"`
	Digest      []byte            `json:"digest,omitempty"`
	Certificate []byte            `json:"certificate,omitempty"`
	Status      int               `json:"status,omitempty"`
	Headers     map[string]string `json:"headers,omitempty"`
	Body        string            `json:"body,omitempty"`
}

type signingChannel struct {
	input  *bufio.Reader
	output *json.Encoder
	key    *ecdsa.PublicKey
}

func (s signingChannel) Public() crypto.PublicKey { return s.key }

func (s signingChannel) Sign(_ io.Reader, digest []byte, options crypto.SignerOpts) ([]byte, error) {
	if options.HashFunc() != crypto.SHA256 || len(digest) != sha256.Size {
		return nil, errors.New("unsupported signature digest")
	}
	if err := s.output.Encode(message{Kind: "sign_p256_sha256", Digest: digest}); err != nil {
		return nil, err
	}
	var reply struct{ Signature []byte }
	if err := readLine(s.input, &reply); err != nil {
		return nil, err
	}
	if len(reply.Signature) > 80 || !ecdsa.VerifyASN1(s.key, digest, reply.Signature) {
		return nil, errors.New("invalid key signature")
	}
	return reply.Signature, nil
}

func readLine(input *bufio.Reader, target any) error {
	timeout := time.AfterFunc(10*time.Second, func() { _ = os.Stdin.Close() })
	defer timeout.Stop()
	line, err := input.ReadSlice('\n')
	if err != nil {
		return err
	}
	defer clear(line)
	return json.Unmarshal(line, target)
}

func run(input *bufio.Reader, output *json.Encoder) error {
	var in command
	if err := readLine(input, &in); err != nil {
		return err
	}
	if in.Operation == "pair-code" {
		ctx, cancel := context.WithTimeout(context.Background(), 35*time.Second)
		defer cancel()
		identity, err := auraguard.VerifyPairingCode(ctx, in.Origin, in.Code)
		if err != nil {
			return err
		}
		body, err := json.Marshal(identity)
		if err != nil {
			return err
		}
		return output.Encode(message{Kind: "response", Status: 200, Body: string(body)})
	}
	key, err := x509.ParsePKIXPublicKey(in.PublicKey)
	if err != nil {
		return err
	}
	publicKey, ok := key.(*ecdsa.PublicKey)
	if !ok || publicKey.Params().Name != "P-256" {
		return errors.New("unsupported key")
	}
	signer := signingChannel{input: input, output: output, key: publicKey}
	server, err := x509.ParseCertificate(in.ServerCertificate)
	if err != nil {
		return err
	}
	authority, err := x509.ParseCertificate(in.DeviceAuthority)
	if err != nil {
		return err
	}
	pin := auraguard.PublicKeyPin(server)
	configured, err := hex.DecodeString(in.Pin)
	if err != nil || len(configured) != sha256.Size || pin != [sha256.Size]byte(configured) {
		return errors.New("untrusted server")
	}
	roots := x509.NewCertPool()
	roots.AddCert(server)
	limit := 25 * time.Second
	if in.Operation == "events" || in.Operation == "media" {
		limit = 13 * time.Minute
	}
	ctx, cancel := context.WithTimeout(context.Background(), limit)
	defer cancel()
	if in.Operation == "enroll" {
		if in.Offer.ServerPin != pin {
			return auraguard.ErrPairing
		}
		cert, err := auraguard.EnrollDeviceHTTP(ctx, in.Origin, in.Offer, signer, roots, authority, in.DialAddress)
		if err != nil {
			return err
		}
		return output.Encode(message{Kind: "certificate", Certificate: cert.Certificate[0]})
	}
	current := tls.Certificate{Certificate: [][]byte{in.DeviceCertificate}, PrivateKey: signer}
	client, err := auraguard.NewDeviceHTTP(in.Origin, in.Token, pin, current, roots)
	if err != nil {
		return err
	}
	if in.DialAddress != "" {
		if err := client.UseLoopbackDial(in.DialAddress); err != nil {
			client.Close()
			return err
		}
	}
	defer client.Close()
	switch in.Operation {
	case "renew":
		cert, err := client.RenewCertificate(ctx, current, authority)
		if err != nil {
			return err
		}
		return output.Encode(message{Kind: "certificate", Certificate: cert.Certificate[0]})
	case "media":
		if in.Method != http.MethodGet && in.Method != http.MethodHead {
			return errors.New("invalid media method")
		}
		response, err := client.Request(ctx, in.Method, in.Path, in.Headers, nil)
		if err != nil {
			return err
		}
		defer response.Body.Close()
		headers := make(map[string]string)
		for _, name := range []string{"Content-Type", "Content-Length", "Content-Range", "Accept-Ranges", "X-Aura-Media-Lease", "ETag", "Last-Modified"} {
			if value := response.Header.Get(name); value != "" {
				headers[name] = value
			}
		}
		if err := output.Encode(message{Kind: "media", Status: response.StatusCode, Headers: headers}); err != nil {
			return err
		}
		if in.Method == http.MethodHead || response.StatusCode < 200 || response.StatusCode >= 300 {
			return nil
		}
		_, err = io.Copy(os.Stdout, response.Body)
		return err
	case "events":
		headers := in.Headers
		if headers == nil {
			headers = make(http.Header)
		}
		headers.Set("Accept", "text/event-stream")
		response, err := client.Request(ctx, http.MethodGet, in.Path, headers, nil)
		if err != nil {
			return err
		}
		defer response.Body.Close()
		if err := output.Encode(message{Kind: "stream", Status: response.StatusCode}); err != nil {
			return err
		}
		if response.StatusCode != http.StatusOK {
			return nil
		}
		if response.Header.Get("Content-Type") != "text/event-stream" {
			return errors.New("invalid event stream")
		}
		scanner := bufio.NewScanner(response.Body)
		scanner.Buffer(make([]byte, 4096), (9 << 20))
		for scanner.Scan() {
			if body, ok := strings.CutPrefix(scanner.Text(), "data:"); ok {
				if err := output.Encode(message{Kind: "event", Body: strings.TrimSpace(body)}); err != nil {
					return err
				}
			}
		}
		return scanner.Err()
	case "request":
		var body io.Reader
		if in.Body != "" {
			body = strings.NewReader(in.Body)
		}
		response, err := client.Request(ctx, in.Method, in.Path, in.Headers, body)
		if err != nil {
			return err
		}
		defer response.Body.Close()
		const maxResult = 16 << 20
		data, err := io.ReadAll(io.LimitReader(response.Body, maxResult+1))
		if err != nil || len(data) > maxResult {
			return errors.New("invalid response body")
		}
		return output.Encode(message{Kind: "response", Status: response.StatusCode, Body: string(data)})
	default:
		return errors.New("unknown operation")
	}
}

func main() {
	timer := time.AfterFunc(14*time.Minute, func() { os.Exit(1) })
	defer timer.Stop()
	output := json.NewEncoder(os.Stdout)
	if err := run(bufio.NewReaderSize(os.Stdin, 4<<20), output); err != nil {

		os.Exit(1)
	}
}
