namespace Reprise.Core;

/// <summary>The one button a title's page and the home hero lead with.</summary>
public sealed record MainAction(string Title, string? Detail, Func<Task> Run);

public enum WatchKind { Unwatched, InProgress, Watched }

public sealed record ReleaseFile(Torrent Torrent, TorrentFile File);

public sealed partial class AppModel
{
    public TitleExtrasStore Extras { get; } = new();

    /// <summary>Everything TorrServer holds of one show (a torrent per season, say): the entries with the same TMDB id.</summary>
    public List<Torrent> Releases(Torrent torrent)
    {
        // TitleInfo has no TMDB id here: group shows by their clean title and year instead (same title, same show).
        if (!torrent.IsShow) return new() { torrent };
        var key = ShowKey(torrent);
        return new[] { torrent }.Concat(Torrents.Where(t => t.IsShow && t.Hash != torrent.Hash && ShowKey(t) == key)).ToList();
    }

    private static string ShowKey(Torrent t) => t.Info.TmdbId is { } id ? $"tmdb:{id}" : $"{t.Info.Title.ToLowerInvariant()}|{t.Info.Year}";

    /// <summary>The library's titles: one torrent stands for each show, however many releases it has.</summary>
    public List<Torrent> Titles
    {
        get
        {
            var seen = new HashSet<string>();
            return Torrents.Where(t => !t.IsShow || seen.Add(ShowKey(t))).ToList();
        }
    }

    public List<Torrent> Shows => Titles.Where(t => t.IsShow).ToList();
    public List<Torrent> Movies => Titles.Where(t => !t.IsShow).ToList();

    public UpNextItem? UpNextFor(Torrent torrent)
    {
        var groups = Releases(torrent).Select(r => $"torrent:{r.Hash.ToLowerInvariant()}").ToHashSet();
        return UpNext.FirstOrDefault(u => groups.Contains(u.Group));
    }

    public (WatchKind Kind, PlaybackProgress? Record) WatchState(MediaSource source)
    {
        var r = Records.FirstOrDefault(x => x.Key == source.Key && !x.Deleted);
        if (r == null) return (WatchKind.Unwatched, null);
        if (r.IsFinished) return (WatchKind.Watched, r);
        return r.IsResumable ? (WatchKind.InProgress, r) : (WatchKind.Unwatched, null);
    }

    /// <summary>Video files of all of a title's releases in watching order: by season and episode, then by name.</summary>
    public List<ReleaseFile> OrderedVideos(Torrent torrent)
    {
        var all = Releases(torrent).SelectMany(t => Files(t).Select(f => new ReleaseFile(t, f))).ToList();
        var byName = Natural.Sorted(all, x => x.File.Path);
        return byName.Select(x => (x, n: Release.EpisodeOf(x.File.Path)))
            .OrderBy(p => p.n == null ? 1 : 0).ThenBy(p => p.n ?? default).Select(p => p.x).ToList();
    }

    /// <summary>All the releases' files, asked for if the server hasn't listed them.</summary>
    public async Task LoadAllFiles(Torrent torrent)
    {
        foreach (var r in Releases(torrent)) await LoadFiles(r);
    }

    private string EpisodePath(UpNextItem item)
    {
        if (item.Source is MediaSource.TorrentItem s)
            foreach (var t in Torrents.Where(t => t.Hash == s.Hash.ToLowerInvariant()))
                if (Files(t).FirstOrDefault(f => f.Id == s.FileIndex) is { } f) return f.Path;
        return item.FileName;
    }

    /// <summary>Resume where the viewer is, start the next episode, or play from the beginning.</summary>
    public MainAction? MainActionFor(Torrent torrent)
    {
        if (UpNextFor(torrent) is { } item)
        {
            var ep = TitleInfo.EpisodeLabel(EpisodePath(item));
            if (item.IsNextEpisode) return new MainAction("Play", ep, () => Play(item));
            var left = Release.TimeLeft(item.Record.Duration - item.Record.Position);
            return new MainAction("Resume", string.Join(" · ", new[] { ep, left }.Where(s => s != null)), () => Play(item));
        }
        var first = OrderedVideos(torrent).FirstOrDefault();
        return new MainAction("Play", first == null ? null : TitleInfo.EpisodeLabel(first.File.Path), async () =>
        {
            await LoadAllFiles(torrent);
            if (OrderedVideos(torrent).FirstOrDefault() is { } f) Play(f.Torrent, f.File);
        });
    }

    /// <summary>Home's hero carousel: what's being watched first, then the newest arrivals, each with a backdrop.</summary>
    public List<Torrent> Carousel
    {
        get
        {
            var list = new List<Torrent>();
            foreach (var item in UpNext)
                if (item.Source is MediaSource.TorrentItem s && Torrents.FirstOrDefault(t => t.Hash == s.Hash.ToLowerInvariant()) is { } t) list.Add(t);
            list.AddRange(Torrents);
            var shows = new HashSet<string>(); var seen = new HashSet<string>();
            list = list.Where(t =>
            {
                if (t.IsShow && !shows.Add(ShowKey(t))) return false;
                return t.Info.BackdropUrl != null && seen.Add(t.Hash);
            }).Take(7).ToList();
            if (list.Count == 0 && Torrents.Count > 0) list.Add(Torrents[0]);
            return list;
        }
    }

    public async Task RemoveFromServer(Torrent torrent)
    {
        if (Client is not { } client) return;
        foreach (var r in Releases(torrent)) await client.Remove(r.Hash);
        await Refresh();
    }

    public async Task ClearProgress(PlaybackProgress record)
    {
        await RemoveRecord(record.Key);
    }

    public IEnumerable<Torrent> Search(string query)
    {
        var q = query.Trim();
        if (q.Length == 0) return Enumerable.Empty<Torrent>();
        return Titles.Where(t => t.Info.Title.Contains(q, StringComparison.CurrentCultureIgnoreCase)
            || (t.Info.OriginalTitle?.Contains(q, StringComparison.CurrentCultureIgnoreCase) ?? false)
            || t.Title.Contains(q, StringComparison.CurrentCultureIgnoreCase));
    }

    public static List<string> BadgesOf(Torrent t, IEnumerable<TorrentFile> files) => Quality.Badges(new[] { t.Title }.Concat(files.Select(f => f.Name)));
}
