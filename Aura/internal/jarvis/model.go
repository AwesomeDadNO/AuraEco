package jarvis

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"strings"
	"time"
)

type localModel struct {
	endpoint string
	model    string
	client   *http.Client
}

func loopback(host string) bool {
	ip, err := netip.ParseAddr(host)
	return err == nil && ip.Zone() == "" && ip.IsLoopback()
}

func newLocalModel(address, model string) (*localModel, error) {
	endpoint, err := url.Parse(address)
	if err != nil || endpoint.Scheme != "http" || !loopback(endpoint.Hostname()) ||
		endpoint.User != nil || endpoint.RawQuery != "" || endpoint.Fragment != "" {
		return nil, errors.New("Jarvis only permits HTTP to a literal loopback address")
	}
	endpoint.Path = strings.TrimSuffix(strings.TrimSuffix(endpoint.Path, "/"), "/v1") + "/v1/chat/completions"
	transport := &http.Transport{
		DialContext: func(ctx context.Context, network, address string) (net.Conn, error) {
			host, _, err := net.SplitHostPort(address)
			if err != nil || !loopback(host) {
				return nil, errors.New("Jarvis blocked non-loopback connection")
			}
			return (&net.Dialer{Timeout: 3 * time.Second}).DialContext(ctx, network, address)
		},
	}
	return &localModel{endpoint.String(), model, &http.Client{
		Transport: transport, Timeout: 90 * time.Second,
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}}, nil
}

func (m *localModel) chat(ctx context.Context, system, message string) (string, error) {
	payload, err := json.Marshal(map[string]any{
		"model": m.model, "stream": false,
		"messages": []map[string]string{{"role": "system", "content": system}, {"role": "user", "content": message}},
	})
	if err != nil {
		return "", err
	}
	request, err := http.NewRequestWithContext(ctx, http.MethodPost, m.endpoint, bytes.NewReader(payload))
	if err != nil {
		return "", err
	}
	request.Header.Set("Content-Type", "application/json")
	response, err := m.client.Do(request)
	if err != nil {
		return "", errors.New("the local model could not be reached")
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK {
		return "", errors.New("the local model rejected the request")
	}
	var result struct {
		Choices []struct{ Message struct{ Content string } }
	}
	if err := json.NewDecoder(io.LimitReader(response.Body, 1<<20)).Decode(&result); err != nil || len(result.Choices) == 0 {
		return "", errors.New("the local model returned an invalid response")
	}
	answer := strings.TrimSpace(result.Choices[0].Message.Content)
	if answer == "" {
		return "", errors.New("the local model returned an empty response")
	}
	return answer, nil
}
