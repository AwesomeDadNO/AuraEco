package liveguard

import "testing"

func TestDeviceBindRequiresAnExplicitLocalAddress(t *testing.T) {
	cases := []struct {
		address string
		allow   bool
	}{
		{"127.0.0.1:19446", true},
		{"192.168.1.2:19446", true},
		{"100.75.4.10:19446", true},
		{"[fd7a:115c:a1e0::1]:19446", true},
		{"[::1]:19446", true},
		{":19446", false},
		{"0.0.0.0:19446", false},
		{"[::]:19446", false},
		{"localhost:19446", false},
		{"8.8.8.8:19446", false},
		{"[2001:4860::8888]:19446", false},
	}
	for _, tc := range cases {
		t.Run(tc.address, func(t *testing.T) {
			if err := requireLocalBind(tc.address); (err == nil) != tc.allow {
				t.Fatalf("allowed = %t, want %t (%v)", err == nil, tc.allow, err)
			}
		})
	}
	if requireLoopback("192.168.1.2:19445") == nil {
		t.Fatal("legacy diagnostic listener must stay loopback-only")
	}
}
