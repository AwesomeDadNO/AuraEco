package jarvis

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"go/ast"
	"go/format"
	"go/parser"
	"go/token"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"time"
)

func hardenHTTP(name string, source []byte) ([]byte, bool, error) {
	fset := token.NewFileSet()
	file, err := parser.ParseFile(fset, name, source, parser.ParseComments)
	if err != nil {
		return nil, false, err
	}
	httpName := ""
	for _, imp := range file.Imports {
		if imp.Path.Value == `"net/http"` {
			httpName = "http"
			if imp.Name != nil {
				httpName = imp.Name.Name
			}
		}
	}
	if httpName == "" || httpName == "." || httpName == "_" {
		return source, false, nil
	}
	var offsets []int
	ast.Inspect(file, func(node ast.Node) bool {
		literal, ok := node.(*ast.CompositeLit)
		if !ok {
			return true
		}
		selector, ok := literal.Type.(*ast.SelectorExpr)
		if !ok || selector.Sel.Name != "Server" {
			return true
		}
		pkg, ok := selector.X.(*ast.Ident)
		if !ok || pkg.Name != httpName || pkg.Obj != nil {
			return true
		}
		for _, elt := range literal.Elts {
			pair, ok := elt.(*ast.KeyValueExpr)
			if !ok {
				return true
			}
			if key, ok := pair.Key.(*ast.Ident); ok && key.Name == "ReadHeaderTimeout" {
				return true
			}
		}
		offsets = append(offsets, fset.Position(literal.Lbrace).Offset+1)
		return true
	})
	if len(offsets) == 0 {
		return source, false, nil
	}
	slices.Sort(offsets)
	var out bytes.Buffer
	last := 0
	for _, offset := range offsets {
		out.Write(source[last:offset])
		// The destination field is time.Duration, whose underlying unit is nanoseconds.
		out.WriteString("ReadHeaderTimeout: 5_000_000_000, ")
		last = offset
	}
	out.Write(source[last:])
	result, err := format.Source(out.Bytes())
	return result, err == nil, err
}

type sourceEdit struct {
	path          string
	before, after []byte
}

func indexSource(ctx context.Context, root string) ([]sourceEdit, []string, int, error) {
	manifest, err := os.ReadFile(filepath.Join(root, "go.mod"))
	if err != nil || !bytes.Contains(manifest, []byte("module github.com/AwesomeDadNO/AuraSystem/AuraCore\n")) {
		return nil, nil, 0, errors.New("configure -jarvis-source with the AuraCore checkout")
	}
	var edits []sourceEdit
	var findings []string
	count := 0
	err = filepath.WalkDir(root, func(path string, entry fs.DirEntry, err error) error {
		if err != nil {
			return err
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
		if !entry.Type().IsRegular() || !strings.HasSuffix(path, ".go") || strings.HasSuffix(path, "_test.go") {
			return nil
		}
		info, err := entry.Info()
		if err != nil {
			return err
		}
		if info.Size() > 2<<20 {
			return nil
		}
		if count >= 3000 {
			return errors.New("AuraCore source index exceeded 3000 Go files")
		}
		count++
		source, err := os.ReadFile(path)
		if err != nil {
			return err
		}
		relative, err := filepath.Rel(root, path)
		if err != nil {
			return err
		}
		relative = filepath.ToSlash(relative)
		revised, changed, err := hardenHTTP(path, source)
		if err != nil {
			return fmt.Errorf("parse %s: %w", relative, err)
		}
		if changed {
			edits = append(edits, sourceEdit{relative, source, revised})
		}
		if len(findings) < 12 {
			findings = append(findings, reviewHints(relative, source, 12-len(findings))...)
		}
		return nil
	})
	return edits, findings, count, err
}

func skipReviewDir(name string) bool {
	return strings.HasPrefix(name, ".") || name == "graphify-out" || name == "node_modules" || name == "build"
}

func reviewHints(path string, source []byte, limit int) []string {
	fset := token.NewFileSet()
	file, err := parser.ParseFile(fset, path, source, 0)
	if err != nil {
		return nil
	}
	var notes []string
	imports := make(map[string]string)
	for _, item := range file.Imports {
		name, _ := strconv.Unquote(item.Path.Value)
		alias := filepath.Base(name)
		if item.Name != nil {
			alias = item.Name.Name
		}
		imports[alias] = name
	}
	ast.Inspect(file, func(node ast.Node) bool {
		if len(notes) >= limit {
			return false
		}
		switch n := node.(type) {
		case *ast.CallExpr:
			selector, ok := n.Fun.(*ast.SelectorExpr)
			if !ok {
				return true
			}
			ident, ok := selector.X.(*ast.Ident)
			if !ok || ident.Obj != nil {
				return true
			}
			if imports[ident.Name] == "encoding/json" && selector.Sel.Name == "NewDecoder" && len(n.Args) == 1 {
				if body, ok := n.Args[0].(*ast.SelectorExpr); ok && body.Sel.Name == "Body" {
					notes = append(notes, fmt.Sprintf("%s:%d — direct JSON body decoding. Verify body size limits and field validation.", path, fset.Position(n.Pos()).Line))
				}
			}
			if imports[ident.Name] == "net" && selector.Sel.Name == "Listen" && len(n.Args) == 2 {
				literal, ok := n.Args[1].(*ast.BasicLit)
				if !ok || literal.Kind != token.STRING {
					return true
				}
				address, _ := strconv.Unquote(literal.Value)
				if strings.HasPrefix(address, ":") || strings.HasPrefix(address, "0.0.0.0:") || strings.HasPrefix(address, "[::]:") {
					notes = append(notes, fmt.Sprintf("%s:%d — wildcard listener. Review the intended bind scope.", path, fset.Position(n.Pos()).Line))
				}
			}
		case *ast.KeyValueExpr:
			key, ok := n.Key.(*ast.Ident)
			value, literal := n.Value.(*ast.Ident)
			if ok && literal && key.Name == "InsecureSkipVerify" && value.Name == "true" {
				notes = append(notes, fmt.Sprintf("%s:%d — certificate verification disabled. Review the surrounding trust checks.", path, fset.Position(n.Pos()).Line))
			}
		}
		return true
	})
	return notes
}

func isolatedCommand(ctx context.Context, area, program string, args ...string) (*exec.Cmd, error) {
	executable, err := exec.LookPath(program)
	if err != nil {
		return nil, err
	}
	switch runtime.GOOS {
	case "darwin":
		launcher, err := exec.LookPath("sandbox-exec")
		if err != nil {
			return nil, err
		}
		policy := "(version 1)(allow default)(deny network*)(allow network-bind network-inbound (local ip \"localhost:*\"))(allow network-outbound (remote ip \"localhost:*\"))(deny file-write*)(allow file-write* (subpath " + strconv.Quote(area) + ") (literal \"/dev/null\"))"
		wrapped := append([]string{"/bin/sh", "-c", "ulimit -t 180 && ulimit -f 1048576 && exec \"$@\"", "jarvis-limits", executable}, args...)
		return exec.CommandContext(ctx, launcher, append([]string{"-p", policy}, wrapped...)...), nil
	case "linux":
		launcher, err := exec.LookPath("bwrap")
		if err != nil {
			return nil, errors.New("offline test isolation requires bubblewrap")
		}
		flags := []string{"--unshare-all", "--die-with-parent", "--ro-bind", "/", "/", "--dev", "/dev", "--proc", "/proc", "--bind", area, area, "--", "/bin/sh", "-c", "ulimit -t 180 && ulimit -f 1048576 && exec \"$@\"", "jarvis-limits", executable}
		return exec.CommandContext(ctx, launcher, append(flags, args...)...), nil
	default:
		return nil, errors.New("offline test isolation is unavailable on this platform")
	}
}

func (a *Agent) review(ctx context.Context) (string, error) {
	ctx, cancel := context.WithTimeout(ctx, 4*time.Minute)
	defer cancel()
	started := time.Now()
	index, err := buildIndex(ctx, a.root)
	if err != nil {
		return "", err
	}
	previousID, previousIndex, hasPrevious, err := a.memory.latestReviewIndex(ctx)
	if err != nil {
		return "", err
	}
	observedAt := started.UTC().Format(time.RFC3339Nano)
	for i := range index.Evidence {
		index.Evidence[i].ObservedAt = observedAt
	}
	id, err := a.memory.saveReview(ctx, started, a.model.model, index, "read-only deterministic checks completed; no tests required")
	if err != nil {
		return "", err
	}
	for _, finding := range index.Evidence {
		if finding.ExceptionReason == "" {
			continue
		}
		event := fmt.Sprintf("Accepted scanner exception %s:%d %s: %s", finding.Source, finding.Line, finding.Subject, finding.ExceptionReason)
		if _, err := a.memory.ExecContext(ctx, "INSERT INTO jarvis_audit_log(event) SELECT ? WHERE NOT EXISTS (SELECT 1 FROM jarvis_audit_log WHERE event=?)", event, event); err != nil {
			return "", err
		}
	}
	now := time.Now()
	a.mu.Lock()
	a.state.LastAudit = &now
	a.state.LastReviewID = id
	a.state.IndexedFiles = len(index.Files)
	a.state.IndexedSymbols = len(index.Symbols)
	a.mu.Unlock()
	exceptions := 0
	for _, finding := range index.Evidence {
		if finding.ExceptionReason != "" {
			exceptions++
		}
	}
	summary := fmt.Sprintf("Indexed %d local files, %d Go symbols, %d configuration entries, %d module tags, and %d network endpoints. Review #%d stored with source hashes and deterministic findings; %d accepted exceptions recorded in the audit log.", len(index.Files), len(index.Symbols), len(index.Configs), len(index.ModuleTags), len(index.NetworkEndpoints), id, exceptions)
	if hasPrevious {
		delta := reviewFileDelta(index.Files, previousIndex.Files)
		summary += fmt.Sprintf(" Compared with review #%d: %d added, %d changed, %d removed.", previousID, len(delta.AddedFiles), len(delta.ChangedFiles), len(delta.RemovedFiles))
	} else {
		summary += " This is the initial review baseline."
	}
	if len(index.Evidence) == 0 {
		return summary + " No configured checks reported findings.", nil
	}
	var report strings.Builder
	report.WriteString(summary)
	limit := len(index.Evidence)
	if limit > 20 {
		limit = 20
	}
	for _, finding := range index.Evidence[:limit] {
		fmt.Fprintf(&report, "\n%s:%d %s [%s/%s, confidence %.2f] %s", finding.Source, finding.Line, finding.Subject, finding.Classification, finding.Severity, finding.Confidence, finding.Finding)
	}
	if len(index.Evidence) > limit {
		fmt.Fprintf(&report, "\n%d additional findings are stored in the review record.", len(index.Evidence)-limit)
	}
	return report.String(), nil
}

type limitedOutput struct {
	buffer bytes.Buffer
}

func (output *limitedOutput) Write(data []byte) (int, error) {
	const maximum = 64 << 10
	remaining := maximum - output.buffer.Len()
	if remaining > 0 {
		if len(data) > remaining {
			_, _ = output.buffer.Write(data[:remaining])
		} else {
			_, _ = output.buffer.Write(data)
		}
	}
	return len(data), nil
}

func (output *limitedOutput) String() string {
	return output.buffer.String()
}

func (a *Agent) validateEdits(ctx context.Context, edits []sourceEdit) (int64, error) {
	area, err := os.MkdirTemp("", "jarvis-review-")
	if err != nil {
		return 0, err
	}
	area, err = filepath.EvalSymlinks(area)
	if err != nil {
		return 0, err
	}
	defer os.RemoveAll(area)
	checkout := filepath.Join(area, "AuraCompanion", "AuraCore")
	if err := snapshotSource(ctx, a.root, checkout); err != nil {
		return 0, err
	}
	dependency := filepath.Clean(filepath.Join(a.root, "..", "..", "AuraGuard"))
	if err := os.Symlink(dependency, filepath.Join(area, "AuraGuard")); err != nil {
		return 0, err
	}
	for _, folder := range []string{"cache", "tmp", "before", "after"} {
		if err := os.Mkdir(filepath.Join(area, folder), 0700); err != nil {
			return 0, err
		}
	}
	var packages []string
	var proposals []Patch
	for index, edit := range edits {
		dest := filepath.Join(checkout, filepath.FromSlash(edit.path))
		original, err := os.ReadFile(dest)
		if err != nil || !bytes.Equal(original, edit.before) {
			return 0, errors.New("source changed during audit")
		}
		if err := os.WriteFile(dest, edit.after, 0600); err != nil {
			return 0, err
		}
		diff, err := generateDiff(ctx, area, edit, index)
		if err != nil {
			return 0, err
		}
		pkg := "./" + filepath.ToSlash(filepath.Dir(edit.path))
		if !slices.Contains(packages, pkg) {
			packages = append(packages, pkg)
		}
		digest := sha256.Sum256(edit.before)
		proposals = append(proposals, Patch{Path: edit.path, Diff: diff, SourceHash: hex.EncodeToString(digest[:]), Explanation: "Bound HTTP header read time to five seconds to limit resource use from slow clients."})
	}
	args := append([]string{"test", "-timeout=90s"}, packages...)
	cmd, err := isolatedCommand(ctx, area, "go", args...)
	if err != nil {
		return 0, err
	}
	cmd.Dir = checkout
	cmd.Env = []string{
		"PATH=" + os.Getenv("PATH"), "HOME=" + area, "TMPDIR=" + filepath.Join(area, "tmp"),
		"GOCACHE=" + filepath.Join(area, "cache"), "GOMODCACHE=" + moduleCache(),
		"GOFLAGS=-mod=readonly -p=2", "GOMAXPROCS=2", "GOMEMLIMIT=768MiB", "GOPROXY=off", "GOSUMDB=off", "GOTOOLCHAIN=local", "GOWORK=off", "GOENV=off", "GIT_CONFIG_NOSYSTEM=1",
	}
	var output limitedOutput
	cmd.Stdout = &output
	cmd.Stderr = &output
	err = cmd.Run()
	if err != nil {
		return 0, fmt.Errorf("isolated local tests did not pass: %w: %s", err, strings.TrimSpace(output.String()))
	}
	tx, err := a.memory.BeginTx(ctx, nil)
	if err != nil {
		return 0, err
	}
	defer tx.Rollback()
	var count int64
	for _, patch := range proposals {
		result, err := tx.ExecContext(ctx, "INSERT OR IGNORE INTO jarvis_patches(path,explanation,diff,tests,source_hash) VALUES(?,?,?,?,?)",
			patch.Path, patch.Explanation, patch.Diff, "Passed: go "+strings.Join(args, " "), patch.SourceHash)
		if err != nil {
			return 0, err
		}
		inserted, err := result.RowsAffected()
		if err != nil {
			return 0, err
		}
		count += inserted
	}
	return count, tx.Commit()
}

func moduleCache() string {
	if dir := os.Getenv("GOMODCACHE"); dir != "" {
		return dir
	}
	if path := filepath.SplitList(os.Getenv("GOPATH")); len(path) > 0 {
		return filepath.Join(path[0], "pkg", "mod")
	}
	home, _ := os.UserHomeDir()
	return filepath.Join(home, "go", "pkg", "mod")
}

func snapshotSource(ctx context.Context, root, checkout string) error {
	var copied int64
	return filepath.WalkDir(root, func(path string, entry fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if err := ctx.Err(); err != nil {
			return err
		}
		rel, err := filepath.Rel(root, path)
		if err != nil {
			return err
		}
		dest := filepath.Join(checkout, rel)
		if entry.IsDir() {
			if path != root && skipReviewDir(entry.Name()) {
				return filepath.SkipDir
			}
			return os.MkdirAll(dest, 0700)
		}
		if !entry.Type().IsRegular() || strings.HasPrefix(entry.Name(), ".") {
			return nil
		}
		info, err := entry.Info()
		if err != nil {
			return err
		}
		if info.Size() > 16<<20 {
			return nil
		}
		copied += info.Size()
		if copied > 96<<20 {
			return errors.New("local test snapshot is too large")
		}
		content, err := os.ReadFile(path)
		if err != nil {
			return err
		}
		return os.WriteFile(dest, content, 0600)
	})
}

func generateDiff(ctx context.Context, area string, edit sourceEdit, index int) (string, error) {
	name := strconv.Itoa(index)
	before, after := filepath.Join("before", name), filepath.Join("after", name)
	if err := os.WriteFile(filepath.Join(area, before), edit.before, 0600); err != nil {
		return "", err
	}
	if err := os.WriteFile(filepath.Join(area, after), edit.after, 0600); err != nil {
		return "", err
	}
	gitBefore, gitAfter := gitDiffPath(before), gitDiffPath(after)
	cmd := exec.CommandContext(ctx, "git", "-c", "core.autocrlf=false", "-c", "core.quotePath=false", "diff", "--no-index", "--no-ext-diff", "--no-textconv", "--", gitBefore, gitAfter)
	cmd.Dir = area
	cmd.Env = []string{"PATH=" + os.Getenv("PATH"), "HOME=" + area, "GIT_CONFIG_NOSYSTEM=1", "GIT_CONFIG_GLOBAL=" + os.DevNull}
	output, err := cmd.Output()
	var exit *exec.ExitError
	if !errors.As(err, &exit) || exit.ExitCode() != 1 || len(output) > 128<<10 {
		return "", errors.New("could not generate a bounded Git diff")
	}
	lines := strings.Split(normalizePatchLineEndings(output), "\n")
	if len(lines) < 5 || lines[0] != "diff --git a/"+gitBefore+" b/"+gitAfter || lines[2] != "--- a/"+gitBefore || lines[3] != "+++ b/"+gitAfter ||
		strings.ContainsAny(edit.path, "\r\n\t\"\\ ") {
		return "", errors.New("unexpected patch format")
	}
	lines[0] = "diff --git a/" + edit.path + " b/" + edit.path
	lines[2] = "--- a/" + edit.path
	lines[3] = "+++ b/" + edit.path
	return strings.Join(lines, "\n"), nil
}

func normalizePatchLineEndings(output []byte) string {
	return strings.ReplaceAll(strings.ReplaceAll(string(output), "\r\n", "\n"), "\r", "\n")
}

func gitDiffPath(path string) string {
	return strings.ReplaceAll(filepath.ToSlash(path), "\\", "/")
}
