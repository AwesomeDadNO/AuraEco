#!/usr/bin/env bash
# Fetches and builds AIOStreams for the local AuraStore test plugin.
# Needs Node 24+ and pnpm 11 on PATH. Run once, and again after changing AIOSTREAMS_REF.
set -euo pipefail
cd "$(dirname "$0")"

AIOSTREAMS_REF="${AIOSTREAMS_REF:-89f03f6f1e6696dcee032e47c06ca5211249e776}"
SRC=.aiostreams

command -v node >/dev/null || { echo "Node 24 or newer is required." >&2; exit 1; }
command -v pnpm >/dev/null || { echo "pnpm 11 or newer is required." >&2; exit 1; }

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
echo "AIOStreams is ready. Start the plugin with: node bridge.mjs"
