#!/usr/bin/env bash
# Builds a self-contained Apple Silicon AuraCore DMG, PKG, and ZIP.
set -euo pipefail
cd "$(dirname "$0")/.."

VERSION="${1:-1.0.5-alpha}"
BUNDLE="${AIOSTREAMS_BUNDLE:-}"
if [ -z "$BUNDLE" ] || [ ! -f "$BUNDLE/packages/server/dist/server.js" ] || [ ! -x "$BUNDLE/node" ]; then
  echo "Set AIOSTREAMS_BUNDLE to a built AuraStreams runtime bundle." >&2
  exit 1
fi
DIST="dist/$VERSION"
if [ -e "$DIST" ]; then
  echo "Refusing to overwrite existing release directory: $DIST" >&2
  exit 1
fi
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$DIST" "$WORK/AuraCore.app/Contents/MacOS" "$WORK/AuraCore.app/Contents/Resources"

GOOS=darwin GOARCH=arm64 CGO_ENABLED=0 go build -trimpath \
  -ldflags "-s -w -X main.version=$VERSION" \
  -o "$WORK/AuraCore.app/Contents/MacOS/AuraCoreServer" ./cmd/auracore
xcrun --sdk macosx clang -fobjc-arc -O -target arm64-apple-macos12.0 \
  -isysroot /Library/Developer/CommandLineTools/SDKs/MacOSX15.4.sdk \
  -framework Cocoa -o "$WORK/AuraCore.app/Contents/MacOS/AuraCore" mac/AuraCoreMenuBar.m
cp -R "$BUNDLE" "$WORK/AuraCore.app/Contents/Resources/aurastreams"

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
