// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "Player",
    platforms: [.macOS(.v15), .iOS(.v18)],
    products: [
        .library(name: "PlayerCore", targets: ["PlayerCore"]),
        .library(name: "RemuxEngine", targets: ["RemuxEngine"]),
        .library(name: "PlayerShared", targets: ["PlayerShared"]),
        .executable(name: "PlayerMac", targets: ["PlayerMac"]),
    ],
    targets: [
        // Platform-neutral logic: TorrServer client, media identity, progress sync.
        .target(name: "PlayerCore"),

        // Minimal LGPL FFmpeg (libavformat/libavcodec/libavutil) for iPadOS, its simulator and
        // macOS, built by scripts/build-ffmpeg.sh.
        .binaryTarget(name: "CFFmpeg", path: "Frameworks/CFFmpeg.xcframework"),

        // Repackages MKV (and other containers) into HLS with fragmented MP4 on the fly, so
        // AVPlayer can play it with native HDR10 / Dolby Vision / Atmos. No re-encoding.
        .target(
            name: "RemuxEngine",
            dependencies: ["CFFmpeg"],
            linkerSettings: [
                .linkedLibrary("z"),
                // FFmpeg's H.264 encoder (old video formats are converted for AVPlayer).
                .linkedFramework("VideoToolbox"), .linkedFramework("CoreMedia"),
                .linkedFramework("CoreVideo"), .linkedFramework("CoreFoundation"),
            ]
        ),

        // App state and playback control shared by the Mac and iPad apps.
        .target(name: "PlayerShared", dependencies: ["PlayerCore", "RemuxEngine"]),

        .executableTarget(name: "PlayerMac", dependencies: ["PlayerShared"]),

        .testTarget(name: "PlayerCoreTests", dependencies: ["PlayerCore"]),
        .testTarget(name: "RemuxEngineTests", dependencies: ["RemuxEngine"]),
    ]
)
