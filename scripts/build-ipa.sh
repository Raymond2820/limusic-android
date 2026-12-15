#!/usr/bin/env bash
# Build an unsigned Release .ipa of the iOS app for sideloading with SideStore (which re-signs it).
#
# Usage:  scripts/build-ipa.sh
# Output: iosApp/build/ipa/Limusic.ipa (iosApp/build/ is gitignored)
#
# Regenerates the Xcode project with XcodeGen, builds the iosApp scheme for generic iOS devices in
# Release with code signing off, then zips Payload/Limusic.app into the .ipa. The Kotlin framework is
# built by the target's pre-build script (Release, so a cold build takes a while).
#
# Requires: Xcode, xcodegen (brew install xcodegen), JDK 21 for Gradle.
set -euo pipefail
cd "$(dirname "$0")/../iosApp"

die() { echo "ERROR: $*" >&2; exit 1; }
command -v xcodegen >/dev/null || die "xcodegen not found (brew install xcodegen)"
command -v xcodebuild >/dev/null || die "xcodebuild not found (install Xcode)"

DERIVED="build"
OUT="build/ipa"
APP="$DERIVED/Build/Products/Release-iphoneos/Limusic.app"

echo "==> xcodegen generate"
xcodegen generate --quiet

# The Release Kotlin/Native link runs out of heap with gradle.properties' 5 GB, so link it here with
# more. Xcode's pre-build step (embedAndSignAppleFrameworkForXcode) then finds it up to date.
# Override with IPA_GRADLE_XMX=10g if it still runs out. --no-daemon: a daemon kept from an earlier
# Release link starts the next one with its old generation already full and spends it in GC.
echo "==> Kotlin framework (Release, iosArm64, -Xmx${IPA_GRADLE_XMX:-8g})"
(cd .. && ./gradlew -q --no-daemon \
  -Dorg.gradle.jvmargs="-Xmx${IPA_GRADLE_XMX:-8g} -XX:+UseParallelGC" \
  :composeApp:linkReleaseFrameworkIosArm64)

echo "==> xcodebuild Release (unsigned)"
rm -rf "$APP"
xcodebuild \
  -project iosApp.xcodeproj \
  -scheme iosApp \
  -configuration Release \
  -destination 'generic/platform=iOS' \
  -derivedDataPath "$DERIVED" \
  CODE_SIGNING_ALLOWED=NO \
  CODE_SIGNING_REQUIRED=NO \
  CODE_SIGN_IDENTITY="" \
  build -quiet

[ -d "$APP" ] || die "build finished but $APP is missing"

echo "==> packaging"
rm -rf "$OUT"
mkdir -p "$OUT/Payload"
cp -R "$APP" "$OUT/Payload/"
# ditto keeps symlinks and permissions (frameworks need both); --norsrc leaves out macOS resource forks.
(cd "$OUT" && ditto -c -k --norsrc --keepParent Payload Limusic.ipa)
rm -rf "$OUT/Payload"

IPA="$(cd "$OUT" && pwd)/Limusic.ipa"
echo "==> done: $IPA ($(du -h "$IPA" | cut -f1))"
