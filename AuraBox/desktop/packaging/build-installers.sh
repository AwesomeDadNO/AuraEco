#!/bin/sh
# Builds the Windows and Linux installers on this Mac into dist/:
#   AuraBox-Setup-<version>.exe   Windows 10/11 setup wizard, no administrator rights needed (NSIS)
#   aurabox_<version>_amd64.deb   Ubuntu/Debian/Mint: double-click opens the App Center (libVLC is pulled in)
# plus the portable zip/tar.gz. Needs makensis in tools/nsis (see README) and the Java runtimes in desktop/runtimes.
set -e
cd "$(dirname "$0")/../.."
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
NSIS="$(ls -d tools/nsis/makensis/*/ 2>/dev/null | tail -1)"
[ -x "$NSIS/bin/makensis" ] || { echo "Missing tools/nsis (see README: makensis bottle)"; exit 1; }

./gradlew -q :desktop:portableAll -Paura.ios=false
VERSION="$(./gradlew -q :desktop:appVersion -Paura.ios=false | tail -1)"
BUILD="$(./gradlew -q :desktop:appBuildNumber -Paura.ios=false | tail -1)"
PORTABLE=desktop/build/portable
WORK=desktop/build/installers
rm -rf "$WORK"; mkdir -p "$WORK" dist

# Wizard picture (164x314): the app icon on the app's dark background.
sips -s format png -z 164 164 desktop/icons/AuraBox.png --out "$WORK/icon164.png" >/dev/null
sips -p 314 164 --padColor 0B1418 "$WORK/icon164.png" --out "$WORK/wizard.png" >/dev/null
sips -s format bmp "$WORK/wizard.png" --out "$WORK/wizard32.bmp" >/dev/null && python3 -I desktop/packaging/bmp24.py "$WORK/wizard32.bmp" "$WORK/wizard.bmp" || true
WIZARD=""; [ -f "$WORK/wizard.bmp" ] && WIZARD="$PWD/$WORK/wizard.bmp"

LC_ALL=en_US.UTF-8 LANG=en_US.UTF-8 NSISDIR="$PWD/${NSIS}share/nsis" "$NSIS/bin/makensis" -V2 \
  -DVERSION="$VERSION" -DBUILD="$BUILD" -DJAR="$PWD/$PORTABLE/AuraBox-windows-x64.jar" \
  -DRUNTIME="$PWD/desktop/runtimes/windows-x64/runtime" -DLIBVLC="$PWD/desktop/resources/windows-x64/libvlc" \
  -DICON="$PWD/desktop/icons/AuraBox.ico" ${WIZARD:+"-DWIZARD=$WIZARD"} -DOUTFILE="$PWD/dist/AuraBox-Setup-$VERSION-build$BUILD.exe" \
  desktop/packaging/AuraBox.nsi
echo "Done: dist/AuraBox-Setup-$VERSION-build$BUILD.exe"

sips -z 512 512 desktop/icons/AuraBox.png --out "$WORK/aurabox-512.png" >/dev/null
python3 -I desktop/packaging/build-deb.py "$VERSION" "$PORTABLE/AuraBox-linux-x64.jar" desktop/runtimes/linux-x64/runtime \
  "$WORK/aurabox-512.png" "dist/aurabox_${VERSION}_amd64.deb"

cp "$PORTABLE/AuraBox-windows-x64.zip" "$PORTABLE/AuraBox-linux-x64.tar.gz" dist/
rm -rf "$WORK"
