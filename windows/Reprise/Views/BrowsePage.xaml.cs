using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using Reprise.Core;

namespace Reprise.Views;

/// <summary>All the shows, or all the movies.</summary>
public sealed partial class BrowsePage : Page
{
    private bool movies;
    private IReadOnlyList<Torrent>? shown;

    public BrowsePage()
    {
        InitializeComponent();
        Loaded += (_, _) => { App.Model.Changed += OnChanged; Rebuild(); };
        Unloaded += (_, _) => App.Model.Changed -= OnChanged;
    }

    protected override void OnNavigatedTo(NavigationEventArgs e)
    {
        movies = (string?)e.Parameter == "movies";
        Heading.Text = movies ? "Movies" : "Shows";
        shown = null;
        Rebuild();
    }

    private void OnChanged() => DispatcherQueue.TryEnqueue(Rebuild);

    private void Rebuild()
    {
        var m = App.Model;
        if (ReferenceEquals(shown, m.Torrents)) return;
        shown = m.Torrents;
        var items = (movies ? m.Movies : m.Shows).Select(t => new PosterItem(t)).ToList();
        Grid.ItemsSource = items;
        Count.Text = items.Count.ToString();
        Empty.Text = movies ? "No movies in the library yet." : "No shows in the library yet.";
        Empty.Visibility = items.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
    }
}
