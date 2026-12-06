package auraguard

import (
	"context"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"io"
	"net"
	"net/http"
	"net/url"
	"strings"
	"time"
)

// DeviceHTTP uses the normal AuraCore HTTP protocol over a pinned, mutually
// authenticated AuraGuard TLS connection. An instance is bound to one origin.
type DeviceHTTP struct {
	origin    *url.URL
	token     string
	transport *http.Transport
	client    *http.Client
}

// NewDeviceHTTP expects a previously enrolled device certificate. Use the
// same server fingerprint that was confirmed during pairing.
func NewDeviceHTTP(origin, token string, pin [sha256.Size]byte, cert tls.Certificate, roots *x509.CertPool) (*DeviceHTTP, error) {
	base, err := url.Parse(origin)
	if err != nil || base.Scheme != "https" || base.Hostname() == "" || base.User != nil ||
		(base.Path != "" && base.Path != "/") || base.RawQuery != "" || base.Fragment != "" ||
		token == "" || len(token) > 512 || strings.ContainsAny(token, "\r\n\t ") {
		return nil, errors.New("auraguard: invalid device HTTPS settings")
	}
	config, err := ClientTLS(cert, roots, base.Hostname(), pin)
	if err != nil {
		return nil, err
	}
	dialer := &net.Dialer{Timeout: 5 * time.Second, KeepAlive: 30 * time.Second}
	transport := &http.Transport{
		DialContext:           dialer.DialContext,
		TLSClientConfig:       config,
		TLSHandshakeTimeout:   5 * time.Second,
		ResponseHeaderTimeout: 15 * time.Second,
		IdleConnTimeout:       60 * time.Second,
		MaxIdleConnsPerHost:   4,
		MaxConnsPerHost:       8,
	}
	return &DeviceHTTP{origin: base, token: token, transport: transport,
		client: &http.Client{Transport: transport, CheckRedirect: func(*http.Request, []*http.Request) error {
			return http.ErrUseLastResponse
		}}}, nil
}

// Request performs a relative API call. The caller must close the response
// body. A cancelled context stops an in-progress body or event stream.
func (c *DeviceHTTP) Request(ctx context.Context, method, path string, headers http.Header, body io.Reader) (*http.Response, error) {
	relative, err := url.ParseRequestURI(path)
	if err != nil || !strings.HasPrefix(path, "/api/") || relative.IsAbs() || relative.Host != "" ||
		relative.User != nil || relative.Fragment != "" || strings.Contains(relative.Path, "\\") {
		return nil, errors.New("auraguard: invalid relative API path")
	}
	target := c.origin.ResolveReference(relative)
	if target.Host != c.origin.Host || target.Scheme != c.origin.Scheme || !strings.HasPrefix(target.Path, "/api/") {
		return nil, errors.New("auraguard: API path outside paired origin")
	}
	request, err := http.NewRequestWithContext(ctx, method, target.String(), body)
	if err != nil {
		return nil, err
	}
	for _, key := range [...]string{"Accept", "Content-Type", "Range", "If-Range", "X-Profile-ID", "X-Aura-Media-Lease"} {
		for _, value := range headers.Values(key) {
			request.Header.Add(key, value)
		}
	}
	request.Header.Set("Authorization", "Bearer "+c.token)
	return c.client.Do(request)
}

func (c *DeviceHTTP) Close() { c.transport.CloseIdleConnections() }

// RenewCertificate gets a fresh certificate for the existing device key.
// The caller can persist the returned public certificate and reopen DeviceHTTP
// with the same signer and pin once persistence succeeds.
func (c *DeviceHTTP) RenewCertificate(ctx context.Context, current tls.Certificate, authority *x509.Certificate) (tls.Certificate, error) {
	if authority == nil || len(current.Certificate) == 0 || current.PrivateKey == nil {
		return tls.Certificate{}, ErrDeviceIssuer
	}
	old, err := x509.ParseCertificate(current.Certificate[0])
	if err != nil || old.CheckSignatureFrom(authority) != nil {
		return tls.Certificate{}, ErrDeviceIssuer
	}
	response, err := c.Request(ctx, http.MethodPost, "/api/auraguard/certificate/renew", nil, nil)
	if err != nil {
		return tls.Certificate{}, err
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK || response.Header.Get("Content-Type") != "application/pkix-cert" {
		return tls.Certificate{}, ErrDeviceIssuer
	}
	der, err := io.ReadAll(io.LimitReader(response.Body, 16<<10+1))
	if err != nil || len(der) > 16<<10 {
		return tls.Certificate{}, ErrDeviceIssuer
	}
	leaf, err := x509.ParseCertificate(der)
	if err != nil || PublicKeyPin(leaf) != PublicKeyPin(old) || leaf.IsCA || !leaf.NotAfter.After(old.NotAfter) {
		return tls.Certificate{}, ErrDeviceIssuer
	}
	roots := x509.NewCertPool()
	roots.AddCert(authority)
	if _, err := leaf.Verify(x509.VerifyOptions{Roots: roots, KeyUsages: []x509.ExtKeyUsage{x509.ExtKeyUsageClientAuth}}); err != nil {
		return tls.Certificate{}, ErrDeviceIssuer
	}
	chain := append([][]byte(nil), current.Certificate...)
	chain[0] = der
	current.Certificate, current.Leaf = chain, leaf
	return current, nil
}
