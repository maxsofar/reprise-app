using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using Reprise.Core;

namespace Reprise.Views;

public sealed partial class TitlePage : Page
{
    private Torrent? torrent;
    private string shownEpisodes = "", shownExtras = "";
    private int? season;
    private bool expanded;
    private readonly Shelf episodes = new("Episodes");
    private readonly Shelf bonus = new("Bonus Content");
    private readonly Shelf related = new("Related");
    private readonly Shelf cast = new("Cast & Crew");
    private readonly ComboBox seasonBox = new() { MinWidth = 150, VerticalAlignment = VerticalAlignment.Center };
    private bool settingSeasons;

    public TitlePage()
    {
        InitializeComponent();
        Sections.Children.Add(episodes);
        Sections.Children.Add(bonus);
        Sections.Children.Add(related);
        Sections.Children.Add(cast);
        seasonBox.SelectionChanged += (_, _) =>
        {
            if (settingSeasons || seasonBox.SelectedItem is not SeasonOption o) return;
            season = o.Season; shownEpisodes = ""; Rebuild();
        };
        Loaded += (_, _) => App.Model.Changed += OnChanged;
        Unloaded += (_, _) => App.Model.Changed -= OnChanged;
    }

    private sealed record SeasonOption(int Season)
    {
        public override string ToString() => Season <= 0 ? "Extras" : $"Season {Season}";
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        torrent = App.Model.Torrents.FirstOrDefault(t => t.Hash == (string)e.Parameter);
        if (torrent == null) { App.Main.GoBack(); return; }
        Backdrop.Source = Pic.Of(torrent.Info.BackdropUrl ?? torrent.Info.PosterUrl, 1920);
        if (torrent.Info.TmdbId is { } id) _ = App.Model.Extras.Load(id, torrent.IsShow);
        Rebuild();
        Reading.Visibility = Visibility.Visible;
        await App.Model.LoadAllFiles(torrent);
        Reading.Visibility = Visibility.Collapsed;
        Rebuild();
    }

    private void Hero_SizeChanged(object sender, SizeChangedEventArgs e) => Hero.Height = Math.Clamp(e.NewSize.Width * 0.5, 460, 680);

    private void OnChanged() => DispatcherQueue.TryEnqueue(Rebuild);

    private static int SeasonOf(TorrentFile f) => Release.EpisodeOf(f.Path)?.Season ?? 0;

    private void Rebuild()
    {
        if (torrent == null) return;
        var m = App.Model;
        var info = torrent.Info;
        var extras = m.Extras.Extras(info.TmdbId);
        var videos = m.OrderedVideos(torrent);

        // Hero
        if (extras?.Logo is { } logo) { Logo.Source = Pic.Of(logo.Url, 760); Logo.Visibility = Visibility.Visible; TitleText.Visibility = Visibility.Collapsed; }
        else { Logo.Visibility = Visibility.Collapsed; TitleText.Visibility = Visibility.Visible; TitleText.Text = info.Title; }
        KindText.Text = string.Join(" · ", new[] { torrent.IsShow ? "TV Show" : "Movie" }.Concat(extras?.Genres.Take(2) ?? Enumerable.Empty<string>()));
        AgeBadge.Visibility = extras?.AgeRating == null ? Visibility.Collapsed : Visibility.Visible;
        AgeText.Text = extras?.AgeRating ?? "";
        Overview.Text = info.Overview ?? "";
        Overview.Visibility = info.Overview == null ? Visibility.Collapsed : Visibility.Visible;
        Overview.MaxLines = expanded ? 0 : 3;
        ExpandButton.Visibility = (info.Overview?.Length ?? 0) > 150 ? Visibility.Visible : Visibility.Collapsed;
        ExpandButton.Content = expanded ? "LESS" : "MORE";
        TitleFacts.Fill(Facts, torrent, extras, videos.Select(v => v.File));
        Starring.Text = extras?.Cast.Count > 0 ? "Starring " + string.Join(", ", extras.Cast.Take(3).Select(c => c.Name)) : "";
        Starring.Visibility = Starring.Text.Length == 0 ? Visibility.Collapsed : Visibility.Visible;

        var action = m.MainActionFor(torrent);
        PlayButton.IsEnabled = action != null && (videos.Count > 0 || m.UpNextFor(torrent) != null);
        PlayText.Text = action == null ? "Play" : action.Detail == null ? action.Title : $"{action.Title}  {action.Detail}";

        Reading.Visibility = videos.Count == 0 && Reading.Visibility == Visibility.Visible ? Visibility.Visible : Visibility.Collapsed;

        // Episodes
        var numbered = videos.Where(v => Release.EpisodeOf(v.File.Path) != null).ToList();
        var split = torrent.IsShow && numbered.Count > 0 && numbered.Count < videos.Count;
        var main = split ? numbered : videos;
        var seasons = main.Select(v => SeasonOf(v.File)).Distinct().OrderBy(s => s).ToList();
        if (torrent.IsShow && info.TmdbId is { } tid) foreach (var s in seasons.Where(s => s > 0)) _ = m.Extras.LoadSeason(tid, s);
        var upNext = m.UpNextFor(torrent);
        var upNextKey = upNext?.Source.Key;
        if (season == null || !seasons.Contains(season.Value))
            season = upNext != null && videos.FirstOrDefault(v => new MediaSource.TorrentItem(v.Torrent.Hash, v.File.Id).Key == upNextKey) is { } cur ? SeasonOf(cur.File) : seasons.FirstOrDefault();
        var shown = seasons.Count > 1 ? main.Where(v => SeasonOf(v.File) == season).ToList() : main;

        string Sig(IEnumerable<ReleaseFile> list) => string.Join("|", list.Select(v =>
        {
            var key = new MediaSource.TorrentItem(v.Torrent.Hash, v.File.Id);
            var (k, r) = m.WatchState(key);
            var n = Release.EpisodeOf(v.File.Path);
            var has = n is { } nn && m.Extras.Episode(info.TmdbId, nn.Season, nn.Episode) != null;
            return $"{key.Key}:{k}:{r?.UpdatedAt}:{has}:{key.Key == upNextKey}";
        })) + $"#{season}";
        var sig = Sig(shown) + "/" + Sig(split ? videos.Except(numbered) : Enumerable.Empty<ReleaseFile>());
        if (sig != shownEpisodes)
        {
            shownEpisodes = sig;
            settingSeasons = true;
            seasonBox.ItemsSource = seasons.Select(s => new SeasonOption(s)).ToList();
            seasonBox.SelectedIndex = Math.Max(0, seasons.IndexOf(season ?? 0));
            settingSeasons = false;
            UIElement[] header = seasons.Count > 1 ? new UIElement[] { seasonBox } : Array.Empty<UIElement>();
            episodes.SetHeading(torrent.IsShow ? "Episodes" : videos.Count > 1 ? "Videos" : "Video");
            episodes.Set(shown.Select(v => (UIElement)new EpisodeCard(v.Torrent, v.File, info.TmdbId,
                new MediaSource.TorrentItem(v.Torrent.Hash, v.File.Id).Key == upNextKey)), header);
            bonus.Set((split ? videos.Except(numbered) : Enumerable.Empty<ReleaseFile>())
                .Select(v => (UIElement)new EpisodeCard(v.Torrent, v.File, info.TmdbId, false)));
        }

        // Related, cast, info
        var xsig = $"{extras?.Related.Count}:{extras?.Cast.Count}:{videos.Count}";
        if (xsig != shownExtras)
        {
            shownExtras = xsig;
            related.Set((extras?.Related ?? new()).Select(r => (UIElement)new RelatedCard(r)));
            cast.Set((extras?.Cast ?? new()).Select(c => (UIElement)new CastCard(c)));
            BuildInfo(extras, videos);
        }
    }

    private void BuildInfo(TmdbExtras? extras, List<ReleaseFile> videos)
    {
        var info = torrent!.Info;
        InfoGrid.Children.Clear();
        InfoGrid.ColumnDefinitions.Clear();
        InfoGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        InfoGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

        var facts = new List<(string, string)>();
        void Add(string k, string? v) { if (!string.IsNullOrWhiteSpace(v)) facts.Add((k, v!)); }
        Add(torrent.IsShow ? "Created by" : "Directed by", extras == null ? null : string.Join(", ", extras.Creators));
        Add(torrent.IsShow ? "Network" : "Studio", extras == null ? null : string.Join(", ", extras.Studios));
        Add("Original title", info.OriginalTitle);
        Add("Languages", extras == null ? null : string.Join(", ", extras.SpokenLanguages));
        Add("Status", extras?.Status);

        var infoCard = new StackPanel { Spacing = 10 };
        infoCard.Children.Add(Ui.Text("Information", 18, Microsoft.UI.Text.FontWeights.Bold));
        foreach (var (k, v) in facts)
        {
            var row = new StackPanel { Spacing = 1 };
            row.Children.Add(Ui.Text(k, 11, Microsoft.UI.Text.FontWeights.SemiBold, 0.5, 1));
            row.Children.Add(Ui.Text(v, 13));
            infoCard.Children.Add(row);
        }
        if (facts.Count == 0) infoCard.Children.Add(Ui.Text("No more details yet.", 13, null, 0.5));
        InfoGrid.Children.Add(Card(infoCard, 0));

        var lib = new StackPanel { Spacing = 12 };
        lib.Children.Add(Ui.Text("In your library", 18, Microsoft.UI.Text.FontWeights.Bold));
        foreach (var r in App.Model.Releases(torrent))
        {
            var files = App.Model.Files(r);
            var row = new StackPanel { Spacing = 4 };
            row.Children.Add(Ui.Text(r.Title, 13, Microsoft.UI.Text.FontWeights.SemiBold, 1, 2));
            var size = files.Sum(f => f.Length);
            row.Children.Add(Ui.Text($"{files.Count} video{(files.Count == 1 ? "" : "s")} · {FormatSize(size)}", 12, null, 0.55, 1));
            var badges = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6 };
            foreach (var b in AppModel.BadgesOf(r, files)) badges.Children.Add(TitleFacts.Badge(b));
            if (badges.Children.Count > 0) row.Children.Add(badges);
            lib.Children.Add(row);
        }
        InfoGrid.Children.Add(Card(lib, 1));
    }

    private static string FormatSize(long bytes)
    {
        if (bytes < 1000) return $"{bytes} B";
        string[] units = { "KB", "MB", "GB", "TB" }; double v = bytes; var i = -1;
        while (v >= 1000 && i < 3) { v /= 1000; i++; }
        return v >= 100 ? $"{v:0} {units[i]}" : $"{v:0.0} {units[i]}";
    }

    private static Border Card(UIElement child, int column)
    {
        var b = new Border { Child = child, Style = (Style)Application.Current.Resources["CardBorder"], VerticalAlignment = VerticalAlignment.Top };
        Grid.SetColumn(b, column);
        return b;
    }

    private void Expand_Click(object sender, RoutedEventArgs e) { expanded = !expanded; Rebuild(); }

    private async void Play_Click(object sender, RoutedEventArgs e)
    {
        if (torrent != null && App.Model.MainActionFor(torrent) is { } a) await a.Run();
    }

    private async void Remove_Click(object sender, RoutedEventArgs e)
    {
        if (torrent == null) return;
        var dialog = new ContentDialog
        {
            XamlRoot = XamlRoot, Title = "Remove from TorrServer?", PrimaryButtonText = "Remove", CloseButtonText = "Cancel", DefaultButton = ContentDialogButton.Close,
            Content = $"“{torrent.Info.Title}” and its cached data are deleted from the server. Watch progress is kept.",
        };
        if (await dialog.ShowAsync() != ContentDialogResult.Primary) return;
        try { await App.Model.RemoveFromServer(torrent); App.Main.GoBack(); }
        catch (Exception ex) { App.Model.Message = ex.Message; }
    }
}
