#!/usr/bin/env bash
# Writes iPad/Secrets.xcconfig (out of git) with the TMDB token from android/local.properties
# (tmdb.token=…), or from $TMDB_TOKEN, and the Google client for Drive sync (google.clientId=…,
# google.clientSecret=…) when it's there. The Mac's build-app.sh reads the same places itself.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TOKEN="${TMDB_TOKEN:-$(sed -n 's/^tmdb\.token=//p' "$ROOT/android/local.properties" 2>/dev/null | head -1)}"
if [ -z "$TOKEN" ]; then echo "No TMDB token in android/local.properties or \$TMDB_TOKEN" >&2; exit 1; fi
umask 077
GID="${GOOGLE_CLIENT_ID:-$(sed -n 's/^google\.clientId=//p' "$ROOT/android/local.properties" 2>/dev/null | head -1)}"
GSECRET="${GOOGLE_CLIENT_SECRET:-$(sed -n 's/^google\.clientSecret=//p' "$ROOT/android/local.properties" 2>/dev/null | head -1)}"
{
    printf 'TMDB_TOKEN = %s\n' "$TOKEN"
    printf 'GOOGLE_CLIENT_ID = %s\n' "$GID"
    printf 'GOOGLE_CLIENT_SECRET = %s\n' "$GSECRET"
} > "$ROOT/iPad/Secrets.xcconfig"
echo "Wrote iPad/Secrets.xcconfig"
