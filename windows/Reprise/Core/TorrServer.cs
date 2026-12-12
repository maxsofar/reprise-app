using System.Net;
using System.Text;
using System.Text.Json.Nodes;

namespace Reprise.Core;

public sealed class HttpFailure(int code, string body) : IOException($"HTTP {code}{(body.Length == 0 ? "" : ": " + body)}")
{
    public int Code { get; } = code;
    public string Body { get; } = body;
}

public sealed class SyncException(string message) : IOException(message);
public sealed class TorrServerException(string message) : IOException(message);

internal static class Net
{
    public static readonly HttpClient Client = new(new SocketsHttpHandler { ConnectTimeout = TimeSpan.FromSeconds(10), AutomaticDecompression = DecompressionMethods.All })
    {
        Timeout = Timeout.InfiniteTimeSpan,
    };

    /// <summary>Returns the body for 2xx, throws <see cref="HttpFailure"/> otherwise.</summary>
    public static async Task<string> Send(string url, string method = "GET", string? body = null, IDictionary<string, string>? headers = null,
        int timeoutMs = 15_000, CancellationToken ct = default)
    {
        using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        cts.CancelAfter(timeoutMs);
        using var req = new HttpRequestMessage(new HttpMethod(method), url);
        if (headers != null) foreach (var (k, v) in headers) req.Headers.TryAddWithoutValidation(k, v);
        if (body != null) req.Content = new StringContent(body, Encoding.UTF8, "application/json");
        using var res = await Client.SendAsync(req, cts.Token);
        var text = await res.Content.ReadAsStringAsync(cts.Token);
        if (!res.IsSuccessStatusCode) throw new HttpFailure((int)res.StatusCode, text.Length > 300 ? text[..300] : text);
        return text;
    }
}

public sealed record TorrServerConfig(string BaseUrl, string? Username = null, string? Password = null)
{
    /// <summary>For TorrServer running with basic auth (--httpauth).</summary>
    public string? AuthorizationHeader =>
        string.IsNullOrEmpty(Username) ? null : "Basic " + Convert.ToBase64String(Encoding.UTF8.GetBytes($"{Username}:{Password ?? ""}"));

    /// <summary>Accepts "192.168.1.10", "192.168.1.10:8090", "http://nas.local:8090", etc.</summary>
    public static string? NormalizedUrl(string input, int defaultPort = 8090)
    {
        var text = input.Trim();
        if (text.Length == 0) return null;
        var afterScheme = text.Contains("://") ? text[(text.IndexOf("://", StringComparison.Ordinal) + 3)..] : text;
        var hadPort = afterScheme.Split('/')[0].Contains(':');
        if (!text.Contains("://")) text = "http://" + text;
        if (!Uri.TryCreate(text, UriKind.Absolute, out var uri) || string.IsNullOrEmpty(uri.Host)) return null;
        var port = uri.Port != -1 && !uri.IsDefaultPort ? uri.Port
            : uri.Scheme == "http" && !hadPort ? defaultPort
            : -1;
        var path = uri.AbsolutePath.TrimEnd('/');
        var host = uri.HostNameType == UriHostNameType.IPv6 ? $"[{uri.Host.Trim('[', ']')}]" : uri.Host;
        return $"{uri.Scheme}://{host}{(port != -1 ? ":" + port : "")}{path}";
    }
}

/// <summary>Thin client for the TorrServer (MatriX) HTTP API. Torrenting happens on the server.</summary>
public sealed class TorrServerClient(TorrServerConfig config)
{
    public TorrServerConfig Config { get; } = config;

    private Dictionary<string, string> Headers => Config.AuthorizationHeader is { } h ? new() { ["Authorization"] = h } : new();

    /// <summary>Headers the player must send with stream requests.</summary>
    public IReadOnlyDictionary<string, string> StreamHeaders => Headers;

    public async Task<string> Echo() => (await Send($"{Config.BaseUrl}/echo")).Trim();

    public async Task<List<Torrent>> List()
    {
        var text = (await Torrents(new JsonObject { ["action"] = "list" })).Trim();
        if (text.Length == 0 || text == "null") return new();
        return JsonNode.Parse(text)!.AsArray().Objects().Select(Torrent.FromJson).ToList();
    }

    /// <summary>GET /stream?link=hash&amp;stat loads the torrent on the server and returns file_stats.</summary>
    public async Task<Torrent> Activate(string hash) =>
        Torrent.FromJson(JsonNode.Parse(await Send($"{Config.BaseUrl}/stream?link={hash}&stat", timeoutMs: 90_000))!.AsObject());

    /// <summary>Playable URL; the file name goes in the path so players can tell the container.</summary>
    public string StreamUrl(string hash, int fileIndex, string fileName) =>
        $"{Config.BaseUrl}/stream/{Uri.EscapeDataString(fileName)}?link={hash}&index={fileIndex}&play";

    private Task<string> Torrents(JsonObject body) => Send($"{Config.BaseUrl}/torrents", "POST", body.ToJsonString(), 60_000);

    private async Task<string> Send(string url, string method = "GET", string? body = null, int timeoutMs = 15_000)
    {
        try { return await Net.Send(url, method, body, Headers, timeoutMs); }
        catch (HttpFailure e)
        {
            throw new TorrServerException(e.Code == 401 ? "TorrServer rejected the credentials (HTTP 401)."
                : $"TorrServer returned HTTP {e.Code}{(e.Body.Length == 0 ? "" : ": " + e.Body)}");
        }
    }
}

public static class TorrServerClientExtensions
{
    /// <summary>Removes a torrent (and its cached data) from the server; watch progress is kept.</summary>
    public static async Task Remove(this TorrServerClient c, string hash)
    {
        try
        {
            var h = c.StreamHeaders.ToDictionary(k => k.Key, k => k.Value);
            await Net.Send($"{c.Config.BaseUrl}/torrents", "POST", new JsonObject { ["action"] = "rem", ["hash"] = hash }.ToJsonString(), h, 60_000);
        }
        catch (HttpFailure e) { throw new TorrServerException($"TorrServer returned HTTP {e.Code}"); }
    }
}
