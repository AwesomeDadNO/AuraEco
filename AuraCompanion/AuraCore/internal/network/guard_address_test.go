package network

import "testing"

func TestGuardPrivateHostNeverSelectsWildcardOrPublicAddress(t *testing.T) {
	for _, tc := range []struct {
		ips  []string
		want string
	}{
		{[]string{"0.0.0.0/0", "8.8.8.8/32", "127.0.0.1/8"}, "127.0.0.1"},
		{[]string{"100.90.1.2/32", "192.168.10.90/24"}, "192.168.10.90"},
		{[]string{"100.90.1.2/32"}, "100.90.1.2"},
	} {
		if got := GuardPrivateHost(tc.ips); got != tc.want {
			t.Fatalf("got %q, want %q", got, tc.want)
		}
	}
}
