#!/usr/bin/env bash
# Build the official AIOStreams engine as a private AuraCore sidecar bundle.
# Run this on each target OS/architecture; the resulting app includes Node.
set -euo pipefail

OUT="${1:?Usage: build-aiostreams-runtime.sh <output-dir>}"
OUT="$(mkdir -p "$OUT" && cd "$OUT" && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

NODE_VERSION="$(node -p 'process.versions.node')"
NODE_MAJOR="${NODE_VERSION%%.*}"
if [ "$NODE_MAJOR" -lt 24 ]; then
  echo "Build Node 24 or newer is required." >&2
  exit 1
fi
if ! command -v pnpm >/dev/null; then
  echo "pnpm 11 or newer is required on the build machine." >&2
  exit 1
fi

SOURCE="$WORK/AIOStreams"
git clone --depth 1 https://github.com/Viren070/AIOStreams.git "$SOURCE"
python3 - "$SOURCE/packages/server/src/server.ts" <<'PY'
from pathlib import Path
import sys
p = Path(sys.argv[1])
s = p.read_text()
old = 'const server = app.listen(appConfig.bootstrap.port, (error) => {'
new = "// AuraCore owns this private local runtime; keep it on loopback only.\n    const server = app.listen(appConfig.bootstrap.port, '127.0.0.1', (error) => {"
if old not in s:
    raise SystemExit('Could not apply AuraCore loopback-only runtime patch')
p.write_text(s.replace(old, new, 1))
PY

cd "$SOURCE"
pnpm install --frozen-lockfile
python3 - "$SOURCE/pnpm-workspace.yaml" <<'PY'
from pathlib import Path
import sys
p = Path(sys.argv[1])
s = p.read_text()
s = s.replace("'@aiostreams/crypto@file:packages/crypto': set this to true or false", "'@aiostreams/crypto@file:packages/crypto': true")
p.write_text(s)
PY
pnpm approve-builds --all
pnpm metadata
pnpm build
pnpm --config.dangerouslyAllowAllBuilds=true --filter @aiostreams/server deploy --prod --legacy "$WORK/deploy"

mkdir -p "$OUT/packages"
cp -R "$WORK/deploy" "$OUT/packages/server"
mkdir -p "$OUT/packages/frontend" "$OUT/packages/web"
cp -R "$SOURCE/packages/frontend/dist" "$OUT/packages/frontend/dist"
cp -R "$SOURCE/packages/web/dist" "$OUT/packages/web/dist"
mkdir -p "$OUT/packages/server/static"
if [ -d "$SOURCE/packages/server/static" ]; then
  cp -R "$SOURCE/packages/server/static/." "$OUT/packages/server/static/"
fi
RESOURCE_DIR="$OUT/packages/server/node_modules/.pnpm/@aiostreams+core@file+packages+core/node_modules/resources"
mkdir -p "$RESOURCE_DIR"
cp "$SOURCE/resources/metadata.json" "$RESOURCE_DIR/metadata.json"

NODE_NAME=node
case "$(uname -s)" in MINGW*|MSYS*) NODE_NAME=node.exe ;; esac
cp "$(node -p 'process.execPath')" "$OUT/$NODE_NAME"
chmod +x "$OUT/$NODE_NAME" 2>/dev/null || true
cp "$SOURCE/LICENSE" "$OUT/LICENSE-AIOStreams.txt"
printf 'License: AGPL-3.0-only. Corresponding source is included in AIOStreams-source-AGPL-3.0.tar.gz.\n' > "$OUT/LICENSE-NOTICE.txt"
printf 'Source: https://github.com/Viren070/AIOStreams\nCommit: %s\nVersion: %s\nAuraCore change: loopback-only HTTP bind.\n' \
  "$(git -C "$SOURCE" rev-parse HEAD)" "$(node -p "require('$SOURCE/package.json').version")" > "$OUT/SOURCE-COMMIT.txt"
tar -C "$SOURCE" --exclude=.git --exclude=node_modules --exclude='packages/*/node_modules' \
  --exclude='packages/*/dist' --exclude='packages/*/build' -czf "$OUT/AIOStreams-source-AGPL-3.0.tar.gz" .
echo "AuraStreams runtime bundle created at $OUT"
