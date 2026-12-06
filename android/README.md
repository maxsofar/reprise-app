# Player for Google TV / Android TV

The TV counterpart of the Mac and iPad apps: browse TorrServer, play with Media3 (ExoPlayer), and
share watch progress through the same `sync-server` as the Apple apps.

Unlike the Apple apps there's no remux step: ExoPlayer reads MKV directly and hands HDR10, HLG
and Dolby Vision video and Dolby/DTS audio to the TV's own decoders (or passes audio through to a
receiver).

## Build and install

Open this `android` folder in Android Studio, or from a terminal:

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

To install on a real Google TV: turn on Developer options and USB/network debugging on the TV,
then `adb connect <tv-ip>:5555` before `adb install`.

## Use

1. A first-run tour finds TorrServer on the network, connects, and offers Google sign-in for sync.
   (Settings → About → Welcome Tour replays it.) To type an address yourself, choose Enter Manually.
2. Settings has the library server, sync (Google Drive, a sync server or a WebDAV folder), the online
   catalog (Lampac), languages and audio. Highlight a field and press OK to type.

In the player: OK shows the controls (CC for subtitles, the gear for audio tracks and speed), Back
hides them and then leaves. After resuming, ▲ starts over. On the home screen, long-press a
Continue Watching card to offer removing it.

## Tests

```bash
./gradlew :app:testDebugUnitTest
```

These check the progress records stay compatible with the Mac and iPad apps' JSON.
