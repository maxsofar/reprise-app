using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Reprise.Core;

namespace Reprise.Views;

/// <summary>The titles across the top of Home, turning by themselves every ten seconds (not while the pointer is over them).</summary>
public sealed partial class HeroCarousel : UserControl
{
    private List<Torrent> list = new();
    private int index;
    private bool hovering;
    private bool frontShown;
    private bool settingPips;
    private string shownKey = "";
    private readonly DispatcherTimer timer = new() { Interval = TimeSpan.FromSeconds(10) };

    public HeroCarousel()
    {
        InitializeComponent();
        timer.Tick += (_, _) => { if (!hovering && list.Count > 1) Step(1); };
        Loaded += (_, _) => timer.Start();
        Unloaded += (_, _) => timer.Stop();
        Host.PointerEntered += (_, _) => { hovering = true; Arrows(1); };
        Host.PointerExited += (_, _) => { hovering = false; Arrows(0); };
        Host.SizeChanged += (_, _) => Host.Height = Math.Clamp(ActualWidth * 0.46, 460, 640);
    }

    private void Arrows(double o)
    {
        var show = list.Count > 1 ? o : 0;
        PrevButton.Opacity = show; NextButton.Opacity = show;
    }

    public void Update(List<Torrent> torrents)
    {
        var key = string.Join(",", torrents.Select(t => t.Hash)) + "|" + string.Join(",", torrents.Select(App.Model.UpNextFor).Select(u => u?.Record.UpdatedAt ?? 0));
        if (key == shownKey) { Refresh(false); return; }
        shownKey = key;
        list = torrents;
        index = Math.Min(index, Math.Max(0, list.Count - 1));
        Visibility = list.Count == 0 ? Visibility.Collapsed : Visibility.Visible;
        settingPips = true;
        Dots.NumberOfPages = list.Count;
        Dots.Visibility = list.Count > 1 ? Visibility.Visible : Visibility.Collapsed;
        Dots.SelectedPageIndex = index;
        settingPips = false;
        Refresh(false);
    }

    private void Step(int d)
    {
        if (list.Count < 2) return;
        index = (index + d + list.Count) % list.Count;
        Refresh(true);
        timer.Stop(); timer.Start();
    }

    private Torrent? Current => list.Count == 0 ? null : list[Math.Min(index, list.Count - 1)];

    private void Refresh(bool animate)
    {
        if (Current is not { } t) return;
        var info = t.Info;
        var url = info.HeroBackdropUrl ?? info.PosterUrl;
        var source = Pic.Of(info.BackdropUrl ?? info.PosterUrl, 1920);
        var incoming = frontShown ? Back : Front;
        var outgoing = frontShown ? Front : Back;
        var tag = incoming.Tag as string;
        if ((outgoing.Tag as string) != url)
        {
            incoming.Source = source;
            incoming.Tag = url;
            if (animate) { incoming.Opacity = 1; outgoing.Opacity = 0; frontShown = !frontShown; }
            else { incoming.Opacity = 1; outgoing.Opacity = 0; frontShown = !frontShown; }
        }
        if (Dots.SelectedPageIndex != index) { settingPips = true; Dots.SelectedPageIndex = index; settingPips = false; }

        var extras = App.Model.Extras.Extras(info.TmdbId);
        if (info.TmdbId is { } id) _ = App.Model.Extras.Load(id, t.IsShow);
        if (extras?.Logo is { } logo) { Logo.Source = Pic.Of(logo.Url, 760); Logo.Visibility = Visibility.Visible; TitleText.Visibility = Visibility.Collapsed; }
        else { Logo.Visibility = Visibility.Collapsed; TitleText.Visibility = Visibility.Visible; TitleText.Text = info.Title; }
        KindText.Text = string.Join(" · ", new[] { t.IsShow ? "TV Show" : "Movie" }.Concat(extras?.Genres.Take(2) ?? Enumerable.Empty<string>()));
        AgeBadge.Visibility = extras?.AgeRating == null ? Visibility.Collapsed : Visibility.Visible;
        AgeText.Text = extras?.AgeRating ?? "";
        Overview.Text = info.Overview ?? "";
        Overview.Visibility = info.Overview == null ? Visibility.Collapsed : Visibility.Visible;
        TitleFacts.Fill(Facts, t, extras);

        var action = App.Model.MainActionFor(t);
        PlayText.Text = action == null ? "Play" : action.Detail == null ? action.Title : $"{action.Title}  {action.Detail}";
    }

    private async void Play_Click(object sender, RoutedEventArgs e)
    {
        if (Current is { } t && App.Model.MainActionFor(t) is { } a) await a.Run();
    }

    private void More_Click(object sender, RoutedEventArgs e)
    {
        if (Current is { } t) App.Main.Navigate(typeof(TitlePage), t.Hash);
    }

    private void Pips_Changed(PipsPager sender, PipsPagerSelectedIndexChangedEventArgs args)
    {
        if (settingPips || sender.SelectedPageIndex == index) return;
        index = sender.SelectedPageIndex; Refresh(true); timer.Stop(); timer.Start();
    }

    private void Prev_Click(object sender, RoutedEventArgs e) => Step(-1);
    private void Next_Click(object sender, RoutedEventArgs e) => Step(1);
}

/// <summary>"2021 · 3 seasons · 1h 12m", rating and what the release is: 4K, Dolby Vision, Atmos.</summary>
public static class TitleFacts
{
    public static string Duration(int minutes) => minutes >= 60 ? $"{minutes / 60}h {minutes % 60}m" : $"{minutes}m";

    public static void Fill(StackPanel panel, Torrent t, TmdbExtras? extras, IEnumerable<TorrentFile>? files = null)
    {
        panel.Children.Clear();
        var info = t.Info;
        var parts = new List<string>();
        if (info.Year is { } y) parts.Add(y.ToString());
        if (info.IsSeries && info.Seasons is { } s) parts.Add(s == 1 ? "1 season" : $"{s} seasons");
        if (extras?.Runtime is { } r) parts.Add(Duration(r));
        if (parts.Count > 0) panel.Children.Add(Text(string.Join(" · ", parts)));
        if (info.Rating is { } rt) panel.Children.Add(Text("★ " + rt.ToString("0.0", System.Globalization.CultureInfo.InvariantCulture)));
        foreach (var b in AppModel.BadgesOf(t, files ?? t.Files)) panel.Children.Add(Badge(b));
    }

    private static TextBlock Text(string s) => new() { Text = s, FontSize = 13, Opacity = 0.7, VerticalAlignment = VerticalAlignment.Center };

    public static Border Badge(string text) => new()
    {
        BorderBrush = new SolidColorBrush(ColorHelper.FromArgb(0x99, 255, 255, 255)), BorderThickness = new Thickness(1), CornerRadius = new CornerRadius(4),
        Padding = new Thickness(6, 1, 6, 1), VerticalAlignment = VerticalAlignment.Center,
        Child = new TextBlock { Text = text.ToUpperInvariant(), FontSize = 10, FontWeight = Microsoft.UI.Text.FontWeights.Bold, Opacity = 0.7 },
    };
}

