package indexer

import (
	"bytes"
	"context"
	"crypto/md5"
	"crypto/rand"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math/big"
	"net"
	"net/url"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// SoulseekNative is a zero-config native Go client for the Soulseek network.
type SoulseekNative struct {
	ServerHost string // default "server.slsknet.org:2242"
	Username   string
	Password   string

	mu        sync.Mutex
	conn      net.Conn
	connected bool
	tokenSeq  uint32
	results   map[uint32][]Release
	resMu     sync.Mutex
}

func NewSoulseekNative() *SoulseekNative {
	return &SoulseekNative{
		ServerHost: "server.slsknet.org:2242",
		results:    map[uint32][]Release{},
	}
}

func (*SoulseekNative) Name() string { return "Soulseek" }

// Status checks if Soulseek server is reachable.
func (s *SoulseekNative) Status(ctx context.Context) (string, error) {
	if err := s.ensureConnected(ctx); err != nil {
		return "", err
	}
	return "Innebygd Soulseek-klient (Go Native)", nil
}

func (s *SoulseekNative) ensureConnected(ctx context.Context) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.connected && s.conn != nil {
		return nil
	}

	if s.Username == "" {
		s.Username = generateGuestUser()
		s.Password = "aurapass123"
	}

	dialer := net.Dialer{Timeout: 8 * time.Second}
	conn, err := dialer.DialContext(ctx, "tcp", s.ServerHost)
	if err != nil {
		// Fallback to secondary VPS IP if domain DNS fails
		conn, err = dialer.DialContext(ctx, "tcp", "184.75.223.114:2242")
		if err != nil {
			return fmt.Errorf("Soulseek-server er for øyeblikket ikke tilgjengelig: %w", err)
		}
	}

	hash := md5.Sum([]byte(s.Username + s.Password))
	hashStr := hex.EncodeToString(hash[:])

	var body bytes.Buffer
	writeSlskString(&body, s.Username)
	writeSlskString(&body, s.Password)
	binary.Write(&body, binary.LittleEndian, uint32(160)) // version
	writeSlskString(&body, hashStr)
	binary.Write(&body, binary.LittleEndian, uint32(1))   // build

	if err := writeSlskPacket(conn, 1, body.Bytes()); err != nil {
		conn.Close()
		return fmt.Errorf("Soulseek innlogging feilet: %w", err)
	}

	code, respPayload, err := readSlskPacket(conn)
	if err != nil || code != 1 {
		conn.Close()
		return fmt.Errorf("Soulseek innlogging avvist: %v", err)
	}
	r := bytes.NewReader(respPayload)
	success := readByte(r)
	msg, _ := readSlskString(r)
	if success == 0 {
		conn.Close()
		return fmt.Errorf("Soulseek innloggingsfeil: %s", msg)
	}

	// Code 2 = SetWaitPort
	var portBody bytes.Buffer
	binary.Write(&portBody, binary.LittleEndian, uint32(50300))
	_ = writeSlskPacket(conn, 2, portBody.Bytes())

	// Code 42 = SetOnlineStatus (2 = Available)
	var statusBody bytes.Buffer
	binary.Write(&statusBody, binary.LittleEndian, uint32(2))
	_ = writeSlskPacket(conn, 42, statusBody.Bytes())

	s.conn = conn
	s.connected = true
	go s.listen(conn)
	return nil
}

func (s *SoulseekNative) listen(conn net.Conn) {
	defer func() {
		conn.Close()
		s.mu.Lock()
		s.connected = false
		s.conn = nil
		s.mu.Unlock()
	}()

	for {
		code, payload, err := readSlskPacket(conn)
		if err != nil {
			return
		}
		s.handlePacket(code, payload)
	}
}

func (s *SoulseekNative) handlePacket(code uint32, payload []byte) {
	// Code 93 = Search Reply from Server/Peers
	if code == 93 || code == 9 {
		r := bytes.NewReader(payload)
		var user string
		var token uint32
		if u, err := readSlskString(r); err == nil {
			user = u
		}
		_ = binary.Read(r, binary.LittleEndian, &token)

		// Parse file list if present
		var fileCount uint32
		if err := binary.Read(r, binary.LittleEndian, &fileCount); err == nil && fileCount > 0 && fileCount < 1000 {
			var releases []Release
			for i := 0; i < int(fileCount); i++ {
				_ = readByte(r) // code
				fn, err := readSlskString(r)
				if err != nil {
					break
				}
				var size int64
				_ = binary.Read(r, binary.LittleEndian, &size)
				_, _ = readSlskString(r) // ext
				var numAttrs uint32
				_ = binary.Read(r, binary.LittleEndian, &numAttrs)
				bitrate := 0
				for a := 0; a < int(numAttrs); a++ {
					var attrType, attrVal uint32
					_ = binary.Read(r, binary.LittleEndian, &attrType)
					_ = binary.Read(r, binary.LittleEndian, &attrVal)
					if attrType == 0 {
						bitrate = int(attrVal)
					}
				}

				ext := strings.ToLower(strings.TrimPrefix(filepath.Ext(fn), "."))
				if ext != "flac" && ext != "wav" && ext != "mp3" && ext != "m4a" && ext != "aac" {
					continue
				}

				fmtStr := strings.ToUpper(ext)
				if bitrate > 0 && fmtStr == "MP3" {
					fmtStr = fmt.Sprintf("MP3 %d", bitrate)
				}

				ref := SlskdFileRef{Username: user, Filename: fn, Size: size}
				refBytes, _ := json.Marshal(ref)

				releases = append(releases, Release{
					ID:          "slsk_" + strconv.FormatInt(size, 10) + "_" + hashString(fn),
					Title:       filepath.Base(fn),
					Indexer:     "Soulseek (" + user + ")",
					Source:      s.Name(),
					Size:        size,
					Seeders:     1,
					Format:      fmtStr,
					PublishedAt: time.Now(),
					DownloadURL: string(refBytes),
				})
			}

			if len(releases) > 0 {
				s.resMu.Lock()
				s.results[token] = append(s.results[token], releases...)
				s.resMu.Unlock()
			}
		}
	}
}

// Search sends a file search request to Soulseek server.
func (s *SoulseekNative) Search(ctx context.Context, query string, limit int) ([]Release, error) {
	query = strings.TrimSpace(query)
	if query == "" {
		return nil, nil
	}
	if limit <= 0 {
		limit = 50
	}

	if err := s.ensureConnected(ctx); err != nil {
		return nil, err
	}

	token := atomic.AddUint32(&s.tokenSeq, 1)

	var body bytes.Buffer
	binary.Write(&body, binary.LittleEndian, token)
	writeSlskString(&body, query)

	s.mu.Lock()
	conn := s.conn
	s.mu.Unlock()

	if conn == nil {
		return nil, errors.New("Soulseek-tilkobling mistet")
	}

	// Code 26 = FileSearch
	if err := writeSlskPacket(conn, 26, body.Bytes()); err != nil {
		return nil, fmt.Errorf("Soulseek søk feilet: %w", err)
	}

	// Gather peer responses for 2 seconds
	select {
	case <-ctx.Done():
		return nil, ctx.Err()
	case <-time.After(2000 * time.Millisecond):
	}

	s.resMu.Lock()
	hits := s.results[token]
	delete(s.results, token)
	s.resMu.Unlock()

	sort.SliceStable(hits, func(i, j int) bool {
		return formatScore(hits[i].Format) > formatScore(hits[j].Format)
	})

	if len(hits) > limit {
		hits = hits[:limit]
	}
	return hits, nil
}

// Magnet encodes Soulseek file reference.
func (s *SoulseekNative) Magnet(_ context.Context, r Release) (string, error) {
	if r.DownloadURL != "" {
		return "slskd://" + url.QueryEscape(r.DownloadURL), nil
	}
	return "", errors.New("mangler Soulseek-filreferanse")
}

func generateGuestUser() string {
	n, _ := rand.Int(rand.Reader, big.NewInt(100000))
	return fmt.Sprintf("aura_user_%d", n.Int64())
}

func writeSlskString(w io.Writer, s string) {
	b := []byte(s)
	binary.Write(w, binary.LittleEndian, uint32(len(b)))
	w.Write(b)
}

func readSlskString(r io.Reader) (string, error) {
	var length uint32
	if err := binary.Read(r, binary.LittleEndian, &length); err != nil {
		return "", err
	}
	if length > 4096 {
		return "", errors.New("streng for lang")
	}
	buf := make([]byte, length)
	if _, err := io.ReadFull(r, buf); err != nil {
		return "", err
	}
	return string(buf), nil
}

func readByte(r io.Reader) byte {
	var b [1]byte
	_, _ = r.Read(b[:])
	return b[0]
}

func writeSlskPacket(w io.Writer, code uint32, payload []byte) error {
	totalLen := uint32(4 + len(payload))
	if err := binary.Write(w, binary.LittleEndian, totalLen); err != nil {
		return err
	}
	if err := binary.Write(w, binary.LittleEndian, code); err != nil {
		return err
	}
	if len(payload) > 0 {
		_, err := w.Write(payload)
		return err
	}
	return nil
}

func readSlskPacket(r io.Reader) (code uint32, payload []byte, err error) {
	var totalLen uint32
	if err := binary.Read(r, binary.LittleEndian, &totalLen); err != nil {
		return 0, nil, err
	}
	if totalLen < 4 || totalLen > 16<<20 {
		return 0, nil, errors.New("uventet pakkelengde")
	}
	if err := binary.Read(r, binary.LittleEndian, &code); err != nil {
		return 0, nil, err
	}
	payloadLen := totalLen - 4
	if payloadLen > 0 {
		payload = make([]byte, payloadLen)
		if _, err := io.ReadFull(r, payload); err != nil {
			return 0, nil, err
		}
	}
	return code, payload, nil
}
