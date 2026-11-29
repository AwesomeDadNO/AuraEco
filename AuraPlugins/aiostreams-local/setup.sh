#!/usr/bin/env bash
# Fetches and builds AIOStreams for the local AuraStore test plugin.
# Needs Node 24+ and pnpm 11 on PATH. Run once, and again after changing AIOSTREAMS_REF.
set -euo pipefail
cd "$(dirname "$0")"

AIOSTREAMS_REF="${AIOSTREAMS_REF:-89f03f6f1e6696dcee032e47c06ca5211249e776}"
STREMTHRU_REF="${STREMTHRU_REF:-3472fd5ca11dfe4aa3f0c90f0280f2c8bec2f82a}"
SRC=.aiostreams

command -v node >/dev/null || { echo "Node 24 or newer is required." >&2; exit 1; }
command -v pnpm >/dev/null || { echo "pnpm 11 or newer is required." >&2; exit 1; }
command -v go >/dev/null || { echo "Go 1.26 or newer is required (for StremThru)." >&2; exit 1; }

if [ ! -d "$SRC/.git" ]; then
  git clone --filter=blob:none https://github.com/Viren070/AIOStreams.git "$SRC"
fi
git -C "$SRC" fetch --depth 1 origin "$AIOSTREAMS_REF"
git -C "$SRC" checkout --force --detach "$AIOSTREAMS_REF"

# The bridge owns the only network-facing port; AIOStreams itself stays on loopback.
python3 - "$SRC/packages/server/src/server.ts" <<'PY'
import sys
from pathlib import Path
p = Path(sys.argv[1])
s = p.read_text()
old = "app.listen(appConfig.bootstrap.port, (error) => {"
new = "app.listen(appConfig.bootstrap.port, '127.0.0.1', (error) => {"
if new not in s:
    if old not in s:
        sys.exit("AIOStreams changed its listen call; update setup.sh")
    p.write_text(s.replace(old, new, 1))
PY

cd "$SRC"
export npm_config_manage_package_manager_versions=false
pnpm install --frozen-lockfile
pnpm -F crypto run build
pnpm -F core run build
pnpm -F server run build
pnpm run metadata
cd ..

# StremThru: AIOStreams reaches TorBox and the other debrid services through it. Built locally so no
# public StremThru server sees the debrid key.
if [ ! -d .stremthru/.git ]; then
  git clone --filter=blob:none https://github.com/MunifTanjim/stremthru.git .stremthru
fi
git -C .stremthru fetch --depth 1 origin "$STREMTHRU_REF"
git -C .stremthru checkout --force --detach "$STREMTHRU_REF"
(cd .stremthru && CGO_ENABLED=1 go build --tags "sqlite_fts5,sqlite_stat4" -ldflags='-s -w' -o stremthru .)

echo "Ready. Start the plugin with: node bridge.mjs"
