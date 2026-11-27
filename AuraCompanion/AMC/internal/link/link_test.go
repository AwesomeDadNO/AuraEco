package link

import (
	"errors"
	"net"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/AwesomeDadNO/AuraSystem/AMC/internal/config"
)

func newManager(t *testing.T) (*Manager, *config.Store, *time.Time) {
	t.Helper()
	store, err := config.Open(filepath.Join(t.TempDir(), "c.json"))
	if err != nil {
		t.Fatal(err)
	}
	now := time.Date(2026, 11, 20, 12, 0, 0, 0, time.UTC)
	m := NewManager(store)
	m.now = func() time.Time { return now }
	return m, store, &now
}

func claim(m *Manager, code, id, typ string) (string, config.Device, error) {
	return m.Claim(ClaimRequest{Code: code, DeviceID: id, Name: "Test " + typ, Type: typ}, "192.168.1.20")
}

func TestIdentity(t *testing.T) {
	m, store, _ := newManager(t)
	cfg, err := m.EnsureIdentity()
	if err != nil || !strings.HasPrefix(cfg.ServerID, "amc-") || cfg.ServerName == "" {
		t.Fatalf("cfg %+v err %v", cfg, err)
	}
	again, _ := m.EnsureIdentity()
	if again.ServerID != cfg.ServerID || store.Get().ServerID != cfg.ServerID {
		t.Fatal("server id not stable")
	}
}

func TestAdminCodePairsPhone(t *testing.T) {
	m, store, _ := newManager(t)
	c, err := m.NewCode(AdminCreator)
	if err != nil || len(c.Code) != 6 {
		t.Fatalf("code %+v err %v", c, err)
	}
	token, dev, err := claim(m, c.Code[:3]+" "+c.Code[3:], "phone-1", "phone")
	if err != nil {
		t.Fatal(err)
	}
	if !strings.HasPrefix(token, "amc_") || dev.Type != "PHONE" || !dev.CanInvite || dev.PairedVia != AdminCreator {
		t.Fatalf("token %q dev %+v", token, dev)
	}
	if strings.Contains(store.Get().Devices["phone-1"].TokenHash, token) {
		t.Fatal("token stored in clear")
	}
	if got, ok := m.Authenticate(token, "192.168.1.20"); !ok || got.ID != "phone-1" {
		t.Fatal("token not accepted")
	}
	if _, ok := m.Authenticate("amc_wrong", ""); ok {
		t.Fatal("wrong token accepted")
	}
	if m.LastSeen()["phone-1"].IP != "192.168.1.20" {
		t.Fatal("last seen not recorded")
	}

	// Single use; shown as claimed to the admin until it lapses.
	if _, _, err := claim(m, c.Code, "phone-2", "PHONE"); !errors.Is(err, ErrBadCode) {
		t.Fatalf("reused code: %v", err)
	}
	if cur := m.CurrentCode(AdminCreator); cur == nil || cur.ClaimedBy != "phone-1" {
		t.Fatalf("current %+v", cur)
	}
}

func TestPhoneInvitesTV(t *testing.T) {
	m, _, _ := newManager(t)
	admin, _ := m.NewCode(AdminCreator)
	_, phone, _ := claim(m, admin.Code, "phone-1", "PHONE")

	invite, err := m.NewCode(phone.ID)
	if err != nil {
		t.Fatal(err)
	}
	tvToken, tv, err := claim(m, invite.Code, "tv-1", "TV")
	if err != nil {
		t.Fatal(err)
	}
	if tv.PairedVia != "phone-1" || tv.CanInvite {
		t.Fatalf("tv %+v", tv)
	}
	// A TV may not invite by default; the admin can allow it.
	if _, err := m.NewCode(tv.ID); !errors.Is(err, ErrNotAllowed) {
		t.Fatalf("tv invite: %v", err)
	}
	if err := m.SetCanInvite(tv.ID, true); err != nil {
		t.Fatal(err)
	}
	if _, err := m.NewCode(tv.ID); err != nil {
		t.Fatalf("allowed tv invite: %v", err)
	}
	// Removing the TV kills its token.
	if err := m.Remove(tv.ID); err != nil {
		t.Fatal(err)
	}
	if _, ok := m.Authenticate(tvToken, ""); ok {
		t.Fatal("removed device still authenticates")
	}
	if _, err := m.NewCode("nobody"); !errors.Is(err, ErrUnknownCode) {
		t.Fatalf("unknown creator: %v", err)
	}
}

func TestRepairReplacesToken(t *testing.T) {
	m, _, _ := newManager(t)
	c1, _ := m.NewCode(AdminCreator)
	old, _, _ := claim(m, c1.Code, "phone-1", "PHONE")
	c2, _ := m.NewCode(AdminCreator)
	fresh, _, _ := claim(m, c2.Code, "phone-1", "PHONE")
	if _, ok := m.Authenticate(old, ""); ok {
		t.Fatal("old token survived re-pairing")
	}
	if _, ok := m.Authenticate(fresh, ""); !ok {
		t.Fatal("new token rejected")
	}
}

func TestNewCodeReplacesCreatorsOldCode(t *testing.T) {
	m, _, _ := newManager(t)
	c1, _ := m.NewCode(AdminCreator)
	c2, _ := m.NewCode(AdminCreator)
	if c1.Code != c2.Code {
		if _, _, err := claim(m, c1.Code, "p", "PHONE"); !errors.Is(err, ErrBadCode) {
			t.Fatalf("old code still valid: %v", err)
		}
	}
	m.CancelCode(AdminCreator)
	if m.CurrentCode(AdminCreator) != nil {
		t.Fatal("cancel failed")
	}
}

func TestCodeExpires(t *testing.T) {
	m, _, now := newManager(t)
	c, _ := m.NewCode(AdminCreator)
	*now = now.Add(CodeLifetime + time.Second)
	if _, _, err := claim(m, c.Code, "p", "PHONE"); !errors.Is(err, ErrBadCode) {
		t.Fatalf("expired code: %v", err)
	}
}

func TestBadDevice(t *testing.T) {
	m, _, _ := newManager(t)
	c, _ := m.NewCode(AdminCreator)
	for _, req := range []ClaimRequest{
		{Code: c.Code, DeviceID: "bad id!", Name: "x", Type: "PHONE"},
		{Code: c.Code, DeviceID: "ok", Name: "  ", Type: "PHONE"},
		{Code: c.Code, DeviceID: "ok", Name: "x", Type: "TOASTER"},
	} {
		if _, _, err := m.Claim(req, ""); !errors.Is(err, ErrBadDevice) {
			t.Fatalf("%+v: %v", req, err)
		}
	}
	// A bad request does not burn the code.
	if _, _, err := claim(m, c.Code, "ok", "TV"); err != nil {
		t.Fatalf("code burnt by bad request: %v", err)
	}
}

func TestGuessingCancelsAllCodes(t *testing.T) {
	m, _, _ := newManager(t)
	c, _ := m.NewCode(AdminCreator)
	var err error
	for i := 0; i < maxFailures; i++ {
		_, _, err = claim(m, "000000", "p", "PHONE")
	}
	if !errors.Is(err, ErrTooMany) {
		t.Fatalf("last err %v", err)
	}
	if _, _, err := claim(m, c.Code, "p", "PHONE"); err == nil {
		t.Fatal("code survived a guessing attack")
	}
}

func TestCleanName(t *testing.T) {
	if got := CleanName(" Stue\n-TV "); got != "Stue-TV" {
		t.Fatalf("got %q", got)
	}
	if got := CleanName(strings.Repeat("æ", 60)); len([]rune(got)) != 48 {
		t.Fatalf("len %d", len([]rune(got)))
	}
}

func TestJoinFieldsMatchesCoretex(t *testing.T) {
	if got := joinFields("1", "amc-x", "A|B%C", "SERVER", "8484"); got != "1|amc-x|A%7CB%25C|SERVER|8484" {
		t.Fatalf("got %q", got)
	}
}

// Sends the exact probe coretex's TcpTransport.startDiscovery sends.
func TestDiscoveryAnswersAuraProbe(t *testing.T) {
	d, err := ListenDiscovery(0, func() (string, string, int) { return "amc-abc", "AMC (stue)", 8484 })
	if err != nil {
		t.Fatal(err)
	}
	defer d.Close()
	go d.Serve()

	port := d.Addr().(*net.UDPAddr).Port
	conn, err := net.DialUDP("udp4", nil, &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: port})
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(2 * time.Second))

	conn.Write([]byte("something else"))
	conn.Write([]byte("AURA-DISCOVER|1"))
	buf := make([]byte, 512)
	n, err := conn.Read(buf)
	if err != nil {
		t.Fatal(err)
	}
	if got := string(buf[:n]); got != "AURA-HERE|1|amc-abc|AMC (stue)|SERVER|8484" {
		t.Fatalf("reply %q", got)
	}
}
