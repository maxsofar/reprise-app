using System.Text.Json.Nodes;

namespace Reprise.Core;

public sealed record SyncServerConfig(string BaseUrl, string? Token = null);

/// <summary>
/// Where records are synced: the sync server or a WebDAV folder. Records are JSON objects with at least
/// "key" and "updatedAt"; for both, the newest copy of a key wins.
/// </summary>
public interface ISyncTransport
{
    string Id { get; }
    /// <summary>Whether Pull can wait for changes (a long poll); otherwise changes are looked for now and then.</summary>
    bool Waits { get; }
    Task Check();
    /// <summary>Sends records; false when the other side had newer copies of some (worth pulling).</summary>
    Task<bool> Push(List<JsonObject> records);
    Task<(int Seq, List<JsonObject> Records)> Pull(int since, int wait, CancellationToken ct);
}

/// <summary>Client for sync-server/player_sync.py.</summary>
public sealed class SyncClient(SyncServerConfig config) : ISyncTransport
{
    private Dictionary<string, string> Headers =>
        string.IsNullOrEmpty(config.Token) ? new() : new() { ["Authorization"] = "Bearer " + config.Token };

    public string Id => config.BaseUrl;
    public bool Waits => true;

    /// <summary>A server with sync turned off (only the online catalog) isn't one to sync with.</summary>
    public async Task Check()
    {
        var health = JsonNode.Parse(await Send($"{config.BaseUrl}/v1/health", timeoutMs: 10_000))!;
        if (health["sync"] is JsonValue v && v.TryGetValue<bool>(out var on) && !on)
            throw new SyncException("That server runs the online catalog only, not sync.");
    }

    public async Task<bool> Push(List<JsonObject> records)
    {
        var body = new JsonObject { ["records"] = new JsonArray(records.Select(r => (JsonNode?)JsonNode.Parse(r.ToJsonString())).ToArray()) };
        var reply = JsonNode.Parse(await Send($"{config.BaseUrl}/v1/progress", "PUT", body.ToJsonString(), 20_000))!;
        // The server keeps only what's newer than its own copy.
        return reply["accepted"]!.AsArray().Count >= records.Count;
    }

    public async Task<(int, List<JsonObject>)> Pull(int since, int wait, CancellationToken ct)
    {
        var reply = JsonNode.Parse(await Send($"{config.BaseUrl}/v1/progress?since={since}&wait={wait}", timeoutMs: (wait + 15) * 1000, ct: ct))!;
        return (reply["seq"]!.GetValue<int>(), reply["records"]!.AsArray().Objects().ToList());
    }

    private async Task<string> Send(string url, string method = "GET", string? body = null, int timeoutMs = 15_000, CancellationToken ct = default)
    {
        try { return await Net.Send(url, method, body, Headers, timeoutMs, ct); }
        catch (HttpFailure e)
        {
            throw new SyncException(e.Code == 401 ? "The sync server rejected the access token." : $"The sync server returned HTTP {e.Code}.");
        }
    }
}

public abstract record SyncState
{
    public sealed record Off : SyncState;
    public sealed record Syncing : SyncState;
    public sealed record Synced(long At) : SyncState;
    public sealed record Failed(string Message) : SyncState;

    public string Description => this switch
    {
        Off => "Sync off: progress stays on this device",
        Syncing => "Syncing…",
        Synced s => $"Synced {DateTimeOffset.FromUnixTimeMilliseconds(s.At).LocalDateTime:t}",
        Failed f => $"Offline: {f.Message}",
        _ => "",
    };
}

/// <summary>
/// Progress store that works offline and syncs with the sync server or a WebDAV folder, same rules as the other apps:
/// reads come from the local cache, writes land locally first and are queued until the other side has them, and other
/// devices' changes come in by a long poll (the server) or a look every minute (a folder).
/// </summary>
public sealed class ProgressRepository
{
    private const long FolderPushGapMs = 30_000;
    private const int FolderLookEveryMs = 60_000;

    private readonly string recordsFile, extrasFile, stateFile;
    private readonly SemaphoreSlim mutex = new(1, 1);
    private readonly Dictionary<string, PlaybackProgress> records = new();
    private readonly Dictionary<string, JsonObject> extras = new();
    private string? server;
    private int seq;
    private readonly HashSet<string> pending = new();
    private ISyncTransport? transport;
    private CancellationTokenSource? live;
    private CancellationTokenSource? laterPush;
    private long lastPush;

    public SyncState State { get; private set; } = new SyncState.Off();
    public event Action? StateChanged;
    /// <summary>Raised whenever records arrive from another device.</summary>
    public event Action? Changed;

    public ProgressRepository(string dir)
    {
        Directory.CreateDirectory(dir);
        recordsFile = Path.Combine(dir, "progress.json");
        extrasFile = Path.Combine(dir, "extras.json");
        stateFile = Path.Combine(dir, "sync-state.json");
        try
        {
            foreach (var o in JsonNode.Parse(File.ReadAllText(recordsFile))!.AsArray().Objects())
                if (PlaybackProgress.FromJson(o) is { } r) records[r.Key] = PlaybackProgress.Newest(records.GetValueOrDefault(r.Key), r)!;
        }
        catch { }
        var hadExtras = File.Exists(extrasFile);
        try { foreach (var o in JsonNode.Parse(File.ReadAllText(extrasFile))!.AsArray().Objects()) MergeExtra(o); } catch { }
        try
        {
            var s = JsonNode.Parse(File.ReadAllText(stateFile))!;
            server = s["server"] is JsonValue sv && sv.TryGetValue<string>(out var str) ? str : null;
            seq = s["seq"]?.GetValue<int>() ?? 0;
            if (s["pending"] is JsonArray p) foreach (var k in p) pending.Add(k!.GetValue<string>());
        }
        catch { }
        // Before extras were kept they were dropped: read everything from the start once, to fetch them.
        if (!hadExtras)
        {
            seq = 0;
            WriteAtomically(extrasFile, "[]");
        }
    }

    // Reads

    public async Task<PlaybackProgress?> Progress(string key)
    {
        await mutex.WaitAsync();
        try { return records.TryGetValue(key, out var r) && !r.Deleted ? r : null; } finally { mutex.Release(); }
    }

    public async Task<List<PlaybackProgress>> Recent(int limit)
    {
        await mutex.WaitAsync();
        try { return records.Values.Where(r => !r.Deleted).OrderByDescending(r => r.UpdatedAt).Take(limit).ToList(); } finally { mutex.Release(); }
    }

    // Writes

    public async Task Save(PlaybackProgress progress)
    {
        await Locked(() =>
        {
            records[progress.Key] = PlaybackProgress.Newest(records.GetValueOrDefault(progress.Key), progress)!;
            PersistRecords();
            Enqueue(progress.Key);
            return true;
        });
        await PushSoon();
    }

    public async Task Remove(string key)
    {
        var removed = await Locked(() =>
        {
            if (!records.TryGetValue(key, out var r) || r.Deleted) return false;
            records[key] = r with { Deleted = true, UpdatedAt = Now() };
            PersistRecords();
            Enqueue(key);
            return true;
        });
        if (removed) await PushSoon();
    }

    // Sync

    /// <summary>Switches servers or folders, or turns sync off with null. A new one starts from scratch.</summary>
    public async Task Configure(ISyncTransport? next)
    {
        StopLive();
        laterPush?.Cancel();
        await Locked(() =>
        {
            transport = next;
            var id = next?.Id;
            if (id != server)
            {
                server = id;
                seq = 0;
                pending.Clear();
                if (id != null) { foreach (var k in records.Keys) pending.Add(k); foreach (var k in extras.Keys) pending.Add(k); }
                PersistState();
            }
            return true;
        });
        SetState(next == null ? new SyncState.Off() : new SyncState.Syncing());
    }

    public async Task<SyncState> SyncNow()
    {
        if (transport == null) return new SyncState.Off();
        laterPush?.Cancel();
        await PushPending();
        await Pull(0, CancellationToken.None);
        return State;
    }

    /// <summary>Keeps looking for other devices' changes until StopLive or Configure.</summary>
    public void StartLive()
    {
        var t = transport;
        if (t == null || live is { IsCancellationRequested: false }) return;
        var cts = live = new CancellationTokenSource();
        _ = Task.Run(async () =>
        {
            var backoff = 2;
            while (!cts.IsCancellationRequested)
            {
                try
                {
                    if (await Pull(t.Waits ? 25 : 0, cts.Token))
                    {
                        backoff = 2;
                        await PushPending();
                        if (!t.Waits) await Task.Delay(FolderLookEveryMs, cts.Token);
                    }
                    else
                    {
                        await Task.Delay(backoff * 1000, cts.Token);
                        backoff = Math.Min(backoff * 2, 60);
                    }
                }
                catch (OperationCanceledException) { }
            }
        });
    }

    /// <summary>Stops looking for changes; a write still waiting for its turn goes now (the app is being left).</summary>
    public void StopLive()
    {
        live?.Cancel();
        live = null;
        if (laterPush is { IsCancellationRequested: false })
        {
            laterPush.Cancel();
            _ = Task.Run(PushPending);
        }
    }

    private void Enqueue(string key)
    {
        if (transport == null && server == null) return;
        pending.Add(key);
        PersistState();
    }

    private async Task PushSoon()
    {
        var t = transport;
        if (t == null) return;
        if (t.Waits) { await PushPending(); return; }
        if (laterPush is { IsCancellationRequested: false }) return;
        var wait = lastPush + FolderPushGapMs - Now();
        if (wait <= 0) { await PushPending(); return; }
        var cts = laterPush = new CancellationTokenSource();
        _ = Task.Run(async () =>
        {
            try { await Task.Delay((int)wait, cts.Token); await PushPending(); } catch (OperationCanceledException) { }
        });
    }

    private async Task PushPending()
    {
        var t = transport;
        if (t == null) return;
        List<JsonObject> batch;
        await mutex.WaitAsync();
        try { batch = pending.Select(k => records.TryGetValue(k, out var r) ? r.ToJson() : extras.GetValueOrDefault(k)).Where(o => o != null).Select(o => o!).ToList(); }
        finally { mutex.Release(); }
        if (batch.Count == 0) return;
        lastPush = Now();
        try
        {
            var allTaken = await t.Push(batch);
            await mutex.WaitAsync();
            try
            {
                // Records re-saved while the push was in flight stay queued.
                foreach (var o in batch)
                {
                    var key = o.Str("key")!;
                    if (Stamp(CurrentJson(key)) == Stamp(o)) pending.Remove(key);
                }
                PersistState();
            }
            finally { mutex.Release(); }
            if (!allTaken) await Pull(0, CancellationToken.None);
            else SetState(new SyncState.Synced(Now()));
        }
        catch (OperationCanceledException) { throw; }
        catch (Exception e) { SetState(new SyncState.Failed(e.Message)); }
    }

    private async Task<bool> Pull(int wait, CancellationToken ct)
    {
        var t = transport;
        if (t == null) return false;
        int since;
        await mutex.WaitAsync();
        try { since = seq; } finally { mutex.Release(); }
        try
        {
            var (newSeq, incoming) = await t.Pull(since, wait, ct);
            var changed = false;
            await mutex.WaitAsync();
            try
            {
                if (t.Id != server) return false; // switched meanwhile
                var extrasChanged = false;
                foreach (var o in incoming)
                {
                    var r = PlaybackProgress.FromJson(o);
                    if (r == null)
                    {
                        // Not a playback position: kept as it is (the library's online titles, say).
                        if (!string.IsNullOrEmpty(o.Str("key")) && o.ContainsKey("updatedAt") && MergeExtra(o)) extrasChanged = true;
                        continue;
                    }
                    var had = records.GetValueOrDefault(r.Key);
                    var winner = PlaybackProgress.Newest(had, r)!;
                    if (!Equals(winner, had)) { records[r.Key] = winner; changed = true; }
                }
                if (changed) PersistRecords();
                if (extrasChanged) PersistExtras();
                changed |= extrasChanged;
                seq = Math.Max(seq, newSeq);
                PersistState();
            }
            finally { mutex.Release(); }
            SetState(new SyncState.Synced(Now()));
            if (changed) Changed?.Invoke();
            return true;
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
        catch (Exception e)
        {
            SetState(new SyncState.Failed(e.Message));
            return false;
        }
    }

    private bool MergeExtra(JsonObject record)
    {
        var key = record.Str("key");
        if (string.IsNullOrEmpty(key)) return false;
        var had = extras.GetValueOrDefault(key);
        if (had != null && Stamp(had) > Stamp(record)) return false;
        if (had != null && had.ToJsonString() == record.ToJsonString()) return false;
        extras[key] = record;
        return true;
    }

    private JsonObject? CurrentJson(string key) => records.TryGetValue(key, out var r) ? r.ToJson() : extras.GetValueOrDefault(key);

    private static double Stamp(JsonObject? o) => o == null ? -1 : o["updatedAt"] is JsonValue v && v.TryGetValue<double>(out var d) ? d : 0;

    private void PersistRecords() => WriteAtomically(recordsFile, new JsonArray(records.Values.Select(r => (JsonNode?)r.ToJson()).ToArray()).ToJsonString());

    private void PersistExtras() => WriteAtomically(extrasFile, new JsonArray(extras.Values.Select(o => (JsonNode?)JsonNode.Parse(o.ToJsonString())).ToArray()).ToJsonString());

    private void PersistState() => WriteAtomically(stateFile, new JsonObject
    {
        ["server"] = server, ["seq"] = seq, ["pending"] = new JsonArray(pending.Select(k => (JsonNode?)k).ToArray()),
    }.ToJsonString());

    private async Task<T> Locked<T>(Func<T> block)
    {
        await mutex.WaitAsync();
        try { return block(); } finally { mutex.Release(); }
    }

    private void SetState(SyncState s)
    {
        State = s;
        StateChanged?.Invoke();
    }

    private static long Now() => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();

    /// <summary>Written to a temp file, then moved over the old one (a replace-safe move; File.Move won't overwrite).</summary>
    public static void WriteAtomically(string file, string text)
    {
        var tmp = file + ".tmp";
        File.WriteAllText(tmp, text);
        File.Move(tmp, file, overwrite: true);
    }
}
