# Reprise for Windows

A first, small version: the library from TorrServer, Continue Watching, and progress sync with the other apps
(Google Drive, the sync server, or a WebDAV folder). Video plays in [mpv](https://mpv.io), which has to be installed
on the PC; Reprise finds it in the usual places, or you choose `mpv.exe` in Settings.

The server, sync and library code is compiled straight from `../android/core`, so the apps stay in step.

- Run: `./gradlew run` (also works on a Mac, for development)
- Installer: `./gradlew packageMsi` on Windows, or the **Windows app** workflow on GitHub

The installer isn't signed, so Windows SmartScreen warns about it. Passwords and the Google sign-in are kept
unencrypted in `%APPDATA%\Reprise\settings.json`.

Not here yet: the online catalog, search, the TMDB title pages, and your library folders.
