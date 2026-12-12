using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace Reprise.Core;

/// <summary>
/// What a torrent is, for display: clean title, year, artwork and description. From the TMDB record Lampa
/// stores in TorrServer's data field, else a title cleaned up from the torrent name and its poster field.
/// </summary>
public sealed record TitleInfo(
    string Title, string? OriginalTitle = null, int? Year = null, string? Overview = null, double? Rating = null,
    string? PosterUrl = null, string? BackdropUrl = null, bool IsSeries = false, int? Seasons = null, int? TmdbId = null)
{
    public string? CardBackdropUrl => BackdropUrl?.Replace("/w1280/", "/w780/");
    public string? HeroBackdropUrl => BackdropUrl?.Replace("/w1280/", "/original/");

    private static readonly Regex TitleYear = new(@"(?<!\d)(19\d{2}|20\d{2})(?!\d)", RegexOptions.Compiled);
    private static readonly Regex Bracketed = new(@"\s*[(\[][^)\]]*[)\]]", RegexOptions.Compiled);
    private static readonly Regex[] EpisodePatterns =
    {
        new(@"[Ss](\d{1,2})[ ._-]?[Ee](\d{1,3})", RegexOptions.Compiled),
        new(@"(?<!\d)(\d{1,2})x(\d{2,3})(?!\d)", RegexOptions.Compiled),
    };

    public static TitleInfo Parse(string torrentTitle, string? poster, string? data)
    {
        if (data != null && LampaMovie(data) is { } movie && FromTmdb(movie, poster) is { } info) return info;
        var (title, year) = CleanTorrentTitle(torrentTitle);
        return new TitleInfo(title, Year: year, PosterUrl: ImageUrl(poster));
    }

    private static JsonObject? LampaMovie(string data)
    {
        try { return JsonNode.Parse(data)?["movie"] as JsonObject; } catch { return null; }
    }

    private static string? Text(JsonObject m, string key)
    {
        var s = m.Str(key)?.Trim();
        return string.IsNullOrEmpty(s) || s == "null" ? null : s;
    }

    private static TitleInfo? FromTmdb(JsonObject m, string? poster)
    {
        var isSeries = m.ContainsKey("first_air_date") || m.ContainsKey("number_of_seasons");
        var title = isSeries ? Text(m, "name") ?? Text(m, "title") : Text(m, "title") ?? Text(m, "name");
        if (title == null) return null;
        var original = isSeries ? Text(m, "original_name") ?? Text(m, "original_title") : Text(m, "original_title") ?? Text(m, "original_name");
        var date = Text(m, isSeries ? "first_air_date" : "release_date") ?? Text(m, "release_date") ?? Text(m, "first_air_date");
        double rating = 0;
        if (m["vote_average"] is JsonValue rv && rv.TryGetValue<double>(out var r)) rating = r;
        return new TitleInfo(
            title,
            original != null && !original.Equals(title, StringComparison.OrdinalIgnoreCase) ? original : null,
            date is { Length: >= 4 } && int.TryParse(date[..4], out var y) ? y : null,
            Text(m, "overview"),
            rating > 0 ? rating : null,
            TmdbImage(Text(m, "poster_path"), "w342") ?? ImageUrl(poster),
            TmdbImage(Text(m, "backdrop_path"), "w1280"),
            isSeries,
            m.ContainsKey("number_of_seasons") ? m.Int("number_of_seasons") : null,
            m.Int("id") is var tid && tid > 0 && (Text(m, "source") ?? "tmdb") == "tmdb" ? tid : null);
    }

    private static string? TmdbImage(string? path, string size) =>
        path != null && path.StartsWith('/') ? $"https://image.tmdb.org/t/p/{size}{path}" : null;

    /// <summary>TorrServer's poster field, made loadable: Lampa writes "http://image.tmdb.org/...//x.jpg".</summary>
    public static string? ImageUrl(string? raw)
    {
        var s = raw?.Trim();
        if (string.IsNullOrEmpty(s)) return null;
        if (s.StartsWith("http://image.tmdb.org")) s = "https" + s["http".Length..];
        var i = s.IndexOf("://", StringComparison.Ordinal);
        if (i >= 0) s = s[..(i + 3)] + s[(i + 3)..].Replace("//", "/");
        return s;
    }

    /// <summary>"[LAMPA] Белый лотос (1 сезон) / The White Lotus / 2021" → ("Белый лотос", 2021).</summary>
    public static (string Title, int? Year) CleanTorrentTitle(string raw)
    {
        var s = raw;
        while (s.StartsWith('[') && s.Contains(']')) s = s[(s.IndexOf(']') + 1)..].Trim();
        int? year = TitleYear.Match(s) is { Success: true } m ? int.Parse(m.Value) : null;
        var i = s.IndexOf(" / ", StringComparison.Ordinal);
        var title = i >= 0 ? s[..i] : s;
        title = Bracketed.Replace(title, "").Trim();
        return (title.Length == 0 ? raw : title, year);
    }

    /// <summary>"The.White.Lotus.S01E02..." → "S1 · E2".</summary>
    public static string? EpisodeLabel(string fileName)
    {
        foreach (var p in EpisodePatterns)
        {
            var m = p.Match(fileName);
            if (m.Success) return $"S{int.Parse(m.Groups[1].Value)} · E{int.Parse(m.Groups[2].Value)}";
        }
        return null;
    }
}
