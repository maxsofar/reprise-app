<p align="center"><img src="docs/icon.png" width="200" alt="Reprise app icon"></p>

<h1 align="center">Reprise</h1>

A home video player for Mac, iPad, Android phones and tablets, and Google TV, designed after Apple's TV app. It plays
videos from your own devices, drives, network shares and home media server, and keeps your place in every video in step
across your devices.

- A library of posters and artwork (from TMDB), a hero carousel, Continue Watching and Up Next
- Native HDR10, Dolby Vision and Atmos on Apple devices; Media3 on Google TV
- Progress sync through Google Drive, a self-hosted sync server, or a WebDAV folder
- A Files page for videos on the device, USB drives and network shares: Android TV and Android connect to SMB shares
  themselves, and a folder there can be pinned to the top of Files; on the Mac and iPad, connect in Finder or the Files app,
  then add the folder
- First-run tour, empty and loading states, and an Apple TV-style Settings on the TV

The server is one you run yourself: the apps work with [TorrServer](https://github.com/YouROK/TorrServer) or play any HTTP
address, and they find the server and the sync service on your local network by themselves. Reprise comes with no content.

The name is Reprise (bundle and application ids `dev.reprise.*`). Code-level names keep the working name (the `Player…`
Swift targets, the Kotlin package `dev.player.tv`) and so does the legacy `Player Sync` Drive folder: an existing one is still found and used, so synced progress is
unchanged. New setups get a `Reprise Sync` folder.

One repository holds all the apps because they share a sync protocol, record format and design; a change
to one usually touches the others, and one history keeps them in step.

## Screenshots

Every screenshot is taken against a demo library of freely licensed films (Blender Foundation shorts, public-domain classics)
served by `scripts/demo-library.sh`; the artwork and descriptions come from TMDB.

**Mac**

<p>
<img src="docs/screenshots/mac-home.jpg" width="49%" alt="Home on the Mac">
<img src="docs/screenshots/mac-title.jpg" width="49%" alt="Title page on the Mac">
</p>

<img src="docs/screenshots/mac-movies.jpg" width="49%" alt="Movies on the Mac">

**iPad**

<p>
<img src="docs/screenshots/ipad-home.jpg" width="32%" alt="Home on the iPad">
<img src="docs/screenshots/ipad-title.jpg" width="32%" alt="Title page on the iPad">
<img src="docs/screenshots/ipad-movies.jpg" width="32%" alt="Movies on the iPad">
</p>

**Android phone**

<p>
<img src="docs/screenshots/phone-home.jpg" width="24%" alt="Home">
<img src="docs/screenshots/phone-title.jpg" width="24%" alt="Title page">
<img src="docs/screenshots/phone-movies.jpg" width="24%" alt="Movies">
<img src="docs/screenshots/phone-search.jpg" width="24%" alt="Search">
</p>

**Android tablet**

<p>
<img src="docs/screenshots/tablet-home.jpg" width="49%" alt="Home">
<img src="docs/screenshots/tablet-settings.jpg" width="49%" alt="Settings">
</p>

**Google TV**

<img src="docs/screenshots/tv-home.jpg" width="60%" alt="Home on Google TV">

To make your own: run `scripts/demo-library.sh` (needs `ffmpeg`; it builds tiny placeholder clips and serves them like a TorrServer,
with TMDB artwork), then point an app at the address it prints (`10.0.2.2:8090` from the Android emulator).

## Layout

| Path | What it is |
|---|---|
| `Sources/PlayerCore` | Platform-neutral code shared by the Mac and iPad apps: TorrServer client, models, progress records and store, LAN discovery |
| `Sources/RemuxEngine` | Repackages MKV into HLS with fragmented MP4 (fMP4) on the fly, for AVPlayer: native HDR10, Dolby Vision and Atmos, no re-encoding |
| `Sources/PlayerShared` | App state and player logic shared by the Mac and iPad apps |
| `Sources/PlayerMac` | SwiftUI macOS app: library, settings, player windows (AVPlayer) |
| `windows/` | Native Windows app (C#, WinUI 3): library, title pages, playback inside the app with mpv, progress sync; see [windows/README.md](windows/README.md) |
| `iPad/` | iPadOS app (Xcode project using this package) |
| `android/` | Android app for Google TV, phones and tablets (Kotlin, Compose, Media3); see [android/README.md](android/README.md) |
| `Frameworks/CFFmpeg.xcframework` | Minimal LGPL FFmpeg for macOS and iPadOS, built by `scripts/build-ffmpeg.sh` (not in git) |
| `Tests/PlayerCoreTests` | Unit tests for the client, address parsing and progress rules |
| `sync-server/` | Self-hosted progress sync service (one Python file, SQLite), plus Docker and systemd setup |
| `site/` | The home page, privacy policy and the TMDB proxy (`api/tmdb.js`), deployed on Vercel |
| `scripts/build-app.sh` | Builds `build/Reprise.app` (Info.plist allows plain-HTTP LAN servers) |
| `scripts/mock_torrserver.py` | Fake TorrServer serving local files, for testing without a real server |

## Build

FFmpeg is built once from source; the compiled framework is not checked in:

```bash
mkdir -p vendor/download && curl -L -o vendor/download/ffmpeg-9.0.1.tar.xz https://ffmpeg.org/releases/ffmpeg-9.0.1.tar.xz
```

```bash
scripts/build-ffmpeg.sh
```

Mac app:

```bash
./scripts/build-app.sh && open build/Reprise.app
```

iPad app: open `iPad/PlayerPad.xcodeproj` in Xcode and run on an iPad.

Open **Settings** (⌘,), enter the TorrServer address (e.g. `192.168.1.10`, which means port 8090), and click Connect.
**File → Open Stream URL…** (⌘U) plays any HTTP URL.

Tests: `swift test`.
End-to-end check on a real file or stream (Dolby Vision expected):

```bash
PLAYER_DV_SAMPLE="http://<server>:8090/stream/x.mkv?link=<hash>&index=1&play" swift test --filter dolbyVision
```

Fake server with generated test media:

```bash
python3 scripts/mock_torrserver.py --media scripts/testmedia --port 8091 --delay 1.5
```

## Configuration

Nothing secret is in git. Optional keys go in `android/local.properties` (out of git), which the Android build,
`scripts/build-app.sh` and `scripts/secrets.sh` (for the iPad's `Secrets.xcconfig`) all read:

| Key | What it's for |
|---|---|
| `google.clientId`, `google.clientSecret` | An OAuth client of type "TVs and Limited Input devices" with the `drive.file` scope, for Google Drive sync. Without it, Drive isn't offered |
| `tmdb.token` | A TMDB read token. Without one, the apps ask TMDB through the proxy in `site/` instead, so a released build needs none |

The TMDB proxy is `site/api/tmdb.js`: deploy `site/` to Vercel and set the `TMDB_TOKEN` environment variable.
It allows only a few read-only paths and caches answers for a day. Change the address in the TMDB clients
(`android/.../data/Tmdb.kt`, `Sources/PlayerCore/FileArt.swift`) if you host your own.

`scripts/build-app.sh` signs the Mac app with your Apple Development certificate (or `$SIGN_IDENTITY`), so the
Keychain keeps trusting it between builds; with no certificate it signs ad hoc and the Keychain asks again each build.

## Releasing

One release holds every platform. Pushing a version tag runs `.github/workflows/release.yml`, which publishes the
signed Android APK and the Windows installers together:

```bash
git tag v0.7 && git push origin v0.7
```

Then add the Mac app from your Mac (below). The iPad app isn't distributed; build it from Xcode.

The signing key is a keystore kept out of git (locally `~/.reprise/release.jks`, described by the untracked
`android/keystore.properties`). Back it up: an app signed with a different key can't update an installed one.
The workflow reads it from two repository secrets, `ANDROID_KEYSTORE_BASE64` (`base64 -i release.jks`) and
`ANDROID_KEYSTORE_PASSWORD`; `GOOGLE_CLIENT_ID` and `GOOGLE_CLIENT_SECRET` are optional and switch Drive sync on.
To build one by hand: `./gradlew :app:assembleRelease -PversionName=0.2 -PversionCode=2` in `android/`.


## Releasing the Mac app

The Mac app isn't built on GitHub (it needs FFmpeg, which is built locally, and your Developer ID). After the Release
workflow has made the release for a tag, run on your Mac:

```bash
scripts/release-mac.sh v0.3
```

It builds `Reprise.app`, signs it with your "Developer ID Application" certificate (hardened runtime), notarizes it with
Apple, staples the ticket and attaches `Reprise-<version>-mac.zip` and its checksum to the same release. One-time setup is
described at the top of the script: the certificate in your Keychain, and `xcrun notarytool store-credentials reprise-notary`.

## How it works

- **Library:** `POST /torrents {"action":"list"}`. Opening a torrent calls `get` to fetch its file list.
- **Playback:** `GET /stream/<file name>?link=<hash>&index=<n>&play`, played by AVPlayer. Basic auth is sent as a header.
  While the stream warms up, the window shows TorrServer's peers and buffer status.
- **Progress:** the key is `torrent:<infohash>:<file index>`, which doesn't depend on the server address, so it matches on every device.
  Progress is saved every 10 s, on pause and on close. When two devices disagree, the most recent write wins.
  A video counts as resumable after 30 s and finished at 95%, and resuming starts 5 s early.
- **Storage:** `~/Library/Application Support/Player/progress.json` is the local cache, so the app works offline.
- **Sync:** `SyncingProgressStore` sends saves to the [sync service](sync-server/README.md) and queues them while offline.
  It keeps a long-poll open, so a save on one device shows up on the others within about a second.
  Removing an item from Continue Watching syncs too, as a deletion marker. Before resuming a video, the player fetches the
  latest position, waiting at most 2.5 s. It also syncs again whenever the app comes to the foreground.

## Remux engine (MKV → HLS)

AVPlayer can't open MKV files, but it can decode the HEVC/Dolby Vision video and AC-3/E-AC-3/Atmos audio inside them.
For any file that isn't MP4 or MOV, the player:

1. Opens the stream with libavformat. Matroska's Cues index gives every keyframe position, and segments of about 4 s are planned on those boundaries.
2. Serves an HLS VOD playlist from `127.0.0.1`. There is one video playlist plus one audio rendition per supported track, named from the
   MKV track titles, so AVPlayer's audio menu lists every dub. Each text subtitle track (SRT, ASS/SSA, WebVTT, mov_text) also becomes a
   WebVTT rendition. Forced tracks are flagged `FORCED=YES`, so AVPlayer shows them automatically.
3. Builds each segment on request by seeking to its keyframe and copying packets, then prefetches the next segment.
   - **Init segment** (`moov`): written by FFmpeg's MP4 muxer, which produces `hvc1` + `hvcC` + `dvvC` for Dolby Vision and `ec-3` + `dec3` for Atmos.
   - **Fragments** (`moof`/`mdat`): written by `FragmentedMP4.swift`. Decode times are rebuilt from presentation times, since Matroska
     stores only presentation times, and audio is snapped to its frame grid so segments join without gaps.

DTS and TrueHD audio, which Apple can't decode, are converted to AC-3 on the fly (5.1 at 640 kb/s, 48 kHz;
7.1 is downmixed). `AudioTranscoder` keeps decoder state across consecutive segments so playback is gapless,
and starts over after a seek. The audio menu shows the original format, e.g. "English (DTS-HD MA → Dolby Digital 5.1)".
Test file: generate `scripts/testmedia/dts-truehd.mkv` with

```bash
ffmpeg -f lavfi -i testsrc2=size=1280x720:rate=24 -f lavfi -i sine=frequency=440:sample_rate=48000 -t 30 -filter_complex "[1:a]asplit=2[s1][s2];[s1]pan=5.1|FL=c0|FR=c0|FC=c0|LFE=c0|BL=c0|BR=c0[a];[s2]pan=5.1|FL=c0|FR=c0|FC=c0|LFE=c0|BL=c0|BR=c0[b]" -map 0:v -map "[a]" -map "[b]" -c:v libx264 -g 48 -pix_fmt yuv420p -c:a:0 dca -c:a:1 truehd -strict -2 scripts/testmedia/dts-truehd.mkv
```

How Dolby Vision is handled:
- **Profile 8.x:** played as `hvc1` with `SUPPLEMENTAL-CODECS="dvh1.08.LL/db1p"`. Dolby Vision displays get Dolby Vision; other displays get HDR10.
- **Profile 5:** played as `dvh1`.
- **Profile 7** (UHD Blu-ray): Apple can't decode it, so the HDR10 base layer is played instead.

## Not done yet

- **Bitmap subtitles** (PGS from Blu-ray, VobSub) are listed as unsupported. They would need OCR, or drawing them as images.
- **ASS styling** beyond italic, bold and underline (positions, colours, karaoke) is dropped, and the text shows as plain subtitles.
- **A subtitle cue that starts before a seek point** isn't shown until the next cue starts.
- **Files without a keyframe index** (some MKVs, AVI, MPEG-TS) can't be segmented yet.
- **Starting at the resume point:** resuming currently loads segment 0 first and then seeks. `EXT-X-START` would avoid that.

## License

Reprise is source-available under the [PolyForm Noncommercial License 1.0.0](LICENSE.md): you can read, build, use
and modify it for personal and other noncommercial purposes. Selling it or using it commercially is not allowed
without the author's permission.

- Notices for what the released apps include: [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
- **FFmpeg** (built by `scripts/build-ffmpeg.sh`, not in this repo) is LGPL. If you distribute a build that includes it,
  credit FFmpeg and make its source available, as the LGPL requires.
- **TMDB:** artwork and descriptions come from [TMDB](https://www.themoviedb.org); this product uses the TMDB API
  but is not endorsed or certified by TMDB. TMDB's API terms limit commercial use.
