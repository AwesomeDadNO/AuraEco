#!/usr/bin/env bash
# Builds AMC for Windows, macOS and Linux as single files anyone can start.
#
#   scripts/release.sh            version from git (or today's date)
#   scripts/release.sh 1.0.0      a given version
#
# Output in dist/<version>/:
#   AMC-<v>-Windows-x64.exe, AMC-<v>-Windows-ARM64.exe   double-click
#   AMC-<v>-macOS.zip                                     AMC.app (Apple silicon + Intel)
#   AMC-<v>-Linux-x64.tar.gz, -ARM64, -ARMv7 (Raspberry Pi)
#   SHA256SUMS
#
# Needs Go. The macOS app is put together with lipo, iconutil and codesign,
# so run this on a Mac; elsewhere the macOS app is skipped.
set -euo pipefail
cd "$(dirname "$0")/.."

VERSION="${1:-$(git describe --tags --always --dirty 2>/dev/null || date +%Y.%m.%d)}"
VERSION="${VERSION#v}"
DIST="dist/$VERSION"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
rm -rf "$DIST"
mkdir -p "$DIST"

LDFLAGS="-s -w -X main.version=$VERSION"
build() { # goos goarch out [goarm]
  echo "  $1/$2${4:+ v$4} -> $3"
  CGO_ENABLED=0 GOOS="$1" GOARCH="$2" GOARM="${4:-}" \
    go build -trimpath -ldflags "$LDFLAGS" -o "$3" ./cmd/amc
}

echo "AMC $VERSION"

# ---- Windows: the .exe is all there is to download.
build windows amd64 "$DIST/AMC-$VERSION-Windows-x64.exe"
build windows arm64 "$DIST/AMC-$VERSION-Windows-ARM64.exe"

# ---- Linux: in a .tar.gz so the file stays executable after download.
for t in "amd64 x64" "arm64 ARM64" "arm ARMv7 7"; do
  set -- $t
  dir="$WORK/linux-$2"
  mkdir -p "$dir"
  build linux "$1" "$dir/amc" "${3:-}"
  cp docs/install.md "$dir/LES-MEG.md"
  tar -C "$dir" -czf "$DIST/AMC-$VERSION-Linux-$2.tar.gz" amc LES-MEG.md
done

# ---- macOS: one AMC.app for Apple silicon and Intel.
if command -v lipo >/dev/null && command -v iconutil >/dev/null; then
  build darwin arm64 "$WORK/amc-arm64"
  build darwin amd64 "$WORK/amc-amd64"
  app="$WORK/AMC.app"
  mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources"
  lipo -create -output "$app/Contents/MacOS/AMC" "$WORK/amc-arm64" "$WORK/amc-amd64"

  go run ./scripts/mkicon -png "$WORK/icon.png"
  set_dir="$WORK/AMC.iconset"
  mkdir -p "$set_dir"
  for s in 16 32 128 256 512; do
    sips -z $s $s "$WORK/icon.png" --out "$set_dir/icon_${s}x${s}.png" >/dev/null
    sips -z $((s * 2)) $((s * 2)) "$WORK/icon.png" --out "$set_dir/icon_${s}x${s}@2x.png" >/dev/null
  done
  iconutil -c icns "$set_dir" -o "$app/Contents/Resources/AMC.icns"

  # LSUIElement: AMC has no windows of its own (the admin page is in the
  # browser), so it stays out of the Dock. Stop it from the admin page.
  cat > "$app/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleExecutable</key><string>AMC</string>
  <key>CFBundleIdentifier</key><string>no.aura.amc</string>
  <key>CFBundleName</key><string>AMC</string>
  <key>CFBundleDisplayName</key><string>AuraMusic Companion</string>
  <key>CFBundleIconFile</key><string>AMC</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>$VERSION</string>
  <key>CFBundleVersion</key><string>$VERSION</string>
  <key>LSMinimumSystemVersion</key><string>12.0</string>
  <key>LSUIElement</key><true/>
  <key>NSHighResolutionCapable</key><true/>
</dict>
</plist>
PLIST
  # Ad-hoc signature: required for Apple silicon to run it at all. Without a
  # paid Developer ID, the first start is right-click → Open (see install.md).
  codesign --force --deep --sign - "$app"
  cp docs/install.md "$WORK/LES-MEG.md"
  (cd "$WORK" && ditto -c -k --norsrc --noextattr --noacl --keepParent AMC.app "AMC-$VERSION-macOS.zip" && zip -q "AMC-$VERSION-macOS.zip" LES-MEG.md)
  mv "$WORK/AMC-$VERSION-macOS.zip" "$DIST/"
else
  echo "  (macOS-appen hoppes over: lipo/iconutil finnes bare på Mac)"
fi

(cd "$DIST" && shasum -a 256 AMC-* > SHA256SUMS)
echo
ls -lh "$DIST"
