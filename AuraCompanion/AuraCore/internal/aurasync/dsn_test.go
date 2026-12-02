package aurasync

import "testing"

func TestFileDSN(t *testing.T) {
	for in, want := range map[string]string{
		"/Users/a b/Library/auracore/aurasync.db":               "file:///Users/a%20b/Library/auracore/aurasync.db",
		"C:/Users/Arnfinn/AppData/Roaming/auracore/aurasync.db": "file:///C:/Users/Arnfinn/AppData/Roaming/auracore/aurasync.db",
	} {
		if got := fileDSN(in); got != want {
			t.Errorf("%s: %s, want %s", in, got, want)
		}
	}
}
