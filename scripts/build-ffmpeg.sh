#!/usr/bin/env bash
# Builds a minimal LGPL FFmpeg (libavformat + libavcodec + libavutil) as static libraries for
# iPadOS, the iPadOS simulator and macOS (Apple silicon), and packs them into
# Frameworks/CFFmpeg.xcframework with the Swift module map the RemuxEngine imports.
#
# Only what the remux engine needs is enabled: Matroska/MP4/AVI/TS demuxing, the MP4 muxer
# (init segments), HTTP/file input, a few parsers and audio decoders for stream probing, plus
# DTS/TrueHD decoders, libswresample and the AC-3 encoder to convert audio Apple can't play, and
# the PGS/VobSub decoders for picture subtitles (drawn over the video).
# Video is never re-encoded, except old formats Apple can't decode (MPEG-4 ASP/XviD/DivX, MS-MPEG4,
# WMV, MPEG-1/2): those are decoded in software and re-encoded as H.264 by VideoToolbox.
# No GPL or non-free parts.
#
#   scripts/build-ffmpeg.sh [path/to/ffmpeg-X.Y.Z.tar.xz]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TARBALL="${1:-$ROOT/vendor/download/ffmpeg-9.0.1.tar.xz}"
WORK="$ROOT/vendor/ffmpeg-build"
OUT="$ROOT/Frameworks/CFFmpeg.xcframework"
JOBS="$(sysctl -n hw.ncpu)"

rm -rf "$WORK"
mkdir -p "$WORK/src"
tar -xJf "$TARBALL" -C "$WORK/src" --strip-components 1
SRC="$WORK/src"

CONFIG=(
    --disable-everything --disable-programs --disable-doc --disable-debug --disable-autodetect
    --enable-static --disable-shared --enable-pic
    --disable-avdevice --disable-avfilter --disable-swscale --enable-swresample
    --enable-network --enable-zlib
    --enable-protocol=file,http,tcp
    --enable-demuxer=matroska,mov,avi,mpegts,flv,asf,mpegps
    --enable-muxer=mp4,mov
    --enable-parser=h264,hevc,av1,aac,ac3,mpegaudio,flac,vp9,dca,mlp,mpeg4video,mpegvideo,h263,vc1
    --enable-decoder=aac,ac3,eac3,flac,alac,mp3,dca,truehd,mlp,pgssub,dvdsub
    --enable-decoder=mpeg4,msmpeg4v1,msmpeg4v2,msmpeg4v3,h263,mpeg1video,mpeg2video,wmv1,wmv2,wmv3,vc1,wmav1,wmav2
    --enable-encoder=ac3,h264_videotoolbox
    --enable-videotoolbox
    --enable-bsf=extract_extradata
)

build_slice() {
    local name="$1" sdk="$2" target="$3"
    local dir="$WORK/$name"
    local sysroot
    sysroot="$(xcrun --sdk "$sdk" --show-sdk-path)"
    local cc
    cc="$(xcrun --sdk "$sdk" --find clang)"
    mkdir -p "$dir/build"
    echo "==> $name ($target)"
    (
        cd "$dir/build"
        "$SRC/configure" --prefix="$dir/install" \
            --enable-cross-compile --target-os=darwin --arch=arm64 \
            --cc="$cc" --sysroot="$sysroot" \
            --extra-cflags="-target $target -Os -fno-common" \
            --extra-ldflags="-target $target" \
            "${CONFIG[@]}" > configure.log
        make -j"$JOBS" > make.log 2>&1
        make install > install.log 2>&1
    )
    # One static library per slice.
    libtool -static -o "$dir/libffmpeg.a" "$dir/install/lib/libavformat.a" \
        "$dir/install/lib/libavcodec.a" "$dir/install/lib/libswresample.a" "$dir/install/lib/libavutil.a"
    # Headers + the bridging header and module map Swift imports as `CFFmpeg`.
    mkdir -p "$dir/headers"
    cp -R "$dir/install/include/." "$dir/headers/"
    cp "$ROOT/scripts/ffmpeg-module/shim.h" "$dir/headers/shim.h"
    cp "$ROOT/scripts/ffmpeg-module/module.modulemap" "$dir/headers/module.modulemap"
}

build_slice ios-arm64 iphoneos arm64-apple-ios17.0
build_slice ios-arm64-simulator iphonesimulator arm64-apple-ios17.0-simulator
build_slice macos-arm64 macosx arm64-apple-macos14.0

rm -rf "$OUT"
xcodebuild -create-xcframework \
    -library "$WORK/ios-arm64/libffmpeg.a" -headers "$WORK/ios-arm64/headers" \
    -library "$WORK/ios-arm64-simulator/libffmpeg.a" -headers "$WORK/ios-arm64-simulator/headers" \
    -library "$WORK/macos-arm64/libffmpeg.a" -headers "$WORK/macos-arm64/headers" \
    -output "$OUT" > /dev/null
du -sh "$OUT"/*/libffmpeg.a
echo "Built $OUT"
