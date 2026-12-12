using Microsoft.UI;
using Windows.UI.Text;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Reprise.Core;

namespace Reprise.Views;

internal static class Ui
{
    public static SolidColorBrush Brush(byte a, byte r, byte g, byte b) => new(ColorHelper.FromArgb(a, r, g, b));
    public static SolidColorBrush Hairline => Brush(0x14, 255, 255, 255);

    public static Border Placeholder(double w, double h, UIElement child, double radius = 10) => new()
    {
        Width = w, Height = h, CornerRadius = new CornerRadius(radius), BorderBrush = Hairline, BorderThickness = new Thickness(1),
        Background = new LinearGradientBrush(new GradientStopCollection
        {
            new GradientStop { Color = ColorHelper.FromArgb(255, 0x29, 0x29, 0x29), Offset = 0 },
            new GradientStop { Color = ColorHelper.FromArgb(255, 0x17, 0x17, 0x17), Offset = 1 },
        }, 90),
        Child = child,
    };

    public static TextBlock Text(string s, double size, FontWeight? weight = null, double opacity = 1, int lines = 0) => new()
    {
        Text = s, FontSize = size, FontWeight = weight ?? FontWeights.Normal, Opacity = opacity, TextWrapping = lines == 1 ? TextWrapping.NoWrap : TextWrapping.Wrap,
        MaxLines = lines, TextTrimming = lines > 0 ? TextTrimming.CharacterEllipsis : TextTrimming.None,
    };
}

/// <summary>One episode or video, as a card: its frame, "EPISODE 3", name, plot, length, and where you are in it.</summary>
public sealed class EpisodeCard : UserControl
{
    public const double CardWidth = 300;

    public EpisodeCard(Torrent torrent, TorrentFile file, int? tmdbId, bool isUpNext)
    {
        var m = App.Model;
        var source = new MediaSource.TorrentItem(torrent.Hash, file.Id);
        var (kind, record) = m.WatchState(source);
        var number = Release.EpisodeOf(file.Path);
        var tmdb = number is { } n ? m.Extras.Episode(tmdbId, n.Season, n.Episode) : null;

        var frame = new Grid { Width = CardWidth, Height = CardWidth * 9 / 16 };
        frame.Children.Add(new Image { Stretch = Stretch.UniformToFill, Source = Pic.Of(tmdb?.StillUrl ?? torrent.Info.CardBackdropUrl ?? torrent.Info.PosterUrl, 640) });
        if (kind == WatchKind.InProgress && record != null)
        {
            // A dark fade under a clear accent bar, so how far you are reads on any picture.
            frame.Children.Add(new Border { Height = 44, VerticalAlignment = VerticalAlignment.Bottom, IsHitTestVisible = false,
                Background = new LinearGradientBrush(new GradientStopCollection
                {
                    new GradientStop { Color = ColorHelper.FromArgb(0x00, 0, 0, 0), Offset = 0 },
                    new GradientStop { Color = ColorHelper.FromArgb(0xB0, 0, 0, 0), Offset = 1 },
                }, 90) });
            var track = new Grid { Height = 5, Margin = new Thickness(10, 0, 10, 10), VerticalAlignment = VerticalAlignment.Bottom };
            track.Children.Add(new Border { CornerRadius = new CornerRadius(3), Background = Ui.Brush(0x55, 255, 255, 255) });
            var fill = new Border { CornerRadius = new CornerRadius(3), Background = Ui.Brush(255, 0x9E, 0x8F, 0xEB), HorizontalAlignment = HorizontalAlignment.Left, Width = 5 };
            track.SizeChanged += (_, _) => fill.Width = Math.Max(5, track.ActualWidth * record.Fraction);
            track.Children.Add(fill);
            frame.Children.Add(track);
        }
        if (kind == WatchKind.Watched)
        {
            // Seen: the picture is dimmed and a check sits in the corner.
            frame.Children.Add(new Border { Background = Ui.Brush(0x80, 0, 0, 0), IsHitTestVisible = false });
            frame.Children.Add(new Border
            {
                Width = 28, Height = 28, CornerRadius = new CornerRadius(14), Background = Ui.Brush(255, 0x9E, 0x8F, 0xEB), Margin = new Thickness(0, 10, 10, 0),
                HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Top,
                Child = new FontIcon { Glyph = "\uE73E", FontSize = 14, Foreground = Ui.Brush(255, 0, 0, 0) },
            });
        }

        var caption = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6, Margin = new Thickness(0, 4, 0, 0) };
        caption.Children.Add(Ui.Text(number is { } nn ? $"EPISODE {nn.Episode}" : "VIDEO", 11, FontWeights.SemiBold, 0.6, 1));
        if (isUpNext && kind == WatchKind.Unwatched)
            caption.Children.Add(new Border { CornerRadius = new CornerRadius(4), Background = Ui.Brush(0x33, 0x9E, 0x8F, 0xEB), Padding = new Thickness(6, 0, 6, 0),
                Child = new TextBlock { Text = "UP NEXT", FontSize = 10, FontWeight = FontWeights.Bold } });

        var stack = new StackPanel { Width = CardWidth + 12, Background = Ui.Brush(0, 0, 0, 0), Spacing = 5 };
        stack.Children.Add(Ui.Placeholder(CardWidth, CardWidth * 9 / 16, frame));
        stack.Children.Add(caption);
        stack.Children.Add(Ui.Text(tmdb?.Name ?? CleanName(file), 15, FontWeights.SemiBold, 1, 1));
        if (tmdb?.Overview is { } ov) stack.Children.Add(Ui.Text(ov, 12, null, 0.6, 3));
        var detail = Ui.Text(Detail(kind, record, tmdb, file), 12, kind == WatchKind.InProgress ? Microsoft.UI.Text.FontWeights.SemiBold : null, kind == WatchKind.Unwatched ? 0.45 : 1, 1);
        if (kind != WatchKind.Unwatched) detail.Foreground = Ui.Brush(255, 0xB8, 0xAD, 0xF5);
        stack.Children.Add(detail);
        Content = stack;

        Hover.Attach(this, 1.025f);
        stack.Tapped += (_, _) => m.Play(torrent, file);
        if (kind != WatchKind.Unwatched && record != null)
        {
            var flyout = new MenuFlyout();
            var clear = new MenuFlyoutItem { Text = "Clear progress", Icon = new FontIcon { Glyph = "\uE777" } };
            clear.Click += async (_, _) => await m.ClearProgress(record);
            flyout.Items.Add(clear);
            stack.ContextFlyout = flyout;
        }
    }

    private static string Detail(WatchKind kind, PlaybackProgress? record, TmdbEpisode? tmdb, TorrentFile file)
    {
        if (kind == WatchKind.Watched) return "Watched";
        if (kind == WatchKind.InProgress && record != null) return Release.TimeLeft(record.Duration - record.Position);
        var parts = new List<string>();
        if (tmdb?.Runtime is { } r) parts.Add(TitleFacts.Duration(r));
        if (tmdb?.AirDate is { Length: >= 4 } d) parts.Add(d[..4]);
        if (parts.Count > 0) return string.Join(" · ", parts);
        var b = file.Length;
        if (b < 1000) return $"{b} B";
        string[] units = { "KB", "MB", "GB", "TB" }; double v = b; var i = -1;
        while (v >= 1000 && i < 3) { v /= 1000; i++; }
        return v >= 100 ? $"{v:0} {units[i]}" : $"{v:0.0} {units[i]}";
    }

    private static string CleanName(TorrentFile f)
    {
        var n = f.Name; var dot = n.LastIndexOf('.');
        return (dot > 0 ? n[..dot] : n).Replace('.', ' ');
    }
}

public sealed class CastCard : UserControl
{
    public CastCard(CastMember member)
    {
        var photo = new Border { Width = 96, Height = 96, CornerRadius = new CornerRadius(48), BorderBrush = Ui.Hairline, BorderThickness = new Thickness(1),
            Background = Ui.Brush(0xFF, 0x22, 0x22, 0x22), HorizontalAlignment = HorizontalAlignment.Center };
        if (member.PhotoUrl != null) photo.Child = new Image { Stretch = Stretch.UniformToFill, Source = Pic.Of(member.PhotoUrl, 200) };
        else photo.Child = new FontIcon { Glyph = "\uE77B", FontSize = 36, Opacity = 0.4 };
        var s = new StackPanel { Width = 116, Spacing = 4 };
        s.Children.Add(photo);
        var name = Ui.Text(member.Name, 13, FontWeights.SemiBold, 1, 2); name.TextAlignment = TextAlignment.Center; name.Margin = new Thickness(0, 6, 0, 0);
        s.Children.Add(name);
        if (member.Character != null) { var c = Ui.Text(member.Character, 12, null, 0.55, 2); c.TextAlignment = TextAlignment.Center; s.Children.Add(c); }
        Content = s;
    }
}

public sealed class RelatedCard : UserControl
{
    public RelatedCard(TmdbTitle title)
    {
        var s = new StackPanel { Width = 252, Spacing = 4, Background = Ui.Brush(0, 0, 0, 0) };
        s.Children.Add(Ui.Placeholder(240, 135, new Image { Stretch = Stretch.UniformToFill, Source = Pic.Of(title.BackdropUrl ?? title.PosterUrl, 480) }));
        var t = Ui.Text(title.Title, 13, FontWeights.SemiBold, 1, 1); t.Margin = new Thickness(0, 4, 0, 0);
        s.Children.Add(t);
        s.Children.Add(Ui.Text(string.Join(" · ", new[] { title.IsSeries ? "TV Show" : "Movie", title.Year?.ToString() }.Where(x => x != null)!), 12, null, 0.55, 1));
        Content = s;
        // A title that is in the library opens its page.
        var mine = App.Model.Torrents.FirstOrDefault(x => x.Info.TmdbId == title.Id);
        if (mine != null) { Hover.Attach(this); s.Tapped += (_, _) => App.Main.Navigate(typeof(TitlePage), mine.Hash); }
        else ToolTipService.SetToolTip(this, "Not in your library");
    }
}


