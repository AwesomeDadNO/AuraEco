package jarvis

import (
	"bytes"
	"context"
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
		return exec.CommandContext(ctx, launcher, append([]string{"-p", policy, executable}, args...)...), nil
	case "linux":
		launcher, err := exec.LookPath("bwrap")
		if err != nil {
			return nil, errors.New("offline test isolation requires bubblewrap")
		}
		flags := []string{"--unshare-all", "--die-with-parent", "--ro-bind", "/", "/", "--dev", "/dev", "--proc", "/proc", "--bind", area, area, "--", executable}
		return exec.CommandContext(ctx, launcher, append(flags, args...)...), nil
	default:
		return nil, errors.New("offline test isolation is unavailable on this platform")
	}
}

func (a *Agent) review(ctx context.Context) (string, error) {
	ctx, cancel := context.WithTimeout(ctx, 4*time.Minute)
	defer cancel()
	edits, hints, count, err := indexSource(ctx, a.root)
	if err != nil {
		return "", err
	}
	report := []string{fmt.Sprintf("Indexed %d Go source files. Found %d files with HTTP servers missing a header read timeout.", count, len(edits))}
	report = append(report, hints...)
	if len(edits) > 0 {
		queued, err := a.validateEdits(ctx, edits)
		if err != nil {
			return "", fmt.Errorf("%s Patch validation stopped: %w", strings.Join(report, "\n"), err)
		}
		report = append(report, fmt.Sprintf("Validated %d patch(es). Queued %d new proposal(s).", len(edits), queued))
	}
	if _, err := a.memory.ExecContext(ctx, "INSERT INTO jarvis_audit_log(event) VALUES(?)", "Local source audit completed."); err != nil {
		return "", err
	}
	now := time.Now()
	a.mu.Lock()
	a.state.LastAudit = &now
	a.mu.Unlock()
	return strings.Join(report, "\n"), nil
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
		proposals = append(proposals, Patch{Path: edit.path, Diff: diff, Explanation: "Bound HTTP header read time to five seconds to limit resource use from slow clients."})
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
		"GOFLAGS=-mod=readonly", "GOPROXY=off", "GOSUMDB=off", "GOTOOLCHAIN=local", "GOWORK=off", "GOENV=off", "GIT_CONFIG_NOSYSTEM=1",
	}
	if err := cmd.Run(); err != nil {
		return 0, fmt.Errorf("isolated local tests did not pass: %w", err)
	}
	tx, err := a.memory.BeginTx(ctx, nil)
	if err != nil {
		return 0, err
	}
	defer tx.Rollback()
	var count int64
	for _, patch := range proposals {
		result, err := tx.ExecContext(ctx, "INSERT OR IGNORE INTO jarvis_patches(path,explanation,diff,tests) VALUES(?,?,?,?)",
			patch.Path, patch.Explanation, patch.Diff, "Passed: go "+strings.Join(args, " "))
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
	cmd := exec.CommandContext(ctx, "git", "-c", "core.quotePath=false", "diff", "--no-index", "--no-ext-diff", "--no-textconv", "--", before, after)
	cmd.Dir = area
	cmd.Env = []string{"PATH=" + os.Getenv("PATH"), "HOME=" + area, "GIT_CONFIG_NOSYSTEM=1", "GIT_CONFIG_GLOBAL=" + os.DevNull}
	output, err := cmd.Output()
	var exit *exec.ExitError
	if !errors.As(err, &exit) || exit.ExitCode() != 1 || len(output) > 128<<10 {
		return "", errors.New("could not generate a bounded Git diff")
	}
	lines := strings.Split(string(output), "\n")
	if len(lines) < 5 || lines[0] != "diff --git a/"+before+" b/"+after || lines[2] != "--- a/"+before || lines[3] != "+++ b/"+after ||
		strings.ContainsAny(edit.path, "\r\n\t\"\\ ") {
		return "", errors.New("unexpected patch format")
	}
	lines[0] = "diff --git a/" + edit.path + " b/" + edit.path
	lines[2] = "--- a/" + edit.path
	lines[3] = "+++ b/" + edit.path
	return strings.Join(lines, "\n"), nil
}
