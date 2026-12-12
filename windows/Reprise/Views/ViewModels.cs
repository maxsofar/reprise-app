using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Reprise.Core;

namespace Reprise.Views;

public static class Pic
{
    /// <summary>A remote picture, decoded no larger than needed.</summary>
    public static ImageSource? Of(string? url, int decodeWidth)
    {
        if (string.IsNullOrEmpty(url)) return null;
        if (url.StartsWith("//")) url = "https:" + url;
        if (!Uri.TryCreate(url, UriKind.Absolute, out var uri)) return null;
        return new BitmapImage { DecodePixelWidth = decodeWidth, UriSource = uri };
    }
}

public sealed class PosterItem(Torrent torrent)
{
    public Torrent Torrent { get; } = torrent;
    public string Title => Torrent.Info.Title;
    public string Year => Torrent.Info.Year?.ToString() ?? "";
    public ImageSource? Poster => Pic.Of(Torrent.Info.PosterUrl, 320);
}

public sealed class ContinueItem(UpNextItem item, Torrent? torrent)
{
    public UpNextItem Item { get; } = item;
    public string Title => torrent?.Info.Title ?? item.Record.CollectionTitle ?? item.FileName;
    public string Line => item.CardLine;
    public double Fraction => item.Fraction;
    public bool HasProgress => item.Fraction > 0;
    public ImageSource? Art => Pic.Of(torrent?.Info.CardBackdropUrl ?? torrent?.Info.PosterUrl, 640);
}

public sealed class FileItem(TorrentFile file, PlaybackProgress? record, Torrent torrent)
{
    public TorrentFile File { get; } = file;
    public Torrent Torrent { get; } = torrent;
    public string Name => File.Name;
    public string Episode => TitleInfo.EpisodeLabel(File.Name) ?? "";
    public string State => record switch
    {
        null => "",
        { IsFinished: true } => "Watched",
        { IsResumable: true } => $"{Format.Time(record.Position)} of {Format.Time(record.Duration)}",
        _ => "",
    };
    public double Fraction => record is { IsResumable: true } ? record.Fraction : 0;
    public string Size => FormatBytes(File.Length);

    private static string FormatBytes(long bytes)
    {
        if (bytes < 1000) return $"{bytes} B";
        string[] units = { "KB", "MB", "GB", "TB" };
        double v = bytes; var i = -1;
        while (v >= 1000 && i < units.Length - 1) { v /= 1000; i++; }
        return v >= 100 ? $"{v:0} {units[i]}" : $"{v:0.0} {units[i]}";
    }
}
