using System.Diagnostics;

namespace Reprise.Core;

/// <summary>The app's state and actions, the same as the Compose app's Model: library, progress, playing, sync.</summary>
public sealed partial class AppModel
{
    public Settings Settings { get; } = new();
    private readonly ProgressRepository store = new(Path.Combine(Settings.AppDir, "progress"));

    public IReadOnlyList<Torrent> Torrents { get; private set; } = Array.Empty<Torrent>();
    private readonly Dictionary<string, Torrent> details = new();
    public IReadOnlyList<PlaybackProgress> Records { get; private set; } = Array.Empty<PlaybackProgress>();
    public IReadOnlyList<UpNextItem> UpNext { get; private set; } = Array.Empty<UpNextItem>();
    public bool Loading { get; private set; }
    public string? Message { get; set; }
    public string? Playing { get; private set; }
    public SyncState SyncState => store.State;

    /// <summary>Raised (from any thread) whenever something the screens show has changed.</summary>
    public event Action? Changed;
    private void Notify() => Changed?.Invoke();

    private Process? player;

    public TorrServerConfig? Config =>
        TorrServerConfig.NormalizedUrl(Settings["server"]) is { } url ? new TorrServerConfig(url, Settings["username"], Settings["password"]) : null;
    internal TorrServerClient? Client => Config is { } c ? new TorrServerClient(c) : null;

    public AppModel()
    {
        store.StateChanged += Notify;
        Extras.Changed += Notify;
        store.Changed += () => _ = ReloadProgress();
    }

    public async Task Start()
    {
        await ApplySync();
        await Refresh();
    }

    // Library

    public async Task Refresh()
    {
        if (Client is not { } client) return;
        Loading = true;
        Notify();
        try
        {
            Torrents = (await client.List()).OrderByDescending(t => t.Timestamp ?? 0).ToList();
            Message = null;
        }
        catch (Exception e)
        {
            Message = $"Can't reach TorrServer: {(e is TaskCanceledException ? "timed out" : e.Message)}";
        }
        finally
        {
            Loading = false;
        }
        await ReloadProgress();
    }

    /// <summary>Checks the server answers before saving it.</summary>
    public async Task SetServer(string address, string username, string password)
    {
        var url = TorrServerConfig.NormalizedUrl(address) ?? throw new ArgumentException("Enter an address like 192.168.1.10:8090");
        await new TorrServerClient(new TorrServerConfig(url, username, password)).Echo();
        Settings["server"] = address.Trim();
        Settings["username"] = username;
        Settings["password"] = password;
        details.Clear();
        await Refresh();
    }

    public List<TorrentFile> Files(Torrent torrent)
    {
        var files = details.TryGetValue(torrent.Hash, out var d) && d.Files.Count > 0 ? d.Files : torrent.Files;
        return Natural.Sorted(files.Where(f => f.IsVideo), f => f.Path);
    }

    /// <summary>A torrent TorrServer only has stored hasn't listed its files yet: ask for them.</summary>
    public async Task LoadFiles(Torrent torrent)
    {
        if (Files(torrent).Count > 0 || Client is not { } client) return;
        try { details[torrent.Hash] = await client.Activate(torrent.Hash); }
        catch (Exception e) { Message = $"Couldn't read the files: {e.Message}"; }
        Notify();
    }

    // Progress

    private async Task ReloadProgress()
    {
        Records = await store.Recent(2000);
        var known = Torrents.Select(t => t.Hash).ToHashSet();
        // Only torrents: a Mac's or a TV's own files can't be opened from here.
        UpNext = Core.UpNext.Items(Records.Where(r => r.Source is MediaSource.TorrentItem))
            .Where(i => known.Count == 0 || known.Contains(((MediaSource.TorrentItem)i.Source).Hash.ToLowerInvariant())).ToList();
        Notify();
    }

    public PlaybackProgress? Record(MediaSource source) => Records.FirstOrDefault(r => r.Key == source.Key);

    public Torrent? TorrentOf(UpNextItem item) =>
        item.Source is MediaSource.TorrentItem s ? Torrents.FirstOrDefault(t => t.Hash == s.Hash.ToLowerInvariant()) : null;

    public async Task RemoveRecord(string key)
    {
        await store.Remove(key);
        await ReloadProgress();
    }

    public async Task Forget(UpNextItem item)
    {
        foreach (var k in item.Keys) await store.Remove(k);
        await ReloadProgress();
    }

    // Playing

    public void Play(Torrent torrent, TorrentFile file)
    {
        var next = NextEpisode.After(file, Files(torrent));
        _ = Play(new MediaSource.TorrentItem(torrent.Hash, file.Id), file.Name, torrent.Info.Title, next);
    }

    public async Task Play(UpNextItem item)
    {
        if (item.Source is not MediaSource.TorrentItem source) return;
        var torrent = TorrentOf(item);
        if (torrent != null) await LoadFiles(torrent);
        var file = torrent == null ? null : Files(torrent).FirstOrDefault(f => f.Id == source.FileIndex);
        if (torrent != null && file != null) Play(torrent, file);
        else await Play(source, item.FileName, item.Record.CollectionTitle, null);
    }

    private async Task Play(MediaSource.TorrentItem source, string fileName, string? collection, NextEpisode? next)
    {
        if (Client is not { } client) return;
        var mpv = Mpv.Find(Settings["mpv"]);
        if (mpv == null)
        {
            Message = "mpv isn't installed. Install it from mpv.io, or choose mpv.exe in Settings.";
            Notify();
            return;
        }
        if (player is { } old)
        {
            // One video at a time: the earlier mpv is asked to quit (it saves its place) and given time to finish before the next starts.
            StopPlayback();
            for (var i = 0; i < 60 && ReferenceEquals(player, old); i++) await Task.Delay(100);
            if (ReferenceEquals(player, old)) { try { old.Kill(); } catch { } player = null; }
        }
        var before = await store.Progress(source.Key);
        Process process;
        Reprise.Views.PlayerPage? page = null;
        MpvIpc? ipc = null;
        try
        {
            var dot = fileName.LastIndexOf('.');
            var title = dot > 0 ? fileName[..dot] : fileName;
            IntPtr? wid = null;
            string? pipe = null;
            if (Settings["externalPlayer"] != "1")
            {
                page = await App.Main.OpenPlayer(title);
                wid = await page.SurfaceReady;
                pipe = "reprise-" + Environment.ProcessId + "-" + Environment.TickCount64;
            }
            process = await Task.Run(() => Mpv.Start(
                mpv, client.StreamUrl(source.Hash, source.FileIndex, fileName), title,
                before is { IsResumable: true } ? before.ResumePosition : null, client.StreamHeaders,
                Settings["audioLanguage"], Settings["subtitleLanguage"], wid, pipe));
            if (pipe != null && page != null)
            {
                ipc = await MpvIpc.Connect(pipe);
                if (ipc != null) { page.Attach(ipc); _ = page.ApplyNight(); }
            }
        }
        catch (Exception e)
        {
            Message = $"Couldn't start mpv: {e.Message}";
            App.Main.ClosePlayer();
            Notify();
            return;
        }
        player = process;
        playerIpc = ipc;
        stopped = false;
        Playing = fileName;
        Notify();

        Position? saved = null;
        async Task Save()
        {
            if (Mpv.ReadPosition() is not { } now) return;
            if (now == saved || now.Duration <= 0) return;
            // A few seconds of a new video isn't watching it; don't overwrite a real position with that.
            if (now.Seconds < 30 && before is { IsResumable: true } && saved == null) return;
            saved = now;
            await store.Save(new PlaybackProgress(
                source, fileName, collection, now.Seconds, now.Duration, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                Settings.DeviceID, Settings.DeviceName, Next: next ?? before?.Next, Audio: before?.Audio, Subtitles: before?.Subtitles));
            await ReloadProgress();
        }

        saveNow = Save;
        await Task.Run(async () =>
        {
            var ticks = 0;
            while (!process.HasExited)
            {
                await Task.Delay(1000);
                if (++ticks % 10 == 0) await Save();
            }
        });
        await Save();
        var userStopped = stopped;
        if (ReferenceEquals(player, process))
        {
            player = null;
            playerIpc = null;
            Playing = null;
            if (process.ExitCode != 0 && saved == null) Message = $"mpv couldn't play it. Details: {Mpv.LogFile}";
            if (page != null) App.Main.ClosePlayer();
            Notify();
        }
        ipc?.Dispose();

        // The video played to its end: carry on with the next episode, if there is one.
        if (!userStopped && process.ExitCode == 0 && saved is { } end && end.Duration > 0 && end.Seconds >= end.Duration - 30
            && Torrents.FirstOrDefault(t => t.Hash == source.Hash.ToLowerInvariant()) is { } torrent && UpNextFor(torrent) is { IsNextEpisode: true } nextItem)
            await Play(nextItem);
    }

    /// <summary>The viewer left the player: mpv is asked to quit, so it saves the place on its way out.</summary>
    public void StopPlayback()
    {
        stopped = true;
        var ipc = playerIpc;
        var proc = player;
        if (ipc != null) _ = ipc.Command("quit");
        if (proc != null) _ = Task.Run(async () => { await Task.Delay(4000); try { if (!proc.HasExited) proc.Kill(); } catch { } });
    }

    private MpvIpc? playerIpc;
    private bool stopped;
    private Func<Task>? saveNow;


    // Sync

    public string SyncKind => Settings["syncKind"].Length == 0 ? "off" : Settings["syncKind"];

    private ISyncTransport? Transport() => SyncKind switch
    {
        "server" => TorrServerConfig.NormalizedUrl(Settings["syncAddress"], 8095) is { } url
            ? new SyncClient(new SyncServerConfig(url, Settings["syncToken"].Length == 0 ? null : Settings["syncToken"])) : null,
        "folder" => WebDavConfig.NormalizedUrl(Settings["folderUrl"]) is { } folder
            ? new FolderSyncTransport(new WebDavFolder(new WebDavConfig(folder, Settings["folderUser"], Settings["folderPassword"])),
                $"webdav:{folder}", Settings.DeviceID, Settings.DeviceName) : null,
        "drive" => Settings["driveRefresh"].Length == 0 || !Google.Configured ? null
            : new FolderSyncTransport(new GoogleDriveFolder(Google, Settings["driveRefresh"]),
                $"gdrive:{(Settings["driveEmail"].Length == 0 ? "account" : Settings["driveEmail"])}", Settings.DeviceID, Settings.DeviceName),
        _ => null,
    };

    public GoogleSignIn Google { get; } = new(Keys.GoogleClientId, Keys.GoogleClientSecret);

    /// <summary>Waits for the viewer to finish signing in at google.com/device, then turns Drive sync on.</summary>
    public async Task FinishDrive(GoogleSignIn.DeviceCode code, CancellationToken ct = default)
    {
        var account = await Google.Finish(code, ct);
        await new FolderSyncTransport(new GoogleDriveFolder(Google, account.RefreshToken), "", Settings.DeviceID, Settings.DeviceName).Check();
        Settings["driveEmail"] = account.Email ?? "";
        Settings["driveRefresh"] = account.RefreshToken;
        Settings["syncKind"] = "drive";
        await ApplySync();
    }

    /// <summary>Stops Drive sync and signs this PC out at Google too.</summary>
    public async Task SignOutDrive()
    {
        var refresh = Settings["driveRefresh"];
        Settings["driveRefresh"] = ""; Settings["driveEmail"] = "";
        await StopSync();
        await Google.Revoke(refresh);
    }

    private async Task ApplySync()
    {
        await store.Configure(Transport());
        store.StartLive();
        await ReloadProgress();
    }

    public async Task SetSyncServer(string address, string token)
    {
        var url = TorrServerConfig.NormalizedUrl(address, 8095) ?? throw new ArgumentException("Enter an address like 192.168.1.10:8095");
        await new SyncClient(new SyncServerConfig(url, token.Length == 0 ? null : token)).Check();
        Settings["syncAddress"] = address.Trim();
        Settings["syncToken"] = token;
        Settings["syncKind"] = "server";
        await ApplySync();
    }

    public async Task SetSyncFolder(string url, string user, string password)
    {
        var folder = WebDavConfig.NormalizedUrl(url) ?? throw new ArgumentException("Enter the folder's address");
        await new FolderSyncTransport(new WebDavFolder(new WebDavConfig(folder, user.Trim(), password)), "", Settings.DeviceID, Settings.DeviceName).Check();
        Settings["folderUrl"] = url.Trim();
        Settings["folderUser"] = user.Trim();
        Settings["folderPassword"] = password;
        Settings["syncKind"] = "folder";
        await ApplySync();
    }

    public async Task StopSync()
    {
        Settings["syncKind"] = "off";
        await ApplySync();
    }

    /// <summary>The app is being left: mpv goes with it, and a write waiting for its turn goes now.</summary>
    public void Close()
    {
        stopped = true;
        try
        {
            // Quit politely so mpv saves where it was, and give the save a moment; kill it if it hangs.
            if (player is { HasExited: false } proc)
            {
                if (playerIpc != null) _ = playerIpc.Command("quit");
                if (!proc.WaitForExit(2500)) proc.Kill();
                try { Task.Run(() => saveNow?.Invoke()).Wait(3000); } catch { }
            }
        }
        catch { }
        store.StopLive();
    }
}
