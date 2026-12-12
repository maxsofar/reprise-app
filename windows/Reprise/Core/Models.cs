using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace Reprise.Core;

/// <summary>A file inside a torrent (file_stats). Id is 1-based and is TorrServer's index.</summary>
public sealed record TorrentFile(int Id, string Path, long Length)
{
    public static readonly HashSet<string> VideoExtensions = new()
    {
        "mkv", "mp4", "m4v", "mov", "avi", "ts", "m2ts", "mts", "webm", "wmv", "flv", "mpg", "mpeg", "vob", "ogv", "3gp",
    };

    public string Name => Path[(Path.LastIndexOf('/') + 1)..];
    public string Extension { get { var n = Name; var i = n.LastIndexOf('.'); return i < 0 ? "" : n[(i + 1)..].ToLowerInvariant(); } }
    public bool IsVideo => VideoExtensions.Contains(Extension);

    public static TorrentFile FromJson(JsonObject o) => new(o.Int("id"), o.Str("path") ?? "", o.Long("length"));
}

public sealed record Torrent(string Hash, string Title, TitleInfo Info, long? Timestamp, IReadOnlyList<TorrentFile> Files)
{
    public static Torrent FromJson(JsonObject o)
    {
        var hash = (o.Str("hash") ?? throw new FormatException("no hash")).ToLowerInvariant();
        var title = new[] { o.Str("title"), o.Str("name") }.FirstOrDefault(s => !string.IsNullOrEmpty(s)) ?? hash;
        var files = new List<TorrentFile>();
        if (o["file_stats"] is JsonArray stats && stats.Count > 0)
            files = stats.Objects().Select(TorrentFile.FromJson).ToList();
        else if (o.Str("data") is { } data)
            files = FilesFromStoredData(data);
        return new Torrent(hash, title, TitleInfo.Parse(title, o.Str("poster"), o.Str("data")), o.LongOrNull("timestamp"), files);
    }

    /// <summary>Torrents stored in TorrServer's DB keep their file list in data: {"TorrServer":{"Files":[...]}}.</summary>
    public static List<TorrentFile> FilesFromStoredData(string data)
    {
        try
        {
            var files = JsonNode.Parse(data)?["TorrServer"]?["Files"] as JsonArray;
            return files?.Objects().Select(TorrentFile.FromJson).ToList() ?? new();
        }
        catch { return new(); }
    }

    /// <summary>A series: from TMDB when Lampa added it, otherwise from the release name.</summary>
    public bool IsShow => Info.IsSeries || ShowMark.IsMatch(Title);
    private static readonly Regex ShowMark = new(@"\bseason\b|сезон|\bS\d{2}\b", RegexOptions.IgnoreCase);
}

/// <summary>
/// What the player is playing. Key is the sync identity; the JSON shape matches Swift's Codable enum encoding.
/// </summary>
public abstract record MediaSource
{
    public abstract string Key { get; }
    public abstract JsonObject ToJson();

    public sealed record TorrentItem(string Hash, int FileIndex) : MediaSource
    {
        public override string Key => $"torrent:{Hash.ToLowerInvariant()}:{FileIndex}";
        public override JsonObject ToJson() => new() { ["torrent"] = new JsonObject { ["hash"] = Hash, ["fileIndex"] = FileIndex } };
    }

    public sealed record Url(string Address) : MediaSource
    {
        public override string Key => $"url:{Address}";
        public override JsonObject ToJson() => new() { ["url"] = new JsonObject { ["_0"] = Address } };
    }

    public static MediaSource? FromJson(JsonObject o)
    {
        if (o["torrent"] is JsonObject t) return new TorrentItem(t.Str("hash")!, t.Int("fileIndex"));
        if (o["url"] is JsonObject u) return new Url(u.Str("_0")!);
        return null;
    }
}

public sealed record NextEpisode(int FileIndex, string Title)
{
    public JsonObject ToJson() => new() { ["fileIndex"] = FileIndex, ["title"] = Title };

    public static NextEpisode? FromJson(JsonObject o)
    {
        try { return new NextEpisode(o["fileIndex"]!.GetValue<int>(), o["title"]!.GetValue<string>()); } catch { return null; }
    }

    /// <summary>The episode after file in files, by season and episode, then by path. Only for episodes.</summary>
    public static NextEpisode? After(TorrentFile file, IEnumerable<TorrentFile> files)
    {
        if (Release.EpisodeOf(file.Path) == null) return null;
        var episodes = files.Where(f => f.IsVideo)
            .Select(f => (f, n: Release.EpisodeOf(f.Path)))
            .Where(x => x.n != null)
            .ToList();
        episodes = Natural.Sorted(episodes, x => x.f.Path).OrderBy(x => x.n!.Value).ToList(); // OrderBy is stable
        var i = episodes.FindIndex(x => x.f.Id == file.Id);
        if (i < 0 || i + 1 >= episodes.Count) return null;
        var next = episodes[i + 1].f;
        return new NextEpisode(next.Id, next.Name);
    }
}

public sealed record TrackPick(string? Title, string? Language, bool Off = false)
{
    public JsonObject ToJson()
    {
        var o = new JsonObject();
        if (Title != null) o["title"] = Title;
        if (Language != null) o["language"] = Language;
        o["off"] = Off;
        return o;
    }

    public static TrackPick FromJson(JsonObject o) =>
        Of(o.Str("title"), o.Str("language")) with { Off = o["off"] is JsonValue v && v.TryGetValue<bool>(out var b) && b };

    public static TrackPick Of(string? title, string? language) =>
        new(string.IsNullOrWhiteSpace(title) ? null : title.Trim(), string.IsNullOrEmpty(language) ? null : language.ToLowerInvariant());
}

/// <summary>One saved playback position: the record every device reads and writes.</summary>
public sealed record PlaybackProgress(
    MediaSource Source, string Title, string? CollectionTitle, double Position, double Duration, long UpdatedAt,
    string DeviceID, string DeviceName, bool Deleted = false, NextEpisode? Next = null, TrackPick? Audio = null, TrackPick? Subtitles = null)
{
    public string Key => Source.Key;
    public double Fraction => Duration > 0 ? Math.Clamp(Position / Duration, 0, 1) : 0;
    /// <summary>The last ~5% (credits) counts as finished.</summary>
    public bool IsFinished => Duration > 0 && Fraction >= 0.95;
    /// <summary>Worth offering Resume: past the first 30 s, not finished, not removed.</summary>
    public bool IsResumable => !Deleted && Position >= 30 && !IsFinished;
    /// <summary>A few seconds early so the viewer gets context back.</summary>
    public double ResumePosition => Math.Max(0, Position - 5);

    public JsonObject ToJson()
    {
        var o = new JsonObject
        {
            ["key"] = Key, ["source"] = Source.ToJson(), ["title"] = Title,
        };
        if (CollectionTitle != null) o["collectionTitle"] = CollectionTitle;
        o["position"] = Position; o["duration"] = Duration; o["updatedAt"] = UpdatedAt;
        o["deviceID"] = DeviceID; o["deviceName"] = DeviceName; o["deleted"] = Deleted;
        if (Next != null) o["next"] = Next.ToJson();
        if (Audio != null) o["audio"] = Audio.ToJson();
        if (Subtitles != null) o["subtitles"] = Subtitles.ToJson();
        return o;
    }

    public static PlaybackProgress? FromJson(JsonObject o)
    {
        try
        {
            var source = MediaSource.FromJson(o["source"]!.AsObject());
            if (source == null) return null;
            return new PlaybackProgress(
                source, o["title"]!.GetValue<string>(), o.Str("collectionTitle"),
                o["position"]!.GetValue<double>(), o["duration"]!.GetValue<double>(), (long)o["updatedAt"]!.GetValue<double>(),
                o["deviceID"]!.GetValue<string>(), o["deviceName"]!.GetValue<string>(),
                o["deleted"] is JsonValue d && d.TryGetValue<bool>(out var del) && del,
                o["next"] is JsonObject n ? NextEpisode.FromJson(n) : null,
                o["audio"] is JsonObject a ? TrackPick.FromJson(a) : null,
                o["subtitles"] is JsonObject s ? TrackPick.FromJson(s) : null);
        }
        catch { return null; }
    }

    /// <summary>Conflict rule between devices: the most recent write wins.</summary>
    public static PlaybackProgress? Newest(PlaybackProgress? a, PlaybackProgress? b) =>
        a == null ? b : b == null ? a : a.UpdatedAt >= b.UpdatedAt ? a : b;
}

/// <summary>One card in Continue Watching: resume something, or start the next episode of a show.</summary>
public sealed record UpNextItem(string Group, PlaybackProgress Record, IReadOnlyList<string> Keys, bool IsNextEpisode)
{
    public MediaSource Source =>
        IsNextEpisode && Record.Next is { } n && Record.Source is MediaSource.TorrentItem t ? new MediaSource.TorrentItem(t.Hash, n.FileIndex) : Record.Source;

    public string FileName => IsNextEpisode ? Record.Next?.Title ?? Record.Title : Record.Title;
    public double Fraction => IsNextEpisode ? 0 : Record.Fraction;

    /// <summary>"S1 · E3 · 32 min left", "Up Next · S1 · E4".</summary>
    public string CardLine
    {
        get
        {
            var ep = TitleInfo.EpisodeLabel(FileName);
            if (IsNextEpisode) return string.Join(" · ", new[] { "Up Next", ep }.Where(s => s != null));
            return string.Join(" · ", new[] { ep, Release.TimeLeft(Record.Duration - Record.Position) }.Where(s => s != null));
        }
    }
}

public static class UpNext
{
    /// <summary>Continue Watching, newest first: per show, the episode in progress, or the next after a finished one.</summary>
    public static List<UpNextItem> Items(IEnumerable<PlaybackProgress> records, int limit = 30)
    {
        var groups = records.Where(r => !r.Deleted).OrderByDescending(r => r.UpdatedAt).GroupBy(r => Group(r.Source));
        var items = new List<UpNextItem>();
        foreach (var g in groups)
        {
            var rs = g.ToList();
            var keys = rs.Select(r => r.Key).ToList();
            foreach (var r in rs)
            {
                if (r.IsResumable) { items.Add(new UpNextItem(g.Key, r, keys, false)); break; }
                if (r.IsFinished)
                {
                    if (r.Next != null) items.Add(new UpNextItem(g.Key, r, keys, true));
                    break;
                }
            }
            if (items.Count == limit) break;
        }
        return items;
    }

    public static string Group(MediaSource source) => source is MediaSource.TorrentItem t ? $"torrent:{t.Hash.ToLowerInvariant()}" : source.Key;
}

public static class Format
{
    /// <summary>"1:02:03" or "2:03".</summary>
    public static string Time(double seconds)
    {
        if (!double.IsFinite(seconds) || seconds < 0) return "--:--";
        var s = (long)seconds;
        return s >= 3600 ? $"{s / 3600}:{s / 60 % 60:00}:{s % 60:00}" : $"{s / 60}:{s % 60:00}";
    }
}

internal static class Json
{
    public static string? Str(this JsonNode? o, string name)
    {
        if (o is not JsonObject obj || !obj.TryGetPropertyValue(name, out var v) || v == null) return null;
        return v is JsonValue jv && jv.TryGetValue<string>(out var s) ? s : v.ToString();
    }

    public static int Int(this JsonObject o, string name) => (int)o.Long(name);
    public static long Long(this JsonObject o, string name) => o.LongOrNull(name) ?? 0;

    public static long? LongOrNull(this JsonObject o, string name)
    {
        if (!o.TryGetPropertyValue(name, out var v) || v is not JsonValue jv) return null;
        if (jv.TryGetValue<long>(out var l)) return l;
        if (jv.TryGetValue<double>(out var d)) return (long)d;
        return null;
    }

    public static IEnumerable<JsonObject> Objects(this JsonArray a) => a.OfType<JsonObject>();
}
