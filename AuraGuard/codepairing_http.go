package auraguard

import (
	"bytes"
	"context"
	"crypto/tls"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/url"
	"time"
)

type CodePairedIdentity struct {
	Address  string `json:"address"`
	Pin      string `json:"pin"`
	ServerID string `json:"server_id"`
}

// VerifyPairingCode sends only PAKE public values over this untrusted bootstrap transport.
// The code, bearer tokens and device certificates never travel through this client.
// The returned HTTPS key is authenticated by the code, then normal pinned TLS performs the actual claim.
func VerifyPairingCode(ctx context.Context, origin, code string) (CodePairedIdentity, error) {
	var identity CodePairedIdentity
	u, err := url.Parse(origin)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Hostname() == "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" || (u.Path != "" && u.Path != "/") || !codePattern.MatchString(code) {
		return identity, ErrCodePairing
	}
	transport := &http.Transport{TLSClientConfig: &tls.Config{MinVersion: tls.VersionTLS13, InsecureSkipVerify: true}, Proxy: nil}
	defer transport.CloseIdleConnections()
	client := &http.Client{Transport: transport, Timeout: 15 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return errors.New("pairing redirect refused") }}
	post := func(path string, body, out any) error {
		data, err := json.Marshal(body)
		if err != nil {
			return err
		}
		endpoint := *u
		endpoint.Path = path
		req, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint.String(), bytes.NewReader(data))
		if err != nil {
			return err
		}
		req.Header.Set("Content-Type", "application/json")
		response, err := client.Do(req)
		if err != nil {
			return err
		}
		defer response.Body.Close()
		if response.StatusCode != http.StatusOK {
			return ErrCodePairing
		}
		return json.NewDecoder(io.LimitReader(response.Body, 64*1024)).Decode(out)
	}
	var challenge struct {
		CodeChallenge
		Others []CodeChallenge `json:"others,omitempty"`
	}
	if err = post("/api/v1/link/code/start", struct{}{}, &challenge); err != nil {
		return identity, err
	}
	if len(challenge.Others) > 15 {
		return identity, ErrCodePairing
	}
	provers := make(map[string]*CodePairingClient)
	var answer struct {
		CodeAnswer
		Others []CodeAnswer `json:"others,omitempty"`
	}
	for i, ch := range append([]CodeChallenge{challenge.CodeChallenge}, challenge.Others...) {
		prover, proof, err := AnswerCodePairing(code, ch)
		if err != nil {
			return identity, err
		}
		if _, exists := provers[ch.Session]; exists {
			return identity, ErrCodePairing
		}
		provers[ch.Session] = prover
		if i == 0 {
			answer.CodeAnswer = proof
		} else {
			answer.Others = append(answer.Others, proof)
		}
	}
	var reply struct {
		CodeConfirmation
		Session string `json:"session"`
	}
	if err = post("/api/v1/link/code/finish", answer, &reply); err != nil {
		return identity, err
	}
	prover := provers[reply.Session]
	if prover == nil {
		return identity, ErrCodePairing
	}
	plain, err := prover.Open(reply.CodeConfirmation)
	if err != nil {
		return identity, err
	}
	defer clear(plain)
	if err = json.Unmarshal(plain, &identity); err != nil {
		return CodePairedIdentity{}, err
	}
	target, err := url.Parse(identity.Address)
	pin, pinErr := base64.StdEncoding.DecodeString(identity.Pin)
	if err != nil || target.Scheme != "https" || target.Hostname() == "" || target.User != nil || target.RawQuery != "" || target.Fragment != "" || target.Path != "" || pinErr != nil || len(pin) != 32 || identity.ServerID == "" {
		return CodePairedIdentity{}, ErrCodePairing
	}
	return identity, nil
}
