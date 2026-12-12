using System.Text;
using System.Text.Json.Nodes;
using System.Xml.Linq;

namespace Reprise.Core;

/// <summary>A folder of small text files somewhere online: what folder sync needs.</summary>
public interface ISyncFolder
{
    public sealed record Entry(string Name, string Tag);
    Task<List<Entry>> List();
    Task<string?> Get(string name);
    Task Put(string name, string text);
}

public sealed record WebDavConfig(string FolderUrl, string User, string Password)
{
    /// <summary>The folder's address as typed, made whole: https:// when no scheme, a closing "/". Null when it isn't an address.</summary>
    public static string? NormalizedUrl(string input)
    {
        var t = input.Trim();
        if (t.Length == 0) return null;
        var withScheme = t.Contains("://") ? t : "https://" + t;
        if (!Uri.TryCreate(withScheme, UriKind.Absolute, out var u) || u.Scheme is not ("http" or "https") || string.IsNullOrEmpty(u.Host)) return null;
        var s = u.GetLeftPart(UriPartial.Path);
        return s.EndsWith('/') ? s : s + "/";
    }
}

public sealed class WebDavFolder(WebDavConfig config) : ISyncFolder
{
    private Dictionary<string, string> Auth =>
        config.User.Length == 0 && config.Password.Length == 0 ? new()
        : new() { ["Authorization"] = "Basic " + Convert.ToBase64String(Encoding.UTF8.GetBytes($"{config.User}:{config.Password}")) };

    private const string PropfindBody = """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:getetag/><d:getlastmodified/><d:getcontentlength/><d:resourcetype/></d:prop></d:propfind>""";

    private sealed record Reply(int Code, string Body);

    private async Task<Reply> Call(string url, string method, string? body = null, Dictionary<string, string>? extra = null)
    {
        using var req = new HttpRequestMessage(new HttpMethod(method), url);
        foreach (var (k, v) in Auth) req.Headers.TryAddWithoutValidation(k, v);
        if (extra != null) foreach (var (k, v) in extra) if (k != "Content-Type") req.Headers.TryAddWithoutValidation(k, v);
        if (body != null) req.Content = new StringContent(body, Encoding.UTF8, extra?.GetValueOrDefault("Content-Type")?.Split(';')[0] ?? "application/json");
        using var cts = new CancellationTokenSource(30_000);
        using var res = await Net.Client.SendAsync(req, cts.Token);
        return new Reply((int)res.StatusCode, await res.Content.ReadAsStringAsync(cts.Token));
    }

    public async Task<List<ISyncFolder.Entry>> List()
    {
        var r = await Call(config.FolderUrl, "PROPFIND", PropfindBody, new() { ["Depth"] = "1", ["Content-Type"] = "application/xml; charset=utf-8" });
        if (r.Code == 404) { await Create(); return new(); }
        Check(r, "read the folder");
        return ParseListing(r.Body, config.FolderUrl);
    }

    public async Task<string?> Get(string name)
    {
        var r = await Call(config.FolderUrl + Uri.EscapeDataString(name), "GET");
        if (r.Code == 404) return null;
        Check(r, $"read {name}");
        return r.Body;
    }

    public async Task Put(string name, string text)
    {
        var url = config.FolderUrl + Uri.EscapeDataString(name);
        var r = await Call(url, "PUT", text);
        if (r.Code is 404 or 409)
        {
            // The folder was removed meanwhile (or never made): make it, and try once more.
            await Create();
            r = await Call(url, "PUT", text);
        }
        Check(r, $"save {name}");
    }

    private async Task Create()
    {
        var r = await Call(config.FolderUrl, "MKCOL");
        if (r.Code == 405) return; // it's there already
        if (r.Code == 409) throw new SyncException("The folder's parent folder doesn't exist on the server.");
        Check(r, "create the folder");
    }

    private static void Check(Reply r, string doing)
    {
        if (r.Code is >= 200 and <= 299) return;
        throw new SyncException(r.Code switch
        {
            401 => "The folder's server rejected the user name or password.",
            403 => $"The folder's server doesn't allow this account to {doing}.",
            _ => $"Couldn't {doing}: the server returned HTTP {r.Code}.",
        });
    }

    /// <summary>A PROPFIND answer's files: names decoded, the folder itself and folders in it left out.</summary>
    public static List<ISyncFolder.Entry> ParseListing(string xml, string folderUrl)
    {
        XNamespace d = "DAV:";
        var doc = XDocument.Parse(xml);
        var folderPath = new Uri(folderUrl).AbsolutePath.TrimEnd('/');
        var list = new List<ISyncFolder.Entry>();
        foreach (var response in doc.Descendants(d + "response"))
        {
            var href = response.Descendants(d + "href").FirstOrDefault()?.Value.Trim();
            if (string.IsNullOrEmpty(href)) continue;
            var path = Uri.TryCreate(href, UriKind.Absolute, out var abs) ? abs.AbsolutePath : href;
            if (path.TrimEnd('/') == Uri.UnescapeDataString(folderPath) || path.TrimEnd('/') == folderPath || path.EndsWith('/')) continue;
            if (response.Descendants(d + "collection").Any()) continue;
            var name = Uri.UnescapeDataString(path[(path.LastIndexOf('/') + 1)..].Replace("+", "%2B"));
            var tag = response.Descendants(d + "getetag").FirstOrDefault()?.Value.Trim();
            if (string.IsNullOrEmpty(tag))
                tag = string.Join("/", new[] { response.Descendants(d + "getlastmodified").FirstOrDefault()?.Value.Trim(), response.Descendants(d + "getcontentlength").FirstOrDefault()?.Value.Trim() }.Where(s => !string.IsNullOrEmpty(s)));
            list.Add(new ISyncFolder.Entry(name, tag));
        }
        return list;
    }
}

/// <summary>
/// Sync through a folder. Each device writes one file of its own, progress-&lt;device&gt;.json, with every record it
/// has saved, so two devices never write the same file; each reads the others' files when they change and keeps the
/// newest copy of every record. Nothing waits for changes: they're looked for every minute while the app is open.
/// </summary>
public sealed class FolderSyncTransport(ISyncFolder folder, string id, string deviceID, string deviceName) : ISyncTransport
{
    public const string Prefix = "progress-";
    private readonly string ownName = $"{Prefix}{deviceID}.json";
    private Dictionary<string, JsonObject>? own;
    private readonly Dictionary<string, string> seen = new();

    public string Id => id;
    public bool Waits => false;

    public async Task Check() => await folder.List();

    public async Task<bool> Push(List<JsonObject> records)
    {
        if (own == null)
        {
            var text = await folder.Get(ownName);
            own = (text != null ? RecordsOf(text) : null)?.GroupBy(o => o.Str("key")!).ToDictionary(g => g.Key, g => g.Last()) ?? new();
        }
        foreach (var r in records)
        {
            var key = r.Str("key");
            if (!string.IsNullOrEmpty(key) && Newer(r, own.GetValueOrDefault(key))) own[key] = JsonNode.Parse(r.ToJsonString())!.AsObject();
        }
        var file = new JsonObject
        {
            ["version"] = 1, ["deviceID"] = deviceID, ["deviceName"] = deviceName,
            ["records"] = new JsonArray(own.Values.Select(o => (JsonNode?)JsonNode.Parse(o.ToJsonString())).ToArray()),
        };
        await folder.Put(ownName, file.ToJsonString());
        return true;
    }

    public async Task<(int, List<JsonObject>)> Pull(int since, int wait, CancellationToken ct)
    {
        var output = new List<JsonObject>();
        foreach (var entry in await folder.List())
        {
            if (!entry.Name.StartsWith(Prefix) || !entry.Name.EndsWith(".json")) continue;
            if ((seen.TryGetValue(entry.Name, out var tag) && tag == entry.Tag) || (entry.Name == ownName && own != null)) continue;
            var text = await folder.Get(entry.Name);
            if (text == null) continue;
            var records = RecordsOf(text);
            if (records == null) continue; // half-written or from a newer app: skipped until it changes
            if (entry.Name == ownName && own == null)
                own = records.GroupBy(o => o.Str("key")!).ToDictionary(g => g.Key, g => JsonNode.Parse(g.Last().ToJsonString())!.AsObject());
            output.AddRange(records);
            seen[entry.Name] = entry.Tag;
        }
        return (0, output);
    }

    private static List<JsonObject>? RecordsOf(string text)
    {
        try { return JsonNode.Parse(text)!["records"]!.AsArray().Objects().Where(o => !string.IsNullOrEmpty(o.Str("key"))).ToList(); } catch { return null; }
    }

    private static bool Newer(JsonObject a, JsonObject? b) => b == null || Stamp(a) >= Stamp(b);
    private static double Stamp(JsonObject o) => o["updatedAt"] is JsonValue v && v.TryGetValue<double>(out var d) ? d : 0;
}
