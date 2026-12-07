#!/usr/bin/env bash
# Builds a self-contained Apple Silicon AuraCore DMG, PKG, and ZIP.
set -euo pipefail
cd "$(dirname "$0")/.."

VERSION="${1:-1.0.5-alpha}"
# The Matter controller helper runs on a bundled Node (official arm64 binary from nodejs.org).
NODE_BIN="${AURA_NODE:-}"
if [ -z "$NODE_BIN" ] || [ ! -x "$NODE_BIN" ]; then
  echo "Set AURA_NODE to an Apple Silicon node binary (from the nodejs.org darwin-arm64 tarball)." >&2
  exit 1
fi
# Its packages come from npm:
#   cd matter && npm ci --ignore-scripts
if [ ! -d matter/node_modules/@project-chip/matter.js ]; then
  echo "Install the Matter helper's packages first: (cd matter && npm ci --ignore-scripts)" >&2
  exit 1
fi
# AuraSystems' TMDB key comes from tmdb.key (git-ignored) or AURA_TMDB_KEY, never from the source.
TMDB_KEY="${AURA_TMDB_KEY:-$(cat tmdb.key 2>/dev/null || true)}"
TMDB_KEY="$(printf %s "$TMDB_KEY" | tr -d '[:space:]')"
[ -n "$TMDB_KEY" ] || echo "Note: no tmdb.key or AURA_TMDB_KEY; this build has no built-in TMDB key." >&2
DIST="dist/$VERSION"
if [ -e "$DIST" ]; then
  echo "Refusing to overwrite existing release directory: $DIST" >&2
  exit 1
fi
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$DIST" "$WORK/AuraCore.app/Contents/MacOS" "$WORK/AuraCore.app/Contents/Resources"

GOOS=darwin GOARCH=arm64 CGO_ENABLED=0 go build -trimpath \
  -ldflags "-s -w -X main.version=$VERSION -X github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/media.BuiltinTMDBKey=$TMDB_KEY" \
  -o "$WORK/AuraCore.app/Contents/MacOS/AuraCoreServer" ./cmd/auracore
xcrun --sdk macosx clang -fobjc-arc -O -target arm64-apple-macos12.0 \
  -isysroot /Library/Developer/CommandLineTools/SDKs/MacOSX15.4.sdk \
  -framework Cocoa -o "$WORK/AuraCore.app/Contents/MacOS/AuraCore" mac/AuraCoreMenuBar.m
mkdir -p "$WORK/AuraCore.app/Contents/Resources/node"
cp "$NODE_BIN" "$WORK/AuraCore.app/Contents/Resources/node/node"
# Matter helper: the script plus its packages, without source maps, type files and CommonJS builds (it runs as ESM).
MATTER="$WORK/AuraCore.app/Contents/Resources/matter"
mkdir -p "$MATTER"
cp matter/aura-matter.mjs matter/aura-bridge.mjs matter/package.json "$MATTER/"
cp -R matter/node_modules "$MATTER/node_modules"
find "$MATTER/node_modules" \( -name "*.map" -o -name "*.d.ts" -o -name "*.d.cts" -o -name "*.d.mts" \) -delete
find "$MATTER/node_modules" -type d -path "*/dist/cjs" -prune -exec rm -rf {} +

cat > "$WORK/AuraCore.app/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleExecutable</key><string>AuraCore</string>
  <key>CFBundleIdentifier</key><string>no.aura.core</string>
  <key>CFBundleName</key><string>AuraCore</string>
  <key>CFBundleDisplayName</key><string>AuraCore</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>$VERSION</string>
  <key>CFBundleVersion</key><string>$VERSION</string>
  <key>LSMinimumSystemVersion</key><string>12.0</string>
  <key>LSUIElement</key><true/>
  <key>LSMultipleInstancesProhibited</key><true/>
</dict>
</plist>
PLIST

codesign --force --deep --sign - "$WORK/AuraCore.app"
ditto -c -k --sequesterRsrc --keepParent "$WORK/AuraCore.app" "$DIST/AuraCore-$VERSION-macOS-AppleSilicon.zip"
hdiutil create -volname AuraCore -srcfolder "$WORK/AuraCore.app" -ov -format UDZO "$DIST/AuraCore-$VERSION-macOS-AppleSilicon.dmg" >/dev/null
mkdir -p "$WORK/pkgroot/Applications"
cp -R "$WORK/AuraCore.app" "$WORK/pkgroot/Applications/AuraCore.app"
pkgbuild --root "$WORK/pkgroot" --identifier no.aura.core --version "$VERSION" \
  --install-location / "$DIST/AuraCore-$VERSION-macOS-AppleSilicon.pkg" >/dev/null
(cd "$DIST" && shasum -a 256 AuraCore-* > SHA256SUMS)
ls -lh "$DIST"
