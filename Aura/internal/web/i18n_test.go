package web

import (
	"encoding/json"
	"regexp"
	"sort"
	"strings"
	"testing"
)

// TestTranslationsComplete checks that every string the dashboard translates (t('…'), N('…'),
// tn(n, '…', '…'), the menu labels and data-i18n attributes) exists in every language in
// ui/i18n.js, with the same {placeholders}.
func TestTranslationsComplete(t *testing.T) {
	js, err := uiFiles.ReadFile("ui/app.js")
	if err != nil {
		t.Fatal(err)
	}
	setupJS, err := uiFiles.ReadFile("ui/setup.js")
	if err != nil {
		t.Fatal(err)
	}
	js = append(append(js, '\n'), setupJS...)
	html, _ := uiFiles.ReadFile("ui/index.html")
	i18n, err := uiFiles.ReadFile("ui/i18n.js")
	if err != nil {
		t.Fatal(err)
	}

	keys := map[string]bool{}
	str := `'((?:[^'\\]|\\.)*)'`
	for _, re := range []*regexp.Regexp{
		regexp.MustCompile(`\b[tN]\(` + str),
		regexp.MustCompile(`\['\w+', '([^']+)', 'M`),
	} {
		for _, m := range re.FindAllStringSubmatch(string(js), -1) {
			keys[strings.ReplaceAll(m[1], `\'`, `'`)] = true
		}
	}
	for _, m := range regexp.MustCompile(`\btn\([^,]+,\s*`+str+`,\s*`+str+`\)`).FindAllStringSubmatch(string(js), -1) {
		keys[m[1]], keys[m[2]] = true, true
	}
	for _, m := range regexp.MustCompile(`data-i18n(?:-label|-placeholder)?="([^"]+)"`).FindAllStringSubmatch(string(html), -1) {
		keys[m[1]] = true
	}
	if len(keys) < 100 {
		t.Fatalf("found only %d strings; the extraction patterns no longer match app.js", len(keys))
	}

	src := string(i18n)
	start := strings.Index(src, "window.AURA_I18N = ")
	if start < 0 {
		t.Fatal("window.AURA_I18N not found")
	}
	body := strings.TrimSpace(src[start+len("window.AURA_I18N = "):])
	body = strings.TrimSuffix(body, ";")
	body = regexp.MustCompile(`,\s*}$`).ReplaceAllString(body, "}") // trailing comma after the last language
	var dicts map[string]map[string]string
	if err := json.Unmarshal([]byte(body), &dicts); err != nil {
		t.Fatalf("i18n.js is not in the expected format: %v", err)
	}
	if len(dicts) < 12 {
		t.Fatalf("expected the 12 AuraBox languages besides English, got %d", len(dicts))
	}

	ph := regexp.MustCompile(`\{\w+\}`)
	sorted := func(s string) string { p := ph.FindAllString(s, -1); sort.Strings(p); return strings.Join(p, ",") }
	for lang, dict := range dicts {
		for key := range keys {
			tr, ok := dict[key]
			if !ok {
				t.Errorf("%s: missing translation for %q", lang, key)
				continue
			}
			if sorted(tr) != sorted(key) {
				t.Errorf("%s: placeholders differ for %q: %q", lang, key, tr)
			}
		}
	}
}
