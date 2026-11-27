#!/usr/bin/env bash
# Builds AuraCore for Windows, macOS, and Linux as self-contained static binaries.
set -euo pipefail
cd "$(dirname "$0")/.."

VERSION="${1:-1.0.3-alpha}"
DIST="dist/$VERSION"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
AIOSTREAMS_BUNDLE="${AIOSTREAMS_BUNDLE:-}"
if [ -e "$DIST" ]; then
  echo "Refusing to overwrite existing release directory: $DIST" >&2
  exit 1
fi
mkdir -p "$DIST"

export GOTMPDIR="/tmp"
mkdir -p /tmp/auracore-build

LDFLAGS="-s -w -X main.version=$VERSION"
build() { # goos goarch out [goarm]
  echo "  $1/$2${4:+ v$4} -> $3"
  TMPDIR="/tmp/auracore-build" CGO_ENABLED=0 GOOS="$1" GOARCH="$2" GOARM="${4:-}" \
    go build -trimpath -ldflags "$LDFLAGS" -o "$3" ./cmd/auracore
}

echo "AuraCore $VERSION"

build windows amd64 "$DIST/AuraCore-$VERSION-Windows-x64.exe"
build windows arm64 "$DIST/AuraCore-$VERSION-Windows-ARM64.exe"

for t in "amd64 x64" "arm64 ARM64" "arm ARMv7 7"; do
  set -- $t
  dir="$WORK/linux-$2"
  mkdir -p "$dir"
  build linux "$1" "$dir/auracore" "${3:-}"
  tar -C "$dir" -czf "$DIST/AuraCore-$VERSION-Linux-$2.tar.gz" auracore
done

if command -v lipo >/dev/null; then
  if [ -z "$AIOSTREAMS_BUNDLE" ] || [ ! -f "$AIOSTREAMS_BUNDLE/packages/server/dist/server.js" ]; then
    echo "Set AIOSTREAMS_BUNDLE to a built AuraStreams runtime bundle before creating the macOS app." >&2
    exit 1
  fi
  build darwin arm64 "$WORK/auracore-arm64"
  build darwin amd64 "$WORK/auracore-amd64"
  app="$WORK/AuraCore.app"
  mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources"
  cp -R "$AIOSTREAMS_BUNDLE" "$app/Contents/Resources/aurastreams"
  lipo -create -output "$app/Contents/MacOS/AuraCoreServer" "$WORK/auracore-arm64" "$WORK/auracore-amd64"
  swiftc -O -target arm64-apple-macos12.0 -o "$WORK/AuraCore-arm64" mac/AuraCoreMenuBar.swift
  swiftc -O -target x86_64-apple-macos12.0 -o "$WORK/AuraCore-amd64" mac/AuraCoreMenuBar.swift
  lipo -create -output "$app/Contents/MacOS/AuraCore" "$WORK/AuraCore-arm64" "$WORK/AuraCore-amd64"

  cat > "$app/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleExecutable</key><string>AuraCore</string>
  <key>CFBundleIdentifier</key><string>no.aura.core</string>
  <key>CFBundleName</key><string>AuraCore</string>
  <key>CFBundleDisplayName</key><string>AuraCore Master Hub</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>$VERSION</string>
  <key>CFBundleVersion</key><string>$VERSION</string>
  <key>LSMinimumSystemVersion</key><string>12.0</string>
  <key>LSUIElement</key><true/>
  <key>LSMultipleInstancesProhibited</key><true/>
</dict>
PLIST
  codesign --force --deep --sign - "$app"
  abs_dist="$(pwd)/$DIST"
  (cd "$WORK" && zip -q -r "$abs_dist/AuraCore-$VERSION-macOS.zip" AuraCore.app)
  hdiutil create -volname AuraCore -srcfolder "$app" -ov -format UDZO "$abs_dist/AuraCore-$VERSION-macOS.dmg" >/dev/null
  if command -v pkgbuild >/dev/null; then
    mkdir -p "$WORK/pkgroot/Applications"
    cp -R "$app" "$WORK/pkgroot/Applications/AuraCore.app"
    pkgbuild --root "$WORK/pkgroot" --identifier no.aura.core --version "$VERSION" \
      --install-location / "$abs_dist/AuraCore-$VERSION-macOS.pkg" >/dev/null
  fi
fi

(cd "$DIST" && shasum -a 256 AuraCore-* > SHA256SUMS)
echo
ls -lh "$DIST"
