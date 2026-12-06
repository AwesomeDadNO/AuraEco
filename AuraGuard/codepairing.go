package auraguard

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/hkdf"
	"crypto/pbkdf2"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/json"
	"errors"
	"math/big"
	"regexp"
	"sync"
	"time"

	"github.com/1Password/srp"
)

const codePairContext = "AuraCore code pairing v1"

var ErrCodePairing = errors.New("pairing code verification failed")
var codePattern = regexp.MustCompile(`^[0-9]{6}$`)

type CodeChallenge struct {
	Session string `json:"session"`
	Salt    []byte `json:"salt"`
	Public  []byte `json:"public"`
}
type CodeAnswer struct {
	Session string `json:"session"`
	Public  []byte `json:"public"`
	Proof   []byte `json:"proof"`
}
type CodeConfirmation struct {
	Proof  []byte `json:"proof"`
	Nonce  []byte `json:"nonce"`
	Sealed []byte `json:"sealed"`
}
type CodePairingSession struct {
	mu        sync.Mutex
	srp       *srp.SRP
	challenge CodeChallenge
	expires   time.Time
	used      bool
}
type CodePairingClient struct {
	srp       *srp.SRP
	challenge CodeChallenge
	answer    CodeAnswer
}

func codeClient(code string, salt []byte) (*srp.SRP, error) {
	if !codePattern.MatchString(code) || len(salt) != 32 {
		return nil, ErrCodePairing
	}
	x, err := pbkdf2.Key(sha256.New, codePairContext+"\x00"+code, salt, 100_000, 32)
	if err != nil {
		return nil, err
	}
	defer clear(x)
	c := srp.NewSRPClient(srp.KnownGroups[srp.RFC5054Group3072], new(big.Int).SetBytes(x), nil)
	if c == nil {
		return nil, ErrCodePairing
	}
	return c, nil
}
func NewCodePairing(code string) (*CodePairingSession, CodeChallenge, error) {
	salt := make([]byte, 32)
	id := make([]byte, 32)
	if _, err := rand.Read(salt); err != nil {
		return nil, CodeChallenge{}, err
	}
	if _, err := rand.Read(id); err != nil {
		return nil, CodeChallenge{}, err
	}
	c, err := codeClient(code, salt)
	if err != nil {
		return nil, CodeChallenge{}, err
	}
	v, err := c.Verifier()
	if err != nil {
		return nil, CodeChallenge{}, err
	}
	s := srp.NewSRPServer(srp.KnownGroups[srp.RFC5054Group3072], v, nil)
	if s == nil {
		return nil, CodeChallenge{}, ErrCodePairing
	}
	b := s.EphemeralPublic()
	if b == nil {
		return nil, CodeChallenge{}, ErrCodePairing
	}
	challenge := CodeChallenge{base64.RawURLEncoding.EncodeToString(id), salt, b.Bytes()}
	return &CodePairingSession{srp: s, challenge: challenge, expires: time.Now().Add(time.Minute)}, challenge, nil
}
func AnswerCodePairing(code string, ch CodeChallenge) (*CodePairingClient, CodeAnswer, error) {
	if len(ch.Session) != 43 || len(ch.Public) == 0 || len(ch.Public) > 384 {
		return nil, CodeAnswer{}, ErrCodePairing
	}
	c, err := codeClient(code, ch.Salt)
	if err != nil {
		return nil, CodeAnswer{}, err
	}
	if err = c.SetOthersPublic(new(big.Int).SetBytes(ch.Public)); err != nil {
		return nil, CodeAnswer{}, ErrCodePairing
	}
	if _, err = c.Key(); err != nil {
		return nil, CodeAnswer{}, err
	}
	proof, err := c.M(ch.Salt, codePairContext)
	if err != nil {
		return nil, CodeAnswer{}, err
	}
	answer := CodeAnswer{ch.Session, c.EphemeralPublic().Bytes(), proof}
	return &CodePairingClient{c, ch, answer}, answer, nil
}
func codeAAD(ch CodeChallenge, a CodeAnswer) []byte {
	b, _ := json.Marshal([]any{codePairContext, ch.Session, ch.Salt, ch.Public, a.Public})
	return b
}
func codeCipher(s *srp.SRP) (cipher.AEAD, error) {
	k, err := s.Key()
	if err != nil {
		return nil, err
	}
	key, err := hkdf.Key(sha256.New, k, nil, codePairContext, 32)
	if err != nil {
		return nil, err
	}
	defer clear(key)
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	return cipher.NewGCM(block)
}
func (s *CodePairingSession) Finish(a CodeAnswer, identity []byte) (CodeConfirmation, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.used || time.Now().After(s.expires) || a.Session != s.challenge.Session {
		return CodeConfirmation{}, ErrCodePairing
	}
	s.used = true
	if len(a.Public) == 0 || len(a.Public) > 384 || len(a.Proof) != 32 {
		return CodeConfirmation{}, ErrCodePairing
	}
	if err := s.srp.SetOthersPublic(new(big.Int).SetBytes(a.Public)); err != nil {
		return CodeConfirmation{}, ErrCodePairing
	}
	if _, err := s.srp.Key(); err != nil {
		return CodeConfirmation{}, ErrCodePairing
	}
	// Client proves first. Never publish a server proof usable for offline guesses of a six-digit code.
	want, err := s.srp.M(s.challenge.Salt, codePairContext)
	if err != nil || subtle.ConstantTimeCompare(want, a.Proof) != 1 {
		return CodeConfirmation{}, ErrCodePairing
	}
	proof, err := s.srp.ClientProof()
	if err != nil {
		return CodeConfirmation{}, err
	}
	box, err := codeCipher(s.srp)
	if err != nil {
		return CodeConfirmation{}, err
	}
	nonce := make([]byte, box.NonceSize())
	if _, err = rand.Read(nonce); err != nil {
		return CodeConfirmation{}, err
	}
	return CodeConfirmation{proof, nonce, box.Seal(nil, nonce, identity, codeAAD(s.challenge, a))}, nil
}
func (c *CodePairingClient) Open(reply CodeConfirmation) ([]byte, error) {
	// Upstream names M the server proof, but this wrapper deliberately sends M from the client first.
	if !c.srp.GoodServerProof(c.challenge.Salt, codePairContext, c.answer.Proof) {
		return nil, ErrCodePairing
	}
	want, err := c.srp.ClientProof()
	if err != nil || subtle.ConstantTimeCompare(want, reply.Proof) != 1 {
		return nil, ErrCodePairing
	}
	box, err := codeCipher(c.srp)
	if err != nil {
		return nil, err
	}
	if len(reply.Nonce) != box.NonceSize() || len(reply.Sealed) > 8192 {
		return nil, ErrCodePairing
	}
	return box.Open(nil, reply.Nonce, reply.Sealed, codeAAD(c.challenge, c.answer))
}
