#!/usr/bin/env bash
# Builds AuraCore for Windows (x64 and ARM64) as ZIP files: AuraCore.exe plus a short README. With
# AURA_NODE_WIN pointing at a Windows node.exe (from the nodejs.org win-x64 zip), the Matter controller and the
# Google/Apple bridge are included too (node\node.exe and matter\ next to AuraCore.exe).
#
#   scripts/build-windows.sh 1.0.33-alpha
set -euo pipefail
cd "$(dirname "$0")/.."

VERSION="${1:?usage: scripts/build-windows.sh <version>}"
DIST="dist/$VERSION"
mkdir -p "$DIST"
for f in "$DIST"/AuraCore-"$VERSION"-Windows-*.zip; do
  if [ -e "$f" ]; then echo "Refusing to overwrite $f" >&2; exit 1; fi
done

# AuraSystems' TMDB key comes from tmdb.key (git-ignored) or AURA_TMDB_KEY, never from the source.
TMDB_KEY="${AURA_TMDB_KEY:-$(cat tmdb.key 2>/dev/null || true)}"
TMDB_KEY="$(printf %s "$TMDB_KEY" | tr -d '[:space:]')"
[ -n "$TMDB_KEY" ] || echo "Note: no tmdb.key or AURA_TMDB_KEY; this build has no built-in TMDB key." >&2
LDFLAGS="-s -w -X main.version=$VERSION -X github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/media.BuiltinTMDBKey=$TMDB_KEY"

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

for arch in amd64:x64 arm64:ARM64; do
  goarch="${arch%%:*}"; label="${arch#*:}"
  root="$WORK/$label/AuraCore"
  mkdir -p "$root"
  echo "  windows/$goarch -> AuraCore-$VERSION-Windows-$label.zip"
  CGO_ENABLED=0 GOOS=windows GOARCH="$goarch" go build -trimpath -ldflags "$LDFLAGS" -o "$root/AuraCore.exe" ./cmd/auracore
  if [ -n "${AURA_NODE_WIN:-}" ] && [ "$goarch" = amd64 ]; then
    mkdir -p "$root/node" "$root/matter"
    cp "$AURA_NODE_WIN" "$root/node/node.exe"
    cp matter/aura-matter.mjs matter/aura-bridge.mjs matter/package.json "$root/matter/"
    cp -R matter/node_modules "$root/matter/node_modules"
    find "$root/matter/node_modules" \( -name "*.map" -o -name "*.d.ts" -o -name "*.d.cts" -o -name "*.d.mts" \) -delete
    find "$root/matter/node_modules" -type d -path "*/dist/cjs" -prune -exec rm -rf {} +
    matter="included"
  else
    matter="not included in this build (Matter devices and the Google/Apple bridge are not available)"
  fi
  cat > "$root/README.txt" <<TXT
AuraCore $VERSION for Windows

Start:      double-click AuraCore.exe. The admin page opens at http://localhost:8989
Settings:   %AppData%\\auracore\\ (config.json, databases, backups, logs)
Firewall:   allow AuraCore on private networks when Windows asks, so Aura devices can find it
            (TCP 8989 for the API, UDP 47132 for discovery, and UDP/TCP 53 when the DNS filter is on).
            With Matter included, Windows also asks about node.exe: allow it on private networks too
            (Matter uses UDP 5540, 5550 and mDNS 5353).
Moving:     on the old AuraCore, System -> Backup -> Download a backup. Here, on the first start,
            choose "Restore from a backup" and point the folders to where the files are on this machine.
Autostart:  Task Scheduler -> Create Task -> "At log on" or "At startup" -> AuraCore.exe -open never
Matter:     $matter
TXT
  (cd "$WORK/$label" && zip -q -r "$OLDPWD/$DIST/AuraCore-$VERSION-Windows-$label.zip" AuraCore)
done

(cd "$DIST" && shasum -a 256 AuraCore-"$VERSION"-* > SHA256SUMS)
ls -lh "$DIST"
