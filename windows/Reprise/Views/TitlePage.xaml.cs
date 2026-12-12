using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using Reprise.Core;

namespace Reprise.Views;

public sealed partial class TitlePage : Page
{
    private Torrent? torrent;
    private string shown = "";

    public TitlePage()
    {
        InitializeComponent();
        Loaded += (_, _) => App.Model.Changed += OnChanged;
        Unloaded += (_, _) => App.Model.Changed -= OnChanged;
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        torrent = App.Model.Torrents.FirstOrDefault(t => t.Hash == (string)e.Parameter);
        if (torrent == null) { App.Main.GoBack(); return; }
        var info = torrent.Info;
        TitleText.Text = info.Title;
        var meta = new List<string>();
        if (info.Year is { } y) meta.Add(y.ToString());
        if (info.OriginalTitle != null) meta.Add(info.OriginalTitle);
        if (info.Rating is { } r) meta.Add($"★ {r:0.0}");
        if (info.IsSeries && info.Seasons is { } s) meta.Add(s == 1 ? "1 season" : $"{s} seasons");
        MetaText.Text = string.Join(" · ", meta);
        MetaText.Visibility = meta.Count == 0 ? Visibility.Collapsed : Visibility.Visible;
        Overview.Text = info.Overview ?? "";
        Overview.Visibility = info.Overview == null ? Visibility.Collapsed : Visibility.Visible;
        // A wide backdrop when there is one; else the poster, which is soft that big but better than nothing.
        Backdrop.Source = Pic.Of(info.BackdropUrl ?? info.PosterUrl, 1600);
        Rebuild();
        Reading.IsActive = ReadingText.Visibility == Visibility.Visible;
        await App.Model.LoadFiles(torrent);
        Reading.IsActive = false;
        Rebuild();
    }

    private void OnChanged() => DispatcherQueue.TryEnqueue(Rebuild);

    private void Rebuild()
    {
        if (torrent == null) return;
        var m = App.Model;
        var files = m.Files(torrent);
        ReadingText.Visibility = files.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        ReadingText.Text = Reading.IsActive || files.Count == 0 && m.Message == null ? "Getting the file list…" : "No video files in this torrent.";
        var items = files.Select(f => new FileItem(f, m.Record(new MediaSource.TorrentItem(torrent.Hash, f.Id)), torrent)).ToList();
        FilesTitle.Text = torrent.IsShow ? "Episodes" : items.Count > 1 ? "Files" : "File";
        FilesTitle.Visibility = items.Count == 0 ? Visibility.Collapsed : Visibility.Visible;
        var signature = string.Join("|", items.Select(i => $"{i.File.Id}:{i.State}"));
        if (signature != shown)
        {
            shown = signature;
            FileList.ItemsSource = items;
        }

        var current = m.UpNext.FirstOrDefault(u => u.Source is MediaSource.TorrentItem s && s.Hash.ToLowerInvariant() == torrent.Hash);
        PlayButton.IsEnabled = current != null || files.Count > 0;
        if (current == null)
        {
            PlayText.Text = "Play";
            PlayHint.Text = "";
        }
        else if (current.IsNextEpisode)
        {
            PlayText.Text = "Play next";
            PlayHint.Text = TitleInfo.EpisodeLabel(current.FileName) ?? current.FileName;
        }
        else
        {
            PlayText.Text = "Resume";
            PlayHint.Text = string.Join(" · ", new[] { TitleInfo.EpisodeLabel(current.FileName), $"{Format.Time(current.Record.Position)} of {Format.Time(current.Record.Duration)}" }.Where(s => s != null));
        }
    }

    private async void Play_Click(object sender, RoutedEventArgs e)
    {
        if (torrent == null) return;
        var m = App.Model;
        var current = m.UpNext.FirstOrDefault(u => u.Source is MediaSource.TorrentItem s && s.Hash.ToLowerInvariant() == torrent.Hash);
        if (current != null) await m.Play(current);
        else if (m.Files(torrent).FirstOrDefault() is { } first) m.Play(torrent, first);
    }
}
