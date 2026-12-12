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
