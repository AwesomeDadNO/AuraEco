package auraguard

import (
	"bufio"
	"bytes"
	"context"
	"crypto"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"io"
	"net"
	"net/http"
	"net/url"
	"time"
)

// EnrollDeviceHTTP exchanges a proof for a client certificate. The QR offer and
// trust material must come from the trusted AuraCore pairing display. The
// supplied signer can keep the private key in platform hardware.
func EnrollDeviceHTTP(ctx context.Context, origin string, offer PairingOffer, signer crypto.Signer, roots *x509.CertPool, authority *x509.Certificate, dialRoute ...string) (tls.Certificate, error) {
	target, err := url.Parse(origin)
	if err != nil || target.Scheme != "https" || target.Hostname() == "" || target.User != nil ||
		(target.Path != "" && target.Path != "/") || target.ForceQuery || target.RawQuery != "" ||
		target.Fragment != "" || signer == nil || authority == nil {
		return tls.Certificate{}, ErrPairing
	}
	config, err := PairingClientTLS(roots, target.Hostname(), offer.ServerPin)
	if err != nil {
		return tls.Certificate{}, err
	}
	config.NextProtos = []string{"http/1.1"}
	port := target.Port()
	if port == "" {
		port = "443"
	}
	ctx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	destination := net.JoinHostPort(target.Hostname(), port)
	if len(dialRoute) > 1 {
		return tls.Certificate{}, ErrPairing
	}
	if len(dialRoute) == 1 && dialRoute[0] != "" {
		destination, err = loopbackDialTarget(dialRoute[0])
		if err != nil {
			return tls.Certificate{}, err
		}
	}
	dialer := tls.Dialer{Config: config}
	raw, err := dialer.DialContext(ctx, "tcp", destination)
	if err != nil {
		return tls.Certificate{}, err
	}
	defer raw.Close()
	stop := context.AfterFunc(ctx, func() { _ = raw.Close() })
	defer stop()
	deadline, _ := ctx.Deadline()
	if err := raw.SetDeadline(deadline); err != nil {
		return tls.Certificate{}, err
	}
	proof, err := SignPairing(raw.(*tls.Conn).ConnectionState(), offer, signer)
	if err != nil {
		return tls.Certificate{}, err
	}
	payload, err := json.Marshal(proof)
	if err != nil {
		return tls.Certificate{}, err
	}
	// The proof is bound to the TLS exporter. Write it on the same connection
	// and avoid redirects and retries that could change the TLS session.
	target.Path = "/pair"
	request, err := http.NewRequestWithContext(ctx, http.MethodPost, target.String(), bytes.NewReader(payload))
	if err != nil {
		return tls.Certificate{}, err
	}
	request.Header.Set("Content-Type", "application/json")
	request.Close = true
	if err := request.Write(raw); err != nil {
		return tls.Certificate{}, err
	}
	response, err := http.ReadResponse(bufio.NewReader(raw), request)
	if err != nil {
		return tls.Certificate{}, err
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK || response.Header.Get("Content-Type") != "application/pkix-cert" {
		return tls.Certificate{}, ErrPairing
	}
	const maxCertificate = 16 << 10
	der, err := io.ReadAll(io.LimitReader(response.Body, maxCertificate+1))
	if err != nil || len(der) > maxCertificate {
		return tls.Certificate{}, ErrDeviceIssuer
	}
	leaf, err := x509.ParseCertificate(der)
	if err != nil || leaf.IsCA {
		return tls.Certificate{}, ErrDeviceIssuer
	}
	spki, err := x509.MarshalPKIXPublicKey(signer.Public())
	if err != nil || !bytes.Equal(spki, leaf.RawSubjectPublicKeyInfo) {
		return tls.Certificate{}, ErrDeviceIssuer
	}
	clientRoots := x509.NewCertPool()
	clientRoots.AddCert(authority)
	if _, err := leaf.Verify(x509.VerifyOptions{Roots: clientRoots, KeyUsages: []x509.ExtKeyUsage{x509.ExtKeyUsageClientAuth}}); err != nil {
		return tls.Certificate{}, ErrDeviceIssuer
	}
	return tls.Certificate{Certificate: [][]byte{der}, PrivateKey: signer, Leaf: leaf}, nil
}
