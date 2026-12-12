using System.Text.RegularExpressions;

namespace Reprise.Core;

public readonly record struct EpisodeNumber(int Season, int Episode) : IComparable<EpisodeNumber>
{
    public int CompareTo(EpisodeNumber o) => Season != o.Season ? Season.CompareTo(o.Season) : Episode.CompareTo(o.Episode);
}

/// <summary>What can be told about a release from its name and file names (same rules as the other apps).</summary>
public static class Release
{
    private static readonly Regex[] EpisodePatterns =
    {
        new(@"[Ss](\d{1,2})[ ._-]?[Ee](\d{1,3})", RegexOptions.Compiled),
        new(@"(?<!\d)(\d{1,2})x(\d{2,3})(?!\d)", RegexOptions.Compiled),
    };

    private static readonly Regex[] FolderSeason =
    {
        new(@"(?:season|сезон)[ ._-]*(\d{1,2})(?!\d)", RegexOptions.IgnoreCase | RegexOptions.Compiled),
        new(@"(?<!\d)(\d{1,2})[ ._-]*(?:season|сезон)", RegexOptions.IgnoreCase | RegexOptions.Compiled),
        new(@"(?<![a-z0-9])s(\d{1,2})(?![0-9e])", RegexOptions.IgnoreCase | RegexOptions.Compiled),
    };

    private static readonly Regex[] BareEpisode =
    {
        new(@"(?:серия|episode|ep|эпизод)[ ._-]*(\d{1,3})(?!\d)", RegexOptions.IgnoreCase | RegexOptions.Compiled),
        new(@"(\d{1,3})[ ._-]*(?:серия|episode)", RegexOptions.IgnoreCase | RegexOptions.Compiled),
        new(@"(?<![a-z0-9])e(\d{1,3})(?!\d)", RegexOptions.IgnoreCase | RegexOptions.Compiled),
        new(@"^(\d{1,3})(?:\D|$)", RegexOptions.Compiled),
    };

    /// <summary>"The.White.Lotus.S01E02..." → season 1, episode 2; a bare "Серия 04" takes its season from the folders.</summary>
    public static EpisodeNumber? EpisodeOf(string path)
    {
        var name = path[(path.LastIndexOf('/') + 1)..];
        foreach (var p in EpisodePatterns)
        {
            var m = p.Match(name);
            if (m.Success) return new EpisodeNumber(int.Parse(m.Groups[1].Value), int.Parse(m.Groups[2].Value));
        }
        var slash = path.LastIndexOf('/');
        var folders = (slash < 0 ? "" : path[..slash]).Split('/').Reverse();
        int? season = null;
        foreach (var f in folders)
        {
            foreach (var r in FolderSeason)
            {
                var m = r.Match(f);
                if (m.Success) { season = int.Parse(m.Groups[1].Value); break; }
            }
            if (season != null) break;
        }
        if (season == null) return null;
        var dot = name.LastIndexOf('.');
        var stem = dot < 0 ? name : name[..dot];
        foreach (var r in BareEpisode)
        {
            var m = r.Match(stem);
            if (m.Success) return new EpisodeNumber(season.Value, int.Parse(m.Groups[1].Value));
        }
        return null;
    }

    /// <summary>"1 h 12 min left", "32 min left".</summary>
    public static string TimeLeft(double seconds)
    {
        var minutes = Math.Max(1, (int)Math.Round(seconds / 60, MidpointRounding.AwayFromZero));
        return minutes >= 60 ? $"{minutes / 60} h {minutes % 60} min left" : $"{minutes} min left";
    }
}

public static class Quality
{
    private static readonly Regex K4 = new(@"2160p|\b4K\b|\bUHD\b", RegexOptions.IgnoreCase | RegexOptions.Compiled);
    private static readonly Regex HD = new(@"1080[pi]", RegexOptions.IgnoreCase | RegexOptions.Compiled);
    private static readonly Regex DV = new(@"dolby[ ._-]?vision|(?<![a-z])DV(?![a-z])|(?<![a-z])DVP[5-8](?!\d)|\bDoVi\b", RegexOptions.IgnoreCase | RegexOptions.Compiled);
    private static readonly Regex HDR10P = new(@"HDR10\+|HDR10Plus", RegexOptions.IgnoreCase | RegexOptions.Compiled);
    private static readonly Regex HDR = new(@"(?<![a-z])HDR", RegexOptions.IgnoreCase | RegexOptions.Compiled);
    private static readonly Regex Atmos = new("atmos", RegexOptions.IgnoreCase | RegexOptions.Compiled);

    /// <summary>"4K", "Dolby Vision", "HDR10+", "Atmos", from the release and file names.</summary>
    public static List<string> Badges(IEnumerable<string> names)
    {
        var text = string.Join(" ", names);
        var b = new List<string>();
        if (K4.IsMatch(text)) b.Add("4K"); else if (HD.IsMatch(text)) b.Add("HD");
        if (DV.IsMatch(text)) b.Add("Dolby Vision");
        if (HDR10P.IsMatch(text)) b.Add("HDR10+"); else if (HDR.IsMatch(text)) b.Add("HDR");
        if (Atmos.IsMatch(text)) b.Add("Atmos");
        return b;
    }
}
