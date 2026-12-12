using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;

namespace Reprise.Views;

public sealed partial class PosterCard : UserControl
{
    public static readonly DependencyProperty ItemProperty =
        DependencyProperty.Register(nameof(Item), typeof(PosterItem), typeof(PosterCard), new PropertyMetadata(null, (d, _) => ((PosterCard)d).Update()));

    public PosterItem? Item { get => (PosterItem?)GetValue(ItemProperty); set => SetValue(ItemProperty, value); }

    public PosterCard()
    {
        InitializeComponent();
        Hover.Attach(this);
        IsTabStop = true;
        UseSystemFocusVisuals = true;
        KeyDown += (_, e) => { if (e.Key is Windows.System.VirtualKey.Enter or Windows.System.VirtualKey.Space) Open(); };
    }

    private void Update()
    {
        if (Item is not { } i) return;
        Poster.Source = i.Poster;
        TitleText.Text = i.Title;
        YearText.Text = i.Year;
        YearText.Visibility = i.Year.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
        ToolTipService.SetToolTip(this, i.Title);
    }

    private void Card_Tapped(object sender, TappedRoutedEventArgs e) => Open();

    private void Open()
    {
        if (Item != null) App.Main.Navigate(typeof(TitlePage), Item.Torrent.Hash);
    }
}
