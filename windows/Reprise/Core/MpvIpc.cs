using System.Collections.Concurrent;
using System.IO.Pipes;
using System.Text;
using System.Text.Json.Nodes;

namespace Reprise.Core;

/// <summary>Talks to a running mpv over its JSON IPC pipe: ask for tracks, change audio or subtitles, quit, and hear its script messages.</summary>
public sealed class MpvIpc : IDisposable
{
    private readonly NamedPipeClientStream pipe;
    private readonly SemaphoreSlim writeLock = new(1, 1);
    private readonly ConcurrentDictionary<int, TaskCompletionSource<JsonNode?>> waiting = new();
    private int nextId;

    /// <summary>A key or button bound to <c>script-message name</c> in mpv's input config.</summary>
    public event Action<string>? Message;

    private MpvIpc(NamedPipeClientStream pipe) => this.pipe = pipe;

    public static async Task<MpvIpc?> Connect(string name, int timeoutMs = 8000)
    {
        var pipe = new NamedPipeClientStream(".", name, PipeDirection.InOut, PipeOptions.Asynchronous);
        try { await pipe.ConnectAsync(timeoutMs); }
        catch { pipe.Dispose(); return null; }
        var ipc = new MpvIpc(pipe);
        _ = Task.Run(ipc.Read);
        return ipc;
    }

    private async Task Read()
    {
        try
        {
            using var reader = new StreamReader(pipe, Encoding.UTF8);
            string? line;
            while ((line = await reader.ReadLineAsync()) != null)
            {
                JsonNode? node;
                try { node = JsonNode.Parse(line); } catch { continue; }
                if (node is not JsonObject o) continue;
                if (o["request_id"]?.GetValue<int>() is { } id && waiting.TryRemove(id, out var tcs)) tcs.TrySetResult(o["error"]?.GetValue<string>() == "success" ? o["data"]?.DeepClone() : null);
                else if (o["event"]?.GetValue<string>() == "client-message" && o["args"] is JsonArray a && a.Count > 0) Message?.Invoke(a[0]!.GetValue<string>());
            }
        }
        catch { }
        finally { foreach (var w in waiting.Values) w.TrySetResult(null); }
    }

    public async Task<JsonNode?> Command(params object[] args)
    {
        var id = Interlocked.Increment(ref nextId);
        var tcs = new TaskCompletionSource<JsonNode?>(TaskCreationOptions.RunContinuationsAsynchronously);
        waiting[id] = tcs;
        var cmd = new JsonObject { ["command"] = new JsonArray(args.Select(a => JsonValue.Create(a)).ToArray<JsonNode?>()), ["request_id"] = id };
        await writeLock.WaitAsync();
        try
        {
            var bytes = Encoding.UTF8.GetBytes(cmd.ToJsonString() + "\n");
            await pipe.WriteAsync(bytes);
            await pipe.FlushAsync();
        }
        catch { waiting.TryRemove(id, out _); return null; }
        finally { writeLock.Release(); }
        using var cts = new CancellationTokenSource(4000);
        cts.Token.Register(() => tcs.TrySetResult(null));
        return await tcs.Task;
    }

    public sealed record Track(int Id, string Type, string Label, bool Selected);

    /// <summary>Audio or subtitle ("audio" / "sub") tracks, labelled the way a viewer would: language, title, codec.</summary>
    public async Task<List<Track>> Tracks(string type)
    {
        var list = new List<Track>();
        if (await Command("get_property", "track-list") is not JsonArray all) return list;
        foreach (var t in all.OfType<JsonObject>().Where(t => t["type"]?.GetValue<string>() == type))
        {
            var parts = new[] { t["lang"]?.GetValue<string>()?.ToUpperInvariant(), t["title"]?.GetValue<string>(), t["codec"]?.GetValue<string>(),
                t["audio-channels"]?.ToString() is { Length: > 0 } ch && type == "audio" ? ch + " ch" : null }.Where(s => !string.IsNullOrWhiteSpace(s));
            var id = t["id"]!.GetValue<int>();
            list.Add(new Track(id, type, parts.Any() ? string.Join(" · ", parts) : $"Track {id}", t["selected"]?.GetValue<bool>() == true));
        }
        return list;
    }

    public void Dispose() { try { pipe.Dispose(); } catch { } }
}
