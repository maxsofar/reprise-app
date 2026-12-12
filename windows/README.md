# Reprise for Windows (native)

A native Windows app, written in **C# (.NET 8) with WinUI 3** (Windows App SDK, XAML). It looks and behaves like a Windows 11 app:
Mica backdrop, title bar built into the window, a left navigation rail, search in the title bar, dark theme.

What it does, in the same shape as the other Reprise apps:

- the TorrServer library: a Home page with a hero carousel and shelves (Continue Watching, Recently Added, Shows, Movies), Shows / Movies / Search pages
- title pages with the season picker and episode cards (stills, plot, progress, watched marks), cast, related titles and info; artwork from TMDB through the project's proxy
- playback inside the app with [mpv](https://mpv.io): audio and subtitle menus, Night mode, skip 10 s, full screen, and an always-on-top mini player; the next episode follows
- progress saved and synced in the same format as the other apps (`Reprise/Core` is a port of `android/core/.../data`): sync server, WebDAV folder or Google Drive
- Settings: server (with "Find on my network"), player, audio and subtitle language lists, sync

Data lives in `%APPDATA%\RepriseNative`.

## Install

Download `Reprise-Setup-x64.exe` (or `-arm64`) from the latest [release](../../releases) and run it. It installs for the current user (no admin rights),
adds a Start-menu entry and an uninstaller, and upgrades in place. mpv is bundled, so nothing else has to be installed.

The installer is not code-signed yet, so Windows SmartScreen may show an "unknown publisher" warning.

## Build and run

You need the .NET 8 SDK; the Windows App SDK comes from NuGet and is bundled.

    cd windows/Reprise
    dotnet run -p:Platform=x64

A plain `dotnet run` has no mpv: put `mpv.exe` next to the app (or in an `mpv` folder there), or choose it in Settings.

### Google Drive sync

Needs a Google "TVs and Limited Input devices" OAuth client. Put `google.clientId` and `google.clientSecret` in `android/local.properties`
(git ignores it) or set `GOOGLE_CLIENT_ID` and `GOOGLE_CLIENT_SECRET` before building. Without them the Drive option says it isn't available in this build.

### Installer

    dotnet publish Reprise.csproj -c Release -r win-x64 -p:Platform=x64 -o ../publish-x64
    iscc /DAppVersion=1.0.1 /DArch=x64 /DMpvDir=C:\path\to\mpv installer.iss

(run from `windows/`; needs [Inno Setup](https://jrsoftware.org/isinfo.php)) builds `output/Reprise-Setup-x64.exe`.

### CI

`.github/workflows/windows-native.yml` builds both installers (x64 and arm64) on every change to `windows/` and for pull requests;
it downloads a public Windows build of mpv to bundle and uses the `GOOGLE_CLIENT_ID` / `GOOGLE_CLIENT_SECRET` repository secrets when they exist.
The installers are the run's artifacts.
