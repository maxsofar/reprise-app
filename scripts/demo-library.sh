#!/usr/bin/env bash
# A demo library for screenshots and trying the apps without a real server: titles that are free to use (Blender's
# open movies, public-domain classics, the CC-licensed series Pioneer One) as small placeholder clips, one folder per
# title named "Title (Year)" as Lampa names them, served by
# scripts/mock_torrserver.py. The apps find artwork and descriptions on TMDB from the names, so they look like a real
# library; the videos themselves are just coloured gradients with a tone.
#
#   scripts/demo-library.sh            # builds build/demo-media on first run, then serves it on :8090
#   scripts/demo-library.sh build      # only builds
#
# Point an app at it: this Mac's address and port 8090 (Android emulator: 10.0.2.2:8090).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MEDIA="$ROOT/build/demo-media"

movies=(
  "Big Buck Bunny (2008)|Big.Buck.Bunny.2008.1080p.BluRay.x264.mkv"
  "Sintel (2010)|Sintel.2010.1080p.BluRay.x264.mkv"
  "Tears of Steel (2012)|Tears.of.Steel.2012.1080p.BluRay.x264.mkv"
  "Elephants Dream (2006)|Elephants.Dream.2006.1080p.BluRay.x264.mkv"
  "Spring (2019)|Spring.2019.1080p.WEB-DL.x264.mkv"
  "Cosmos Laundromat (2015)|Cosmos.Laundromat.2015.1080p.WEB-DL.x264.mkv"
  "Night of the Living Dead (1968)|Night.of.the.Living.Dead.1968.1080p.BluRay.x264.mkv"
  "Nosferatu (1922)|Nosferatu.1922.1080p.BluRay.x264.mkv"
  "Metropolis (1927)|Metropolis.1927.1080p.BluRay.x264.mkv"
  "A Trip to the Moon (1902)|A.Trip.to.the.Moon.1902.1080p.BluRay.x264.mkv"
)
show="Pioneer One (2010)"
episodes=(1 2 3 4 5 6)

clip() { # clip <path> <seconds> <hue 0-360>
  local out="$1" secs="$2" hue="$3"
  ffmpeg -v error -y -f lavfi -i "gradients=s=640x360:d=$secs:speed=0.02:c0=0x$(printf '%02x%02x%02x' $((hue % 200 + 30)) $(((hue * 3) % 160 + 40)) $(((hue * 7) % 180 + 50))):c1=0x101018" \
    -f lavfi -i "sine=f=$((200 + hue)):d=$secs" -c:v libx264 -preset veryfast -crf 34 -pix_fmt yuv420p -c:a aac -b:a 32k -shortest "$out"
}

build() {
  command -v ffmpeg >/dev/null || { echo "ffmpeg is needed (brew install ffmpeg)" >&2; exit 1; }
  mkdir -p "$MEDIA"
  local n=0
  for m in "${movies[@]}"; do
    n=$((n + 1))
    folder="$MEDIA/${m%%|*}"
    [ -d "$folder" ] || { mkdir -p "$folder"; clip "$folder/${m##*|}" 120 $((n * 37)); }
  done
  folder="$MEDIA/$show"
  if [ ! -d "$folder" ]; then
    mkdir -p "$folder"
    for e in "${episodes[@]}"; do clip "$folder/Pioneer.One.S01E0$e.1080p.WEB-DL.x264.mkv" 90 $((e * 53)); done
  fi
  echo "Demo library in $MEDIA"
}

if [ "${1:-}" = build ]; then build; exit 0; fi
[ -d "$MEDIA" ] || build
exec python3 "$ROOT/scripts/mock_torrserver.py" --media "$MEDIA" --port 8090 --tmdb
