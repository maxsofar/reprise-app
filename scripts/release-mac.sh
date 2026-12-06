#!/usr/bin/env bash
# Builds, signs (Developer ID), notarizes and staples the Mac app, then attaches Reprise-<version>-mac.zip to the
# GitHub release for the tag. Run on your Mac after the Android workflow has made the release:
#
#   scripts/release-mac.sh v0.3
#
# Once, beforehand:
#   1. A "Developer ID Application" certificate in your Keychain (Xcode > Settings > Accounts > Manage Certificates > +).
#   2. A notarization profile:  xcrun notarytool store-credentials reprise-notary
#      (asks for your Apple ID, team ID and an app-specific password from account.apple.com). Nothing goes into git.
# $NOTARY_PROFILE and $SIGN_IDENTITY override the defaults.
set -euo pipefail

TAG="${1:?usage: scripts/release-mac.sh vX.Y}"
VERSION="${TAG#v}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PROFILE="${NOTARY_PROFILE:-reprise-notary}"
IDENTITY="${SIGN_IDENTITY:-$(security find-identity -v -p codesigning 2>/dev/null | sed -n 's/.*"\(Developer ID Application:[^"]*\)".*/\1/p' | head -1)}"

[ -n "$IDENTITY" ] || { echo "No \"Developer ID Application\" certificate in the Keychain. See the top of this script." >&2; exit 1; }
xcrun notarytool history --keychain-profile "$PROFILE" >/dev/null 2>&1 \
    || { echo "No notarization profile \"$PROFILE\". Run: xcrun notarytool store-credentials $PROFILE" >&2; exit 1; }
gh release view "$TAG" >/dev/null 2>&1 \
    || { echo "No GitHub release for $TAG yet. Push the tag and let the Android workflow finish first." >&2; exit 1; }

echo "Signing as $IDENTITY"
VERSION="$VERSION" HARDENED=1 SIGN_IDENTITY="$IDENTITY" "$ROOT/scripts/build-app.sh"
APP="$ROOT/build/Reprise.app"
ZIP="$ROOT/build/Reprise-$VERSION-mac.zip"

codesign --verify --deep --strict --verbose=2 "$APP"
ditto -c -k --keepParent "$APP" "$ZIP"

echo "Notarizing (a few minutes)..."
xcrun notarytool submit "$ZIP" --keychain-profile "$PROFILE" --wait
xcrun stapler staple "$APP"
# The stapled app, zipped again, is what people download.
rm -f "$ZIP"
ditto -c -k --keepParent "$APP" "$ZIP"
spctl --assess --type execute --verbose=2 "$APP"

( cd "$ROOT/build" && shasum -a 256 "$(basename "$ZIP")" > "$(basename "$ZIP").sha256" )
gh release upload "$TAG" "$ZIP" "$ZIP.sha256" --clobber
echo "Attached $(basename "$ZIP") to $TAG"

# FFmpeg's licence asks for a credit where the app is downloaded.
NOTES="$(gh release view "$TAG" --json body --jq .body)"
case "$NOTES" in
    *FFmpeg*) ;;
    *) gh release edit "$TAG" --notes "$NOTES

The Mac app includes libraries from FFmpeg (LGPL 2.1 or later): https://github.com/maxsofar/reprise-app/blob/main/THIRD-PARTY-NOTICES.md" ;;
esac
