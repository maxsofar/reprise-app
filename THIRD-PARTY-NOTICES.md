# Third-party notices

## FFmpeg (Mac and iPad apps)

The Mac and iPad apps include libraries from [FFmpeg](https://ffmpeg.org) 9.0.1, licensed under the
[GNU Lesser General Public License, version 2.1 or later](https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html).
No GPL or non-free parts are included.

- Source: <https://ffmpeg.org/releases/ffmpeg-9.0.1.tar.xz>, unmodified
- Build options: [`scripts/build-ffmpeg.sh`](https://github.com/maxsofar/reprise-app/blob/main/scripts/build-ffmpeg.sh)

You can rebuild the apps with your own build of FFmpeg: run that script, then `scripts/build-app.sh`.

## Manrope (Android app)

The Manrope font is licensed under the SIL Open Font License 1.1, see `assets/fonts/Manrope-OFL.txt`.

## mpv (Windows installer)

The native Windows app's installer bundles **mpv**, built for Windows (https://github.com/shinchiro/mpv-winbuild-cmake), and drives it as a separate program.
mpv is free software under the GNU GPL v2 or later (https://mpv.io); its source is at https://github.com/mpv-player/mpv. The bundled build includes FFmpeg and other libraries under their own licences.
