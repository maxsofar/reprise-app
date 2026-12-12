using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using Reprise.Core;

namespace Reprise.Views;

public sealed partial class HomePage : Page
{
    private IReadOnlyList<Torrent>? shownTorrents;
    private string shownContinue = "";

    public HomePage()
    {
        InitializeComponent();
        Loaded += (_, _) => { App.Model.Changed += OnChanged; Rebuild(); };
        Unloaded += (_, _) => App.Model.Changed -= OnChanged;
    }

    private void OnChanged() => DispatcherQueue.TryEnqueue(Rebuild);

    private void Rebuild()
    {
        var m = App.Model;
        LoadingBar.Visibility = m.Loading ? Visibility.Visible : Visibility.Collapsed;
        LibraryTitle.Text = m.Torrents.Count == 0 && !m.Loading ? "Your library is empty" : "Library";

        if (!ReferenceEquals(shownTorrents, m.Torrents))
        {
            shownTorrents = m.Torrents;
            Library.ItemsSource = m.Torrents.Select(t => new PosterItem(t)).ToList();
        }

        // The row is rebuilt only when something in it changed, so it doesn't flicker while a video saves its place.
        var signature = string.Join("|", m.UpNext.Select(i => $"{i.Source.Key}:{i.Record.UpdatedAt}:{i.IsNextEpisode}"));
        if (signature != shownContinue || ContinueList.ItemsSource == null)
        {
            shownContinue = signature;
            ContinueList.ItemsSource = m.UpNext.Select(i => new ContinueItem(i, m.TorrentOf(i))).ToList();
        }
        ContinueSection.Visibility = m.UpNext.Count == 0 ? Visibility.Collapsed : Visibility.Visible;
    }
}
