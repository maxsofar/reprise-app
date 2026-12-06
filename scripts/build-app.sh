#!/usr/bin/env bash
# Builds PlayerMac and wraps it in build/Reprise.app with the Info.plist keys a networked
# player needs (plain-HTTP streams from a LAN server, local network access).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CONFIG="${1:-release}"
APP="$ROOT/build/Reprise.app"

swift build --package-path "$ROOT" -c "$CONFIG" --product PlayerMac
BIN="$(swift build --package-path "$ROOT" -c "$CONFIG" --show-bin-path)/PlayerMac"

rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp "$ROOT/THIRD-PARTY-NOTICES.md" "$APP/Contents/Resources/"
# SwiftPM records the deployment target as the SDK version, which makes macOS draw the app
# in its older look (opaque sidebar, no Liquid Glass). Record the SDK it was really built with.
SDK_VERSION="$(xcrun --sdk macosx --show-sdk-version)"
xcrun vtool -set-build-version macos 15.0 "$SDK_VERSION" -replace -output "$APP/Contents/MacOS/Player" "$BIN"

cat > "$APP/Contents/Info.plist" <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleName</key><string>Reprise</string>
    <key>CFBundleDisplayName</key><string>Reprise</string>
    <key>CFBundleIdentifier</key><string>dev.reprise.mac</string>
    <key>CFBundleExecutable</key><string>Player</string>
    <key>CFBundlePackageType</key><string>APPL</string>
    <key>CFBundleShortVersionString</key><string>0.1.0</string>
    <key>CFBundleVersion</key><string>1</string>
    <key>LSMinimumSystemVersion</key><string>15.0</string>
    <key>LSApplicationCategoryType</key><string>public.app-category.entertainment</string>
    <key>NSHighResolutionCapable</key><true/>
    <!-- Videos open with Player from Finder ("Open With", or dropped on the Dock icon). -->
    <key>CFBundleDocumentTypes</key>
    <array>
        <dict>
            <key>CFBundleTypeName</key><string>Video</string>
            <key>CFBundleTypeRole</key><string>Viewer</string>
            <key>LSHandlerRank</key><string>Alternate</string>
            <key>LSItemContentTypes</key>
            <array>
                <string>public.movie</string>
                <string>org.matroska.mkv</string>
                <string>public.avi</string>
                <string>public.mpeg-2-transport-stream</string>
            </array>
        </dict>
    </array>
    <key>NSLocalNetworkUsageDescription</key>
    <string>Player streams video from media servers on your local network.</string>
    <key>NSAppTransportSecurity</key>
    <dict>
        <!-- TorrServer and most home media servers speak plain HTTP. -->
        <key>NSAllowsArbitraryLoads</key><true/>
    </dict>
</dict>
</plist>
PLIST

# The app icon: iPad/PlayerPad/AppIcon.icon (made in Icon Composer), compiled to Assets.car plus a fallback .icns.
mkdir -p "$APP/Contents/Resources"
ICONTMP="$(mktemp -d)"
xcrun actool "$ROOT/iPad/PlayerPad/AppIcon.icon" --compile "$ICONTMP" --platform macosx --minimum-deployment-target 26.0 \
  --app-icon AppIcon --include-all-app-icons --output-partial-info-plist "$ICONTMP/partial.plist" >/dev/null
cp "$ICONTMP/Assets.car" "$ICONTMP/AppIcon.icns" "$APP/Contents/Resources/"
/usr/libexec/PlistBuddy -c "Add :CFBundleIconFile string AppIcon" -c "Add :CFBundleIconName string AppIcon" "$APP/Contents/Info.plist"
rm -rf "$ICONTMP"

# The TMDB token (artwork for files), from android/local.properties or $TMDB_TOKEN; never in git.
TMDB="${TMDB_TOKEN:-$(sed -n 's/^tmdb\.token=//p' "$ROOT/android/local.properties" 2>/dev/null | head -1)}"
if [ -n "$TMDB" ]; then
    /usr/libexec/PlistBuddy -c "Add :TMDBToken string $TMDB" "$APP/Contents/Info.plist"
fi
# The Google OAuth client for Drive sync (see sync-server/README.md), from the same file.
GID="${GOOGLE_CLIENT_ID:-$(sed -n 's/^google\.clientId=//p' "$ROOT/android/local.properties" 2>/dev/null | head -1)}"
GSECRET="${GOOGLE_CLIENT_SECRET:-$(sed -n 's/^google\.clientSecret=//p' "$ROOT/android/local.properties" 2>/dev/null | head -1)}"
if [ -n "$GID" ]; then
    /usr/libexec/PlistBuddy -c "Add :GoogleClientID string $GID" -c "Add :GoogleClientSecret string $GSECRET" "$APP/Contents/Info.plist"
fi

# Signed with a developer certificate when there is one (or $SIGN_IDENTITY), so the Keychain keeps
# trusting the app from build to build; an ad-hoc signature changes every build, and the Keychain
# asks for access again each time.
IDENTITY="${SIGN_IDENTITY:-$(security find-identity -v -p codesigning 2>/dev/null | sed -n 's/.*"\(Apple Development:[^"]*\)".*/\1/p' | head -1)}"
# VERSION=1.2 sets the version shown in About; HARDENED=1 (scripts/release-mac.sh) adds the hardened runtime and a
# secure timestamp, which Apple's notarization requires.
if [ -n "${VERSION:-}" ]; then
    /usr/libexec/PlistBuddy -c "Set :CFBundleShortVersionString $VERSION" -c "Set :CFBundleVersion ${BUILD:-$VERSION}" "$APP/Contents/Info.plist"
fi
if [ -n "${HARDENED:-}" ]; then
    codesign --force --options runtime --timestamp --sign "${IDENTITY:--}" "$APP" >/dev/null
else
    codesign --force --sign "${IDENTITY:--}" "$APP" >/dev/null
fi
echo "Built $APP"
