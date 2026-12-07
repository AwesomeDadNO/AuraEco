package web

import (
	"auraguard"
	"encoding/json"
	"net"
	"net/http"
	"strconv"
	"sync"
	"time"
)

type pendingCodePair struct {
	state        *auraguard.CodePairingSession
	code, ip     string
	expires      time.Time
	alternatives map[string]pendingCodePair
}
type codePairState struct {
	mu      sync.Mutex
	pending map[string]pendingCodePair
}

func (s *Server) codePairStart(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	ip := clientIP(r)
	if s.guard.LockedFor("claim:"+ip) > 0 {
		writeErr(w, 429, "Too many pairing attempts. Try again later.")
		return
	}
	port, pin, _ := s.TLSStatus()
	if port == 0 || pin == "" {
		writeErr(w, 503, "Enable HTTPS on AuraCore before pairing.")
		return
	}
	codes := s.devices.PairingCodesForBootstrap()
	if len(codes) == 0 {
		writeErr(w, 404, "Create a new pairing code in AuraCore.")
		return
	}
	s.codePairs.mu.Lock()
	defer s.codePairs.mu.Unlock()
	if s.codePairs.pending == nil {
		s.codePairs.pending = make(map[string]pendingCodePair)
	}
	perIP := 0
	for id, p := range s.codePairs.pending {
		if time.Now().After(p.expires) {
			delete(s.codePairs.pending, id)
		} else if p.ip == ip {
			perIP++
		}
	}
	if len(s.codePairs.pending) >= 16 || perIP >= 4 {
		writeErr(w, 429, "Too many pending pairing attempts. Try again shortly.")
		return
	}
	if len(codes) > 16 {
		writeErr(w, 429, "Too many active pairing codes. Let older codes expire and try again.")
		return
	}
	var challenge struct {
		auraguard.CodeChallenge
		Others []auraguard.CodeChallenge `json:"others,omitempty"`
	}
	var group pendingCodePair
	for i, code := range codes {
		state, ch, err := auraguard.NewCodePairing(code.Code)
		if err != nil {
			writeErr(w, 500, "Could not start code verification.")
			return
		}
		expires := time.Now().Add(time.Minute)
		if code.ExpiresAt.Before(expires) {
			expires = code.ExpiresAt
		}
		entry := pendingCodePair{state: state, code: code.Code, ip: ip, expires: expires}
		if i == 0 {
			challenge.CodeChallenge = ch
			group = entry
			group.alternatives = make(map[string]pendingCodePair)
		} else {
			challenge.Others = append(challenge.Others, ch)
			group.alternatives[ch.Session] = entry
		}
	}
	s.codePairs.pending[challenge.Session] = group
	writeJSON(w, 200, challenge)
}
func (s *Server) codePairFinish(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	var answer struct {
		auraguard.CodeAnswer
		Others []auraguard.CodeAnswer `json:"others,omitempty"`
	}
	if !readJSON(w, r, &answer) {
		return
	}
	ip := clientIP(r)
	if s.guard.LockedFor("claim:"+ip) > 0 {
		writeErr(w, 429, "Too many pairing attempts. Try again later.")
		return
	}
	s.codePairs.mu.Lock()
	p, ok := s.codePairs.pending[answer.Session]
	delete(s.codePairs.pending, answer.Session)
	s.codePairs.mu.Unlock()
	if !ok || p.ip != ip || time.Now().After(p.expires) {
		writeErr(w, 403, "The pairing code is wrong or has expired.")
		return
	}
	port, pin, _ := s.TLSStatus()
	host := pairingHost(r.Host)
	if port == 0 || pin == "" || host == "" {
		writeErr(w, 503, "HTTPS is unavailable.")
		return
	}
	identity, _ := json.Marshal(map[string]any{"address": "https://" + net.JoinHostPort(host, strconv.Itoa(port)), "pin": pin, "server_id": s.store.Get().ServerID})
	if len(answer.Others) > 15 {
		writeErr(w, 400, "Invalid pairing exchange.")
		return
	}
	answers := append([]auraguard.CodeAnswer{answer.CodeAnswer}, answer.Others...)
	candidates := p.alternatives
	primary := p
	primary.alternatives = nil
	candidates[answer.Session] = primary
	for _, proof := range answers {
		entry, exists := candidates[proof.Session]
		if !exists || time.Now().After(entry.expires) || !s.devices.PairingCodeActive(entry.code) {
			continue
		}
		result, err := entry.state.Finish(proof, identity)
		if err == nil {
			writeJSON(w, 200, struct {
				auraguard.CodeConfirmation
				Session string `json:"session"`
			}{result, proof.Session})
			return
		}
	}
	s.guard.Record("pairing_failed", ip, "wrong code proof")
	s.guard.Fail("claim:"+ip, 8, 5*time.Minute)
	if s.guard.TooManyClaims() {
		s.devices.CancelCodes()
	}
	writeErr(w, 403, "The pairing code is wrong or has expired.")
}
