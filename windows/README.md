# Reprise for Windows (native)

A WinUI 3 (Windows App SDK, C#) app: Mica backdrop, title bar built into the window, dark theme. It does what the
Compose app in `../desktop` does, with a native look: the TorrServer library, Continue Watching, title pages,
and playback in mpv, with progress saved and synced in the same format as the other apps (see `Reprise/Core`, a port of
`android/core/.../data`). It keeps its data in `%APPDATA%\RepriseNative`.

Build and run (.NET 8 SDK; the Windows App SDK comes from NuGet and is bundled, nothing else to install):

    cd windows/Reprise
    dotnet run -p:Platform=x64

CI: `.github/workflows/windows-native.yml` publishes a self-contained zip.
