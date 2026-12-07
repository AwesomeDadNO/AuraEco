package jarvis

import (
	"bufio"
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"go/ast"
	"go/parser"
	"go/token"
	"io"
	"io/fs"
	"net"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
)

type Evidence struct {
	Source          string  `json:"source"`
	Line            int     `json:"line"`
	ObservedAt      string  `json:"observed_at"`
	Subject         string  `json:"subject"`
	Finding         string  `json:"finding"`
	Severity        string  `json:"severity"`
	Classification  string  `json:"classification"`
	Confidence      float64 `json:"confidence"`
	ExceptionReason string  `json:"exception_reason,omitempty"`
}

type indexedFile struct {
	Path     string `json:"path"`
	SHA256   string `json:"sha256"`
	Language string `json:"language"`
	Lines    int    `json:"lines"`
}

type symbolRecord struct {
	File string `json:"file"`
	Name string `json:"name"`
	Kind string `json:"kind"`
	Line int    `json:"line"`
}

type configRecord struct {
	File  string `json:"file"`
	Line  int    `json:"line"`
	Key   string `json:"key"`
	Value string `json:"value"`
}

type moduleTagRecord struct {
	File string `json:"file"`
	Line int    `json:"line"`
	Tag  string `json:"tag"`
}

type networkEndpointRecord struct {
	File    string `json:"file"`
	Line    int    `json:"line"`
	Kind    string `json:"kind"`
	Network string `json:"network,omitempty"`
	Address string `json:"address"`
}

type reviewIndex struct {
	Files            []indexedFile           `json:"files"`
	Symbols          []symbolRecord          `json:"symbols"`
	Configs          []configRecord          `json:"configs"`
	ModuleTags       []moduleTagRecord       `json:"module_tags"`
	NetworkEndpoints []networkEndpointRecord `json:"network_endpoints"`
	Evidence         []Evidence              `json:"evidence"`
}

func buildIndex(ctx context.Context, root string) (reviewIndex, error) {
	index := reviewIndex{}
	err := filepath.WalkDir(root, func(path string, entry fs.DirEntry, walkErr error) error {
		if walkErr != nil {
			return walkErr
		}
		if err := ctx.Err(); err != nil {
			return err
		}
		if entry.IsDir() {
			if path != root && skipReviewDir(entry.Name()) {
				return filepath.SkipDir
			}
			return nil
		}
		if !entry.Type().IsRegular() {
			return nil
		}
		ext := strings.ToLower(filepath.Ext(entry.Name()))
		if ext != ".go" && !configExtension(ext) {
			return nil
		}
		info, err := entry.Info()
		if err != nil {
			return err
		}
		if info.Size() > 2<<20 {
			return nil
		}
		content, err := os.ReadFile(path)
		if err != nil {
			return err
		}
		rel, err := filepath.Rel(root, path)
		if err != nil {
			return err
		}
		rel = filepath.ToSlash(rel)
		sum := sha256.Sum256(content)
		lines := strings.Count(string(content), "\n")
		if len(content) > 0 && content[len(content)-1] != '\n' {
			lines++
		}
		language := ext
		if ext == ".go" {
			language = "go"
		}
		index.Files = append(index.Files, indexedFile{rel, hex.EncodeToString(sum[:]), language, lines})
		if ext == ".go" {
			symbols, err := goSymbols(rel, content)
			if err != nil {
				return err
			}
			index.Symbols = append(index.Symbols, symbols...)
			index.ModuleTags = append(index.ModuleTags, goModuleTags(rel, content)...)
			evidence, endpoints := securityEvidence(rel, content)
			if strings.HasSuffix(rel, "_test.go") {
				evidence = nil
			}
			index.Evidence = append(index.Evidence, evidence...)
			index.NetworkEndpoints = append(index.NetworkEndpoints, endpoints...)
			return nil
		}
		configs, evidence, err := parseConfig(rel, content)
		if err != nil {
			return err
		}
		index.Configs = append(index.Configs, configs...)
		index.Evidence = append(index.Evidence, evidence...)
		return nil
	})
	if err != nil {
		return index, err
	}
	sort.Slice(index.Files, func(i, j int) bool { return index.Files[i].Path < index.Files[j].Path })
	sort.Slice(index.Symbols, func(i, j int) bool {
		if index.Symbols[i].File == index.Symbols[j].File {
			return index.Symbols[i].Line < index.Symbols[j].Line
		}
		return index.Symbols[i].File < index.Symbols[j].File
	})
	sort.Slice(index.Configs, func(i, j int) bool {
		if index.Configs[i].File == index.Configs[j].File {
			return index.Configs[i].Line < index.Configs[j].Line
		}
		return index.Configs[i].File < index.Configs[j].File
	})
	sort.Slice(index.ModuleTags, func(i, j int) bool {
		if index.ModuleTags[i].File == index.ModuleTags[j].File {
			return index.ModuleTags[i].Line < index.ModuleTags[j].Line
		}
		return index.ModuleTags[i].File < index.ModuleTags[j].File
	})
	sort.Slice(index.NetworkEndpoints, func(i, j int) bool {
		if index.NetworkEndpoints[i].File == index.NetworkEndpoints[j].File {
			return index.NetworkEndpoints[i].Line < index.NetworkEndpoints[j].Line
		}
		return index.NetworkEndpoints[i].File < index.NetworkEndpoints[j].File
	})
	return index, nil
}

func relSlash(path string) string { return filepath.ToSlash(path) }

func configExtension(ext string) bool {
	switch ext {
	case ".yaml", ".yml", ".toml", ".json", ".ini", ".conf", ".properties", ".xml":
		return true
	}
	return false
}

func goSymbols(path string, content []byte) ([]symbolRecord, error) {
	set := token.NewFileSet()
	file, err := parser.ParseFile(set, path, content, parser.ParseComments)
	if err != nil {
		return nil, fmt.Errorf("parse %s: %w", path, err)
	}
	out := []symbolRecord{}
	add := func(name, kind string, pos token.Pos) {
		out = append(out, symbolRecord{path, name, kind, set.Position(pos).Line})
	}
	add(file.Name.Name, "package", file.Name.Pos())
	for _, decl := range file.Decls {
		switch d := decl.(type) {
		case *ast.FuncDecl:
			kind := "func"
			if d.Recv != nil {
				kind = "method"
			}
			add(d.Name.Name, kind, d.Pos())
		case *ast.GenDecl:
			for _, spec := range d.Specs {
				switch s := spec.(type) {
				case *ast.TypeSpec:
					add(s.Name.Name, "type", s.Pos())
				case *ast.ValueSpec:
					kind := "var"
					if d.Tok == token.CONST {
						kind = "const"
					}
					for _, name := range s.Names {
						add(name.Name, kind, name.Pos())
					}
				}
			}
		}
	}
	return out, nil
}

func goModuleTags(path string, content []byte) []moduleTagRecord {
	set := token.NewFileSet()
	file, err := parser.ParseFile(set, path, content, 0)
	if err != nil {
		return nil
	}
	tags := []moduleTagRecord{}
	ast.Inspect(file, func(node ast.Node) bool {
		literal, ok := node.(*ast.BasicLit)
		if !ok || literal.Kind != token.STRING {
			return true
		}
		value, err := strconv.Unquote(literal.Value)
		if err == nil && strings.HasPrefix(value, "tag:") {
			tags = append(tags, moduleTagRecord{File: path, Line: set.Position(literal.Pos()).Line, Tag: value})
		}
		return true
	})
	return tags
}

func securityEvidence(path string, content []byte) ([]Evidence, []networkEndpointRecord) {
	set := token.NewFileSet()
	file, err := parser.ParseFile(set, path, content, 0)
	if err != nil {
		return nil, nil
	}
	imports := map[string]string{}
	for _, item := range file.Imports {
		name, _ := strconv.Unquote(item.Path.Value)
		alias := filepath.Base(name)
		if item.Name != nil {
			alias = item.Name.Name
		}
		imports[alias] = name
	}
	out := []Evidence{}
	endpoints := []networkEndpointRecord{}
	add := func(line int, subject, finding, severity string, confidence float64) {
		out = append(out, Evidence{Source: path, Line: line, Subject: subject, Finding: finding, Severity: severity, Classification: "observed", Confidence: confidence})
	}
	addException := func(line int, subject, finding, severity, reason string) {
		out = append(out, Evidence{Source: path, Line: line, Subject: subject, Finding: finding, Severity: severity, Classification: "accepted_exception", Confidence: 0.99, ExceptionReason: reason})
	}
	addEndpoint := func(line int, kind, network, address string) {
		endpoints = append(endpoints, networkEndpointRecord{File: path, Line: line, Kind: kind, Network: network, Address: address})
		if wildcardListener(address) {
			if path == "internal/network/tailscale.go" && strings.Contains(string(content), `"tailscale.com/tsnet"`) && (kind == "Listen" || kind == "ListenTLS") {
				addException(line, kind, "Tailscale tsnet listener uses a wildcard address: "+address, "medium", "tsnet listener is served only on the Tailscale userspace network")
			} else {
				add(line, kind, "Listener binds on all interfaces: "+address, "medium", 0.9)
				out[len(out)-1].Classification = "suspicious"
			}
		}
	}
	ast.Inspect(file, func(node ast.Node) bool {
		switch n := node.(type) {
		case *ast.CompositeLit:
			selector, ok := n.Type.(*ast.SelectorExpr)
			if !ok || selector.Sel.Name != "Server" {
				return true
			}
			pkg, ok := selector.X.(*ast.Ident)
			if !ok || imports[pkg.Name] != "net/http" {
				return true
			}
			timeout := false
			for _, elt := range n.Elts {
				if pair, ok := elt.(*ast.KeyValueExpr); ok {
					key, ok := pair.Key.(*ast.Ident)
					if !ok {
						continue
					}
					if key.Name == "ReadHeaderTimeout" {
						timeout = true
					}
					if key.Name == "Addr" {
						if literal, ok := pair.Value.(*ast.BasicLit); ok && literal.Kind == token.STRING {
							address, err := strconv.Unquote(literal.Value)
							if err == nil && address != "" {
								addEndpoint(set.Position(pair.Pos()).Line, "http.Server", "tcp", address)
							}
						}
					}
				}
			}
			if !timeout {
				add(set.Position(n.Pos()).Line, "http.Server", "HTTP server has no explicit ReadHeaderTimeout", "medium", 0.99)
			}
		case *ast.KeyValueExpr:
			key, ok := n.Key.(*ast.Ident)
			if !ok || key.Name != "InsecureSkipVerify" {
				return true
			}
			value, ok := n.Value.(*ast.Ident)
			if ok && value.Name == "true" {
				reason := ""
				if path == "internal/home/dirigera.go" && strings.Contains(string(content), "VerifyPeerCertificate:") && strings.Contains(string(content), "sha256.Sum256") {
					reason = "self-signed Dirigera certificate is checked against the pairing fingerprint"
				} else if path == "internal/home/cast.go" {
					reason = "Cast device certificates are not system-trusted; connection is restricted to the discovered LAN device and remains vulnerable to an on-LAN impersonator"
				}
				if reason != "" {
					addException(set.Position(n.Pos()).Line, "InsecureSkipVerify", "TLS certificate verification is bypassed and handled by an explicit local trust boundary", "high", reason)
				} else {
					add(set.Position(n.Pos()).Line, "InsecureSkipVerify", "TLS certificate verification is disabled; review the trust boundary", "high", 0.99)
				}
			}
		case *ast.CallExpr:
			sel, ok := n.Fun.(*ast.SelectorExpr)
			if !ok {
				return true
			}
			pkg, ok := sel.X.(*ast.Ident)
			if !ok {
				return true
			}
			if (sel.Sel.Name == "Listen" || sel.Sel.Name == "ListenTLS") && len(n.Args) == 2 {
				networkName, networkOK := stringArgument(n.Args[0])
				address, addressOK := stringArgument(n.Args[1])
				if networkOK && addressOK {
					kind := sel.Sel.Name
					if imports[pkg.Name] == "net" {
						kind = "net.Listen"
					}
					addEndpoint(set.Position(n.Pos()).Line, kind, networkName, address)
				}
			}
			if sel.Sel.Name == "ListenAndServe" && imports[pkg.Name] == "net/http" && len(n.Args) == 2 {
				if address, ok := stringArgument(n.Args[0]); ok {
					addEndpoint(set.Position(n.Pos()).Line, "http.ListenAndServe", "tcp", address)
				}
			}
			if sel.Sel.Name != "NewDecoder" || imports[pkg.Name] != "encoding/json" || len(n.Args) != 1 {
				return true
			}
			body, ok := n.Args[0].(*ast.SelectorExpr)
			if !ok || body.Sel.Name != "Body" {
				return true
			}
			add(set.Position(n.Pos()).Line, "json.Decoder", "Request body is decoded directly; check size limits and required-field validation", "low", 0.65)
		}
		return true
	})
	return out, endpoints
}

func stringArgument(expression ast.Expr) (string, bool) {
	literal, ok := expression.(*ast.BasicLit)
	if !ok || literal.Kind != token.STRING {
		return "", false
	}
	value, err := strconv.Unquote(literal.Value)
	return value, err == nil
}

func wildcardListener(address string) bool {
	if address == "" || strings.HasPrefix(address, ":") {
		return true
	}
	host, _, err := net.SplitHostPort(address)
	return err == nil && (host == "" || host == "0.0.0.0" || host == "::" || host == "[::]")
}

func sensitiveConfigKey(key string) bool {
	lower := strings.ToLower(key)
	for _, needle := range []string{"password", "secret", "token", "api_key", "apikey", "private_key"} {
		if strings.Contains(lower, needle) {
			return true
		}
	}
	return false
}

func parseConfig(path string, content []byte) ([]configRecord, []Evidence, error) {
	if filepath.Ext(path) == ".json" {
		return parseJSONConfig(path, content)
	}
	configs := []configRecord{}
	evidence := []Evidence{}
	scanner := bufio.NewScanner(strings.NewReader(string(content)))
	scanner.Buffer(make([]byte, 4096), 1<<20)
	for line := 1; scanner.Scan(); line++ {
		raw := strings.TrimSpace(scanner.Text())
		if raw == "" || strings.HasPrefix(raw, "#") || strings.HasPrefix(raw, ";") || strings.HasPrefix(raw, "//") {
			continue
		}
		key, value, ok := strings.Cut(raw, "=")
		if !ok {
			key, value, ok = strings.Cut(raw, ":")
		}
		if !ok {
			continue
		}
		key = strings.TrimSpace(strings.Trim(key, "\"'"))
		value = strings.TrimSpace(strings.TrimRight(strings.TrimSpace(value), ","))
		storedValue := value
		if sensitiveConfigKey(key) {
			storedValue = "[redacted]"
		}
		configs = append(configs, configRecord{path, line, key, storedValue})
		lowerKey := strings.ToLower(key)
		lowerValue := strings.ToLower(strings.Trim(value, "\"'"))
		for _, needle := range []string{"password", "secret", "token", "api_key", "apikey"} {
			if strings.Contains(lowerKey, needle) && lowerValue != "" && lowerValue != "null" && lowerValue != "\u003csecret\u003e" && lowerValue != "env" {
				evidence = append(evidence, Evidence{Source: path, Line: line, Subject: key, Finding: "Configuration key may contain a hard-coded credential: " + key, Severity: "high", Classification: "suspicious", Confidence: 0.7})
				break
			}
		}
		if lowerKey == "insecure_skip_verify" && lowerValue == "true" {
			evidence = append(evidence, Evidence{Source: path, Line: line, Subject: key, Finding: "Configuration disables TLS certificate verification", Severity: "high", Classification: "observed", Confidence: 0.95})
		}
		if (strings.Contains(lowerKey, "bind") || strings.Contains(lowerKey, "listen") || lowerKey == "addr" || lowerKey == "address") && strings.HasPrefix(lowerValue, ":") {
			evidence = append(evidence, Evidence{Source: path, Line: line, Subject: key, Finding: "Configuration uses a wildcard listener address; confirm intended exposure", Severity: "medium", Classification: "suspicious", Confidence: 0.85})
		}
	}
	if err := scanner.Err(); err != nil {
		return nil, nil, err
	}
	return configs, evidence, nil
}

func parseJSONConfig(path string, content []byte) ([]configRecord, []Evidence, error) {
	decoder := json.NewDecoder(bytes.NewReader(content))
	decoder.UseNumber()
	configs := []configRecord{}
	evidence := []Evidence{}
	var visit func(string) error
	visit = func(keyPath string) error {
		token, err := decoder.Token()
		if err != nil {
			return err
		}
		if delimiter, ok := token.(json.Delim); ok {
			switch delimiter {
			case '{':
				for decoder.More() {
					keyToken, err := decoder.Token()
					if err != nil {
						return err
					}
					key, ok := keyToken.(string)
					if !ok {
						return fmt.Errorf("parse %s: expected object key", path)
					}
					child := key
					if keyPath != "" {
						child = keyPath + "." + key
					}
					if err := visit(child); err != nil {
						return err
					}
				}
				_, err := decoder.Token()
				return err
			case '[':
				for i := 0; decoder.More(); i++ {
					if err := visit(fmt.Sprintf("%s[%d]", keyPath, i)); err != nil {
						return err
					}
				}
				_, err := decoder.Token()
				return err
			}
		}
		line := 1 + bytes.Count(content[:decoder.InputOffset()], []byte{'\n'})
		value := fmt.Sprint(token)
		storedValue := value
		if sensitiveConfigKey(keyPath) {
			storedValue = "[redacted]"
		}
		configs = append(configs, configRecord{File: path, Line: line, Key: keyPath, Value: storedValue})
		lowerKey := strings.ToLower(keyPath)
		lowerValue := strings.ToLower(value)
		if (strings.Contains(lowerKey, "password") || strings.Contains(lowerKey, "secret") || strings.Contains(lowerKey, "token") || strings.Contains(lowerKey, "api_key")) && value != "" {
			evidence = append(evidence, Evidence{Source: path, Line: line, Subject: keyPath, Finding: "JSON configuration key may contain a hard-coded credential: " + keyPath, Severity: "high", Classification: "suspicious", Confidence: 0.7})
		}
		if (strings.Contains(lowerKey, "bind") || strings.Contains(lowerKey, "listen") || lowerKey == "addr" || strings.HasSuffix(lowerKey, ".addr")) && strings.HasPrefix(lowerValue, ":") {
			evidence = append(evidence, Evidence{Source: path, Line: line, Subject: keyPath, Finding: "JSON configuration uses a wildcard listener address", Severity: "medium", Classification: "suspicious", Confidence: 0.85})
		}
		if strings.HasSuffix(lowerKey, "insecure_skip_verify") && lowerValue == "true" {
			evidence = append(evidence, Evidence{Source: path, Line: line, Subject: keyPath, Finding: "JSON configuration disables TLS certificate verification", Severity: "high", Classification: "observed", Confidence: 0.95})
		}
		return nil
	}
	if err := visit(""); err != nil {
		return nil, nil, fmt.Errorf("parse %s: %w", path, err)
	}
	if _, err := decoder.Token(); err != io.EOF {
		if err == nil {
			return nil, nil, fmt.Errorf("parse %s: multiple JSON values", path)
		}
		return nil, nil, fmt.Errorf("parse %s: %w", path, err)
	}
	return configs, evidence, nil
}
