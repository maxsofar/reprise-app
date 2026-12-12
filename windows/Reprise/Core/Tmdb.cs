using System.Globalization;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace Reprise.Core;

public sealed record CastMember(string Name, string? Character, string? PhotoUrl);
public sealed record TmdbLogo(string Url, double AspectRatio);
public sealed record TmdbTitle(int Id, string Title, bool IsSeries, int? Year, string? BackdropUrl, string? PosterUrl);
public sealed record TmdbEpisode(int Number, string? Name, string? Overview, string? StillUrl, string? AirDate, int? Runtime);

/// <summary>What Lampa doesn't keep of a title's TMDB entry: its age rating, genres, cast, logo and related titles.</summary>
public sealed record TmdbExtras(
    string? AgeRating, List<string> Genres, List<CastMember> Cast, TmdbLogo? Logo, List<TmdbTitle> Related,
    List<string> Studios, List<string> Creators, List<string> SpokenLanguages, int? Runtime, string? Status);

/// <summary>Asks TMDB about a title through the project's proxy (adds the key, so users need none), same as the other apps.</summary>
public sealed class TmdbClient(string language)
{
    public const string Proxy = "https://player-site-delta.vercel.app/api/tmdb";
    private static readonly Dictionary<string, string> Headers = new() { ["Accept"] = "application/json" };

    public async Task<TmdbExtras> Extras(int id, bool isSeries)
    {
        var kind = isSeries ? "tv" : "movie";
        var more = isSeries ? "content_ratings,credits,images,videos,recommendations" : "release_dates,credits,images,videos,recommendations";
        var lang = language.Split('-')[0];
        var body = await Net.Send($"{Proxy}/{kind}/{id}?language={Uri.EscapeDataString(language)}&append_to_response={more}&include_image_language={lang},en,null&include_video_language={lang},en", headers: Headers, timeoutMs: 20_000);
        return Parse(JsonNode.Parse(body)!.AsObject(), isSeries, lang);
    }

    public async Task<Dictionary<int, TmdbEpisode>> Season(int id, int season)
    {
        var body = await Net.Send($"{Proxy}/tv/{id}/season/{season}?language={Uri.EscapeDataString(language)}", headers: Headers, timeoutMs: 20_000);
        return ParseSeason(JsonNode.Parse(body)!.AsObject());
    }

    private static string? Text(JsonObject o, string key)
    {
        var s = o.Str(key)?.Trim();
        return string.IsNullOrEmpty(s) || s == "null" ? null : s;
    }

    public static TmdbExtras Parse(JsonObject json, bool isSeries, string language)
    {
        var genres = json["genres"] is JsonArray ga
            ? ga.Objects().Select(g => Text(g, "name")).Where(s => s != null).Select(s => char.ToUpper(s![0]) + s[1..]).ToList() : new();
        var ratings = new Dictionary<string, string>();
        if (isSeries)
        {
            if (json["content_ratings"]?["results"] is JsonArray a)
                foreach (var r in a.Objects()) if (Text(r, "rating") is { } rt) ratings[r.Str("iso_3166_1") ?? ""] = rt;
        }
        else if (json["release_dates"]?["results"] is JsonArray a)
        {
            foreach (var r in a.Objects())
            {
                var cert = (r["release_dates"] as JsonArray)?.Objects().Select(d => Text(d, "certification")).FirstOrDefault(c => c != null);
                if (cert != null) ratings[r.Str("iso_3166_1") ?? ""] = cert;
            }
        }
        var cast = (json["credits"]?["cast"] as JsonArray)?.Objects().Take(20).Select(c =>
        {
            var name = Text(c, "name");
            if (name == null) return null;
            var photo = Text(c, "profile_path");
            return new CastMember(name, Text(c, "character"), photo != null && photo.StartsWith('/') ? "https://image.tmdb.org/t/p/w185" + photo : null);
        }).Where(c => c != null).Select(c => c!).ToList() ?? new();

        return new TmdbExtras(
            AgeRating(ratings), genres, cast, Logo(json, language),
            Titles(json["recommendations"]?["results"] as JsonArray, isSeries).Take(20).ToList(),
            Names(json[isSeries ? "networks" : "production_companies"] as JsonArray).Take(3).ToList(),
            isSeries ? Names(json["created_by"] as JsonArray).Take(3).ToList() : Directors(json),
            (json["spoken_languages"] as JsonArray)?.Objects().Select(l => Text(l, "english_name")).Where(s => s != null).Select(s => s!).ToList() ?? new(),
            json["runtime"] is JsonValue rv && rv.TryGetValue<int>(out var rt2) && rt2 > 0 ? rt2 : null,
            Text(json, "status"));
    }

    private static IEnumerable<string> Names(JsonArray? a) =>
        a?.Objects().Select(o => Text(o, "name")).Where(s => s != null).Select(s => s!).Distinct() ?? Enumerable.Empty<string>();

    private static List<string> Directors(JsonObject json) =>
        (json["credits"]?["crew"] as JsonArray)?.Objects().Where(o => o.Str("job") == "Director").Select(o => Text(o, "name")).Where(s => s != null).Select(s => s!).Distinct().Take(3).ToList() ?? new();

    private static IEnumerable<TmdbTitle> Titles(JsonArray? a, bool isSeries)
    {
        if (a == null) yield break;
        foreach (var r in a.Objects())
        {
            var series = r.Str("media_type") switch { "tv" => true, "movie" => false, _ => isSeries };
            var title = (series ? Text(r, "name") : Text(r, "title")) ?? Text(r, "title") ?? Text(r, "name");
            if (title == null) continue;
            var backdrop = Text(r, "backdrop_path"); var poster = Text(r, "poster_path");
            backdrop = backdrop != null && backdrop.StartsWith('/') ? backdrop : null;
            poster = poster != null && poster.StartsWith('/') ? poster : null;
            if (backdrop == null && poster == null) continue;
            var date = Text(r, series ? "first_air_date" : "release_date");
            yield return new TmdbTitle(r["id"]?.GetValue<int>() ?? 0, title, series,
                date is { Length: >= 4 } && int.TryParse(date[..4], out var y) ? y : null,
                backdrop == null ? null : "https://image.tmdb.org/t/p/w780" + backdrop,
                poster == null ? null : "https://image.tmdb.org/t/p/w342" + poster);
        }
    }

    private static TmdbLogo? Logo(JsonObject json, string language)
    {
        if (json["images"]?["logos"] is not JsonArray a) return null;
        var logos = a.Objects().Where(o => (o.Str("file_path") ?? "") is { } p && p.StartsWith('/') && p.EndsWith(".png")).ToList();
        int Rank(JsonObject o) => (o.Str("iso_639_1") ?? "") switch { var l when l == language => 0, "en" => 1, "" or "null" => 2, _ => 3 };
        var best = logos.Select((o, i) => (o, i)).OrderBy(x => Rank(x.o)).ThenBy(x => x.i).Select(x => x.o).FirstOrDefault();
        if (best == null) return null;
        var ratio = best["aspect_ratio"] is JsonValue v && v.TryGetValue<double>(out var d) ? d : 0;
        return ratio > 0 ? new TmdbLogo("https://image.tmdb.org/t/p/w500" + best.Str("file_path"), ratio) : null;
    }

    public static Dictionary<int, TmdbEpisode> ParseSeason(JsonObject json)
    {
        var result = new Dictionary<int, TmdbEpisode>();
        if (json["episodes"] is not JsonArray a) return result;
        foreach (var e in a.Objects())
        {
            var n = e["episode_number"] is JsonValue v && v.TryGetValue<int>(out var i) ? i : 0;
            if (n <= 0) continue;
            var name = Text(e, "name");
            // TMDB's stand-in when nobody has named it ("Episode 3", "Эпизод 3"): the card says that already.
            if (name != null && Regex.IsMatch(name, $@"^\D{{0,12}}\s{n}$")) name = null;
            var still = Text(e, "still_path");
            result[n] = new TmdbEpisode(n, name, Text(e, "overview"),
                still != null && still.StartsWith('/') ? "https://image.tmdb.org/t/p/w500" + still : null, Text(e, "air_date"),
                e["runtime"] is JsonValue rv && rv.TryGetValue<int>(out var rt) && rt > 0 ? rt : null);
        }
        return result;
    }

    /// <summary>Russia's rating as it is ("18+"); failing that, America's put the same way.</summary>
    public static string? AgeRating(Dictionary<string, string> byCountry)
    {
        if (byCountry.TryGetValue("RU", out var ru) && new string(ru.Where(char.IsDigit).ToArray()) is { Length: > 0 } digits) return digits + "+";
        if (byCountry.TryGetValue("US", out var us) && UsAges.TryGetValue(us.ToUpperInvariant(), out var age)) return age;
        foreach (var r in byCountry.Values)
            if (Regex.Match(r.Trim(), @"^\D{0,4}(\d{1,2})\+?$") is { Success: true } m) return m.Groups[1].Value + "+";
        return null;
    }

    private static readonly Dictionary<string, string> UsAges = new()
    {
        ["TV-MA"] = "18+", ["NC-17"] = "18+", ["R"] = "18+", ["TV-14"] = "14+", ["PG-13"] = "13+",
        ["TV-PG"] = "7+", ["PG"] = "7+", ["TV-Y7"] = "7+", ["TV-Y7-FV"] = "7+", ["TV-G"] = "0+", ["TV-Y"] = "0+", ["G"] = "0+",
    };
}

/// <summary>Extras and episode details already asked for, kept for the session.</summary>
public sealed class TitleExtrasStore
{
    private readonly TmdbClient client;
    private readonly Dictionary<int, TmdbExtras> extras = new();
    private readonly Dictionary<string, Dictionary<int, TmdbEpisode>> seasons = new();
    private readonly HashSet<string> asked = new();
    public event Action? Changed;

    public TitleExtrasStore()
    {
        var ui = CultureInfo.CurrentUICulture.Name;
        client = new TmdbClient(ui.StartsWith("ru") ? "ru-RU" : string.IsNullOrEmpty(ui) ? "en-US" : ui);
    }

    public TmdbExtras? Extras(int? id) => id is { } i && extras.TryGetValue(i, out var e) ? e : null;
    public TmdbEpisode? Episode(int? id, int season, int episode) =>
        id is { } i && seasons.TryGetValue($"{i}:{season}", out var s) && s.TryGetValue(episode, out var e) ? e : null;

    public async Task Load(int id, bool isSeries)
    {
        if (extras.ContainsKey(id) || !asked.Add($"x{id}")) return;
        try { extras[id] = await client.Extras(id, isSeries); Changed?.Invoke(); }
        catch { asked.Remove($"x{id}"); }
    }

    public async Task LoadSeason(int id, int season)
    {
        var key = $"{id}:{season}";
        if (seasons.ContainsKey(key) || !asked.Add($"s{key}")) return;
        try { seasons[key] = await client.Season(id, season); Changed?.Invoke(); }
        catch { asked.Remove($"s{key}"); }
    }
}
