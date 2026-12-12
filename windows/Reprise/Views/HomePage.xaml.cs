using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Reprise.Core;

namespace Reprise.Views;

public sealed partial class HomePage : Page
{
    private IReadOnlyList<Torrent>? shownTorrents;
    private string shownContinue = "";
    private readonly Shelf continueShelf = new("Continue Watching");
    private readonly Shelf recentShelf = new("Recently Added");
    private readonly Shelf showsShelf = new("Shows");
    private readonly Shelf moviesShelf = new("Movies");

    public HomePage()
    {
        InitializeComponent();
        Shelves.Children.Add(continueShelf);
        Shelves.Children.Add(recentShelf);
        Shelves.Children.Add(showsShelf);
        Shelves.Children.Add(moviesShelf);
        Loaded += (_, _) => { App.Model.Changed += OnChanged; Rebuild(); };
        Unloaded += (_, _) => App.Model.Changed -= OnChanged;
    }

    private void OnChanged() => DispatcherQueue.TryEnqueue(Rebuild);

    private void Rebuild()
    {
        var m = App.Model;
        LoadingBar.Visibility = m.Loading ? Visibility.Visible : Visibility.Collapsed;
        EmptyState.Visibility = m.Torrents.Count == 0 && m.UpNext.Count == 0 && !m.Loading ? Visibility.Visible : Visibility.Collapsed;

        if (!ReferenceEquals(shownTorrents, m.Torrents))
        {
            shownTorrents = m.Torrents;
            var titles = m.Titles;
            recentShelf.Set(titles.Take(20).Select(Poster));
            showsShelf.Set(titles.Where(t => t.IsShow).Select(Poster));
            moviesShelf.Set(titles.Where(t => !t.IsShow).Select(Poster));
            shownContinue = "";
        }

        // The row is rebuilt only when something in it changed, so it doesn't flicker while a video saves its place.
        var signature = string.Join("|", m.UpNext.Select(i => $"{i.Source.Key}:{i.Record.UpdatedAt}:{i.IsNextEpisode}"));
        if (signature != shownContinue)
        {
            shownContinue = signature;
            continueShelf.Set(m.UpNext.Select(i => (UIElement)new ContinueCard { Item = new ContinueItem(i, m.TorrentOf(i)) }));
        }
        Hero.Update(m.Carousel);
    }

    private static UIElement Poster(Torrent t) => new PosterCard { Item = new PosterItem(t) };
}
