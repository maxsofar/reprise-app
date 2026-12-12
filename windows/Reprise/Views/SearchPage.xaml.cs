using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;

namespace Reprise.Views;

public sealed partial class SearchPage : Page
{
    private string query = "";

    public SearchPage() => InitializeComponent();

    public string Query
    {
        get => query;
        set
        {
            query = value;
            var found = App.Model.Search(value).Select(t => new PosterItem(t)).ToList();
            Grid.ItemsSource = found;
            Heading.Text = value.Trim().Length == 0 ? "Search" : $"Results for “{value.Trim()}”";
            Empty.Text = "Find shows and movies by title, original title or release name.";
            Empty.Visibility = found.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
            if (found.Count == 0 && value.Trim().Length > 0) Empty.Text = $"No results for “{value.Trim()}”.";
        }
    }

    protected override void OnNavigatedTo(NavigationEventArgs e) => Query = e.Parameter as string ?? "";
}
