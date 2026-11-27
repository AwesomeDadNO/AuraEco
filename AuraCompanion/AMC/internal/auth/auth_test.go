package auth

import (
	"testing"
	"time"
)

func TestHashVerify(t *testing.T) {
	h, s, it, err := Hash("hemmelig passord")
	if err != nil {
		t.Fatal(err)
	}
	if !Verify("hemmelig passord", h, s, it) {
		t.Fatal("correct password rejected")
	}
	if Verify("feil", h, s, it) || Verify("hemmelig passord", h, s, 0) || Verify("x", "", "", it) {
		t.Fatal("wrong input accepted")
	}
	h2, s2, _, _ := Hash("hemmelig passord")
	if h2 == h || s2 == s {
		t.Fatal("salt not random")
	}
}

func TestSessions(t *testing.T) {
	now := time.Unix(0, 0)
	s := NewSessions(time.Hour)
	s.now = func() time.Time { return now }

	a, b := s.Create(), s.Create()
	if !s.Valid(a) || !s.Valid(b) || s.Valid("") || s.Valid("nope") {
		t.Fatal("validity wrong")
	}
	now = now.Add(50 * time.Minute)
	s.Valid(a) // extends a only
	now = now.Add(20 * time.Minute)
	if !s.Valid(a) || s.Valid(b) {
		t.Fatal("sliding expiry wrong")
	}
	c := s.Create()
	s.DeleteAllExcept(c)
	if s.Valid(a) || !s.Valid(c) {
		t.Fatal("DeleteAllExcept wrong")
	}
	s.Delete(c)
	if s.Valid(c) {
		t.Fatal("Delete wrong")
	}
}

func TestLimiter(t *testing.T) {
	now := time.Unix(0, 0)
	l := NewLimiter(3, time.Minute)
	l.now = func() time.Time { return now }
	for i := 0; i < 3; i++ {
		if b, _ := l.Blocked("ip"); b {
			t.Fatalf("blocked after %d", i)
		}
		l.Fail("ip")
	}
	if b, left := l.Blocked("ip"); !b || left != time.Minute {
		t.Fatalf("not blocked: %v %v", b, left)
	}
	if b, _ := l.Blocked("other"); b {
		t.Fatal("other key blocked")
	}
	now = now.Add(61 * time.Second)
	if b, _ := l.Blocked("ip"); b {
		t.Fatal("still blocked after window")
	}
	l.Fail("ip")
	l.Reset("ip")
	if b, _ := l.Blocked("ip"); b {
		t.Fatal("reset failed")
	}
}
