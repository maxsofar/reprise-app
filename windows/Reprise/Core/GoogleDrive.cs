using System.Text;
using System.Text.Json.Nodes;

namespace Reprise.Core;

/// <summary>
/// Signing in to Google with a short code: the app shows it, and the viewer enters it at google.com/device on any device.
/// Asks only for files the app makes itself (drive.file) and the account's email, to show who is signed in.
/// The client id and secret ("TVs and Limited Input devices" client) come from the build, never from git.
/// </summary>
public sealed class GoogleSignIn(string clientId, string clientSecret)
{
    public sealed record DeviceCode(string Code, string UserCode, string Url, long ExpiresAtMs, int IntervalS);
    public sealed record Account(string RefreshToken, string? Email);

    public bool Configured => clientId.Length > 0;

    public const string SignedOut = "Google sign-in has ended. Sign in again in Settings.";
    public const string NoDrive = "Google Drive access wasn't allowed. Sign in again, and tick the box for Google Drive files on Google's page.";
    private const string DriveScope = "https://www.googleapis.com/auth/drive.file";
    private const string Scopes = "openid email " + DriveScope;

    public async Task<DeviceCode> Start()
    {
        var (code, json) = await Post("https://oauth2.googleapis.com/device/code", ("client_id", clientId), ("scope", Scopes));
        if (json == null) throw new SyncException($"Google didn't answer the sign-in request (HTTP {code}).");
        if (code is < 200 or > 299) throw new SyncException("Google refused the sign-in: " + ErrorOf(json));
        return new DeviceCode(
            json["device_code"]!.GetValue<string>(), json["user_code"]!.GetValue<string>(),
            Str(json, "verification_url") ?? Str(json, "verification_uri") ?? "https://www.google.com/device",
            DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + (json["expires_in"]?.GetValue<long>() ?? 1800) * 1000,
            json["interval"]?.GetValue<int>() ?? 5);
    }

    /// <summary>Waits until the viewer has signed in elsewhere. Throws when they decline or the code runs out.</summary>
    public async Task<Account> Finish(DeviceCode code, CancellationToken ct = default)
    {
        var interval = Math.Max(1, code.IntervalS);
        while (DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() < code.ExpiresAtMs)
        {
            await Task.Delay(interval * 1000, ct);
            var (_, json) = await Post("https://oauth2.googleapis.com/token", ("client_id", clientId), ("client_secret", clientSecret),
                ("device_code", code.Code), ("grant_type", "urn:ietf:params:oauth:grant-type:device_code"));
            if (json == null) continue;
            switch (Str(json, "error") ?? "")
            {
                case "":
                    if (!GrantsDrive(Str(json, "scope") ?? ""))
                    {
                        try { await Revoke(Str(json, "refresh_token") ?? Str(json, "access_token") ?? ""); } catch { }
                        throw new SyncException(NoDrive);
                    }
                    var refresh = Str(json, "refresh_token");
                    if (string.IsNullOrEmpty(refresh)) throw new SyncException("Google gave no lasting sign-in. Try again.");
                    return new Account(refresh, EmailIn(Str(json, "id_token") ?? ""));
                case "authorization_pending": break;
                case "slow_down": interval += 5; break;
                case "access_denied": throw new SyncException("Sign-in was declined.");
                case "expired_token": goto expired;
                default: throw new SyncException("Google refused the sign-in: " + ErrorOf(json));
            }
        }
        expired:
        throw new SyncException("The code ran out before sign-in finished. Try again.");
    }

    public async Task<(string Token, long Seconds)> AccessToken(string refreshToken)
    {
        var (code, json) = await Post("https://oauth2.googleapis.com/token", ("client_id", clientId), ("client_secret", clientSecret),
            ("refresh_token", refreshToken), ("grant_type", "refresh_token"));
        if (json == null) throw new SyncException($"Google didn't answer (HTTP {code}).");
        if (Str(json, "error") == "invalid_grant") throw new SyncException(SignedOut);
        if (code is < 200 or > 299) throw new SyncException("Google refused: " + ErrorOf(json));
        return (json["access_token"]!.GetValue<string>(), json["expires_in"]?.GetValue<long>() ?? 3600);
    }

    public async Task Revoke(string token)
    {
        if (token.Length == 0) return;
        try { await Post("https://oauth2.googleapis.com/revoke", ("token", token)); } catch { }
    }

    internal static bool GrantsDrive(string scope) => string.IsNullOrWhiteSpace(scope) || scope.Split(' ').Contains(DriveScope);

    private static string? Str(JsonObject o, string key) => o[key] is JsonValue v && v.TryGetValue<string>(out var s) ? s : null;

    private static async Task<(int Code, JsonObject? Json)> Post(string url, params (string, string)[] fields)
    {
        using var req = new HttpRequestMessage(HttpMethod.Post, url) { Content = new FormUrlEncodedContent(fields.Select(f => new KeyValuePair<string, string>(f.Item1, f.Item2))) };
        using var cts = new CancellationTokenSource(30_000);
        using var res = await Net.Client.SendAsync(req, cts.Token);
        var text = await res.Content.ReadAsStringAsync(cts.Token);
        JsonObject? json = null;
        try { json = JsonNode.Parse(text) as JsonObject; } catch { }
        return ((int)res.StatusCode, json);
    }

    internal static string ErrorOf(JsonObject json)
    {
        var e = json["error"];
        if (e is JsonObject eo && eo["message"] is JsonValue m && m.TryGetValue<string>(out var msg)) return msg;
        return Str(json, "error_description") ?? (e is JsonValue v && v.TryGetValue<string>(out var s) ? s : e?.ToString() ?? "unknown error");
    }

    /// <summary>The email in an ID token's payload. It came straight from Google over HTTPS, so its signature isn't checked.</summary>
    internal static string? EmailIn(string idToken)
    {
        try
        {
            var p = idToken.Split('.')[1].Replace('-', '+').Replace('_', '/');
            p = p.PadRight(p.Length + (4 - p.Length % 4) % 4, '=');
            var email = (JsonNode.Parse(Encoding.UTF8.GetString(Convert.FromBase64String(p))) as JsonObject)?["email"]?.GetValue<string>();
            return string.IsNullOrEmpty(email) ? null : email;
        }
        catch { return null; }
    }
}

/// <summary>A "Reprise Sync" folder (or an older install's "Player Sync") in the viewer's Drive, made by the app: the same small files as in a WebDAV folder.</summary>
public sealed class GoogleDriveFolder(GoogleSignIn signIn, string refreshToken) : ISyncFolder
{
    private const string FilesUrl = "https://www.googleapis.com/drive/v3/files";
    private const string UploadUrl = "https://www.googleapis.com/upload/drive/v3/files";
    private const string FolderName = "Reprise Sync", LegacyFolderName = "Player Sync", FolderType = "application/vnd.google-apps.folder";
    private const string FolderQuery = $"(name = '{FolderName}' or name = '{LegacyFolderName}') and mimeType = '{FolderType}' and trashed = false";
    private const string ListParams = "&pageSize=1000&orderBy=modifiedTime%20desc&fields=files(id%2Cname%2Cmd5Checksum%2CmodifiedTime%2Csize)";

    private readonly SemaphoreSlim gate = new(1, 1);
    private string? token, folderId;
    private long expiresAtMs;
    private readonly Dictionary<string, string> ids = new();

    internal sealed record DriveFile(string Id, string Name, string Tag);
    private sealed record Reply(int Code, string Body);

    private static string Q(string q) => Uri.EscapeDataString(q);

    private async Task<string> Folder()
    {
        if (folderId != null) return folderId;
        var r = await Send($"{FilesUrl}?q={Q(FolderQuery)}&orderBy=createdTime&pageSize=10&fields=files(id%2Cname)", "GET");
        Check(r, "find the Drive folder");
        if (ParseList(r.Body).FirstOrDefault() is { } found) return folderId = found.Id;
        var meta = new JsonObject { ["name"] = FolderName, ["mimeType"] = FolderType };
        var made = await Send($"{FilesUrl}?fields=id", "POST", Encoding.UTF8.GetBytes(meta.ToJsonString()), "application/json; charset=utf-8");
        Check(made, "make the Drive folder");
        return folderId = JsonNode.Parse(made.Body)!["id"]!.GetValue<string>();
    }

    public async Task<List<ISyncFolder.Entry>> List()
    {
        var parent = await Folder();
        var r = await Send($"{FilesUrl}?q={Q($"'{parent}' in parents and trashed = false")}{ListParams}", "GET");
        if (r.Code == 404) { folderId = null; ids.Clear(); return new(); }
        Check(r, "read the Drive folder");
        var files = ParseList(r.Body);
        ids.Clear();
        foreach (var f in files) ids[f.Name] = f.Id;
        return files.Select(f => new ISyncFolder.Entry(f.Name, f.Tag)).ToList();
    }

    public async Task<string?> Get(string name)
    {
        if (!ids.TryGetValue(name, out var id)) { await List(); if (!ids.TryGetValue(name, out id)) return null; }
        var r = await Send($"{FilesUrl}/{id}?alt=media", "GET");
        if (r.Code == 404) { ids.Remove(name); return null; }
        Check(r, "read " + name);
        return r.Body;
    }

    public async Task Put(string name, string text)
    {
        if (!ids.TryGetValue(name, out var id)) { await List(); ids.TryGetValue(name, out id); }
        if (id != null)
        {
            var u = await Send($"{UploadUrl}/{id}?uploadType=media", "PATCH", Encoding.UTF8.GetBytes(text), "application/json; charset=utf-8");
            if (u.Code != 404) { Check(u, "save " + name); return; }
            ids.Remove(name);
        }
        var (body, type) = Multipart(name, text, await Folder());
        var r = await Send($"{UploadUrl}?uploadType=multipart&fields=id", "POST", body, type);
        Check(r, "save " + name);
        try { ids[name] = JsonNode.Parse(r.Body)!["id"]!.GetValue<string>(); } catch { }
    }

    private async Task<string> AccessToken(bool renew)
    {
        await gate.WaitAsync();
        try
        {
            var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            if (token != null && !renew && now < expiresAtMs) return token;
            var (fresh, lasts) = await signIn.AccessToken(refreshToken);
            token = fresh;
            expiresAtMs = now + Math.Max(lasts - 60, 30) * 1000;
            return fresh;
        }
        finally { gate.Release(); }
    }

    private async Task<Reply> Send(string url, string method, byte[]? body = null, string? type = null)
    {
        for (var renew = false; ; renew = true)
        {
            using var req = new HttpRequestMessage(new HttpMethod(method), url);
            req.Headers.TryAddWithoutValidation("Authorization", "Bearer " + await AccessToken(renew));
            if (body != null) { req.Content = new ByteArrayContent(body); req.Content.Headers.TryAddWithoutValidation("Content-Type", type); }
            using var cts = new CancellationTokenSource(30_000);
            using var res = await Net.Client.SendAsync(req, cts.Token);
            var reply = new Reply((int)res.StatusCode, await res.Content.ReadAsStringAsync(cts.Token));
            if (reply.Code != 401 || renew) return reply;
        }
    }

    private static void Check(Reply r, string doing)
    {
        if (r.Code is >= 200 and <= 299) return;
        string? why = null;
        try { why = GoogleSignIn.ErrorOf((JsonObject)JsonNode.Parse(r.Body)!); } catch { }
        throw new SyncException(r.Code switch
        {
            401 => GoogleSignIn.SignedOut,
            403 when why?.Contains("insufficient authentication scopes", StringComparison.OrdinalIgnoreCase) == true => GoogleSignIn.NoDrive,
            403 => $"Google Drive won't let this app {doing}" + (why != null ? ": " + why : "."),
            _ => $"Couldn't {doing}: Google Drive returned HTTP {r.Code}" + (why != null ? $" ({why})" : "") + ".",
        });
    }

    internal static List<DriveFile> ParseList(string json)
    {
        var seen = new HashSet<string>();
        var list = new List<DriveFile>();
        foreach (var f in (JsonNode.Parse(json) as JsonObject)?["files"] as JsonArray ?? new JsonArray())
        {
            var o = f as JsonObject; var name = o?["name"]?.GetValue<string>();
            if (o == null || string.IsNullOrEmpty(name) || !seen.Add(name)) continue;
            var md5 = o["md5Checksum"]?.GetValue<string>();
            list.Add(new DriveFile(o["id"]!.GetValue<string>(), name, !string.IsNullOrEmpty(md5) ? md5 : $"{o["modifiedTime"]?.GetValue<string>()}/{o["size"]?.GetValue<string>()}"));
        }
        return list;
    }

    internal static (byte[] Body, string Type) Multipart(string name, string text, string parent)
    {
        var boundary = "player-" + Guid.NewGuid();
        var meta = new JsonObject { ["name"] = name, ["parents"] = new JsonArray(parent) }.ToJsonString();
        var body = $"--{boundary}\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n{meta}\r\n--{boundary}\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n{text}\r\n--{boundary}--\r\n";
        return (Encoding.UTF8.GetBytes(body), $"multipart/related; boundary={boundary}");
    }
}
