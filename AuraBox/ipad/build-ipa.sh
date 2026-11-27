#!/bin/sh
# Builds an UNSIGNED AuraBox.ipa for iPad (arm64) into dist/.
# AltStore/SideStore (with AltServer on a Windows or Mac machine) signs it with your Apple ID
# when it is installed, and signs it again automatically every 7 days over Wi-Fi.
# Needs: Xcode with the iOS SDK, and the Xcode license accepted (sudo xcodebuild -license accept).
set -e
if [ ! -d "$(dirname "$0")/iosApp/Vendor/MobileVLCKit.xcframework" ]; then
  echo "Missing ipad/iosApp/Vendor/MobileVLCKit.xcframework (see README: MobileVLCKit 3.7.5 from download.videolan.org)"; exit 1
fi
cd "$(dirname "$0")/.."
export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
OUT="$PWD/ipad/build/xcode"
xcodebuild -project ipad/iosApp/iosApp.xcodeproj -target iosApp -configuration Release -sdk iphoneos ARCHS=arm64 \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" SYMROOT="$OUT" build
STAGE="$PWD/ipad/build/ipa"
mkdir -p "$STAGE/Payload" dist
rm -rf "$STAGE/Payload/AuraBox.app"
cp -R "$OUT/Release-iphoneos/AuraBox.app" "$STAGE/Payload/"
# MobileVLCKit ships armv7/armv7s slices too; iPads with iPadOS 16+ are arm64 only.
FW="$STAGE/Payload/AuraBox.app/Frameworks/MobileVLCKit.framework/MobileVLCKit"
if [ -f "$FW" ] && lipo -info "$FW" | grep -q armv7; then lipo "$FW" -thin arm64 -output "$FW.thin" && mv "$FW.thin" "$FW"; fi
(cd "$STAGE" && rm -f AuraBox.ipa && zip -qry AuraBox.ipa Payload)
cp "$STAGE/AuraBox.ipa" dist/AuraBox-ipad-unsigned.ipa
echo "Done: dist/AuraBox-ipad-unsigned.ipa"
