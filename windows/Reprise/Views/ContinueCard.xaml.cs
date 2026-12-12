using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;

namespace Reprise.Views;

public sealed partial class ContinueCard : UserControl
{
    public static readonly DependencyProperty ItemProperty =
        DependencyProperty.Register(nameof(Item), typeof(ContinueItem), typeof(ContinueCard), new PropertyMetadata(null, (d, _) => ((ContinueCard)d).Update()));

    public ContinueItem? Item { get => (ContinueItem?)GetValue(ItemProperty); set => SetValue(ItemProperty, value); }

    public ContinueCard()
    {
        InitializeComponent();
        Hover.Attach(this, 1.03f);
        PointerEntered += (_, _) => PlayBadge.Opacity = 1;
        PointerExited += (_, _) => PlayBadge.Opacity = 0;
        ProgressTrack.SizeChanged += (_, _) => Fill();
    }

    private void Update()
    {
        if (Item is not { } i) return;
        Art.Source = i.Art;
        TitleText.Text = i.Title;
        LineText.Text = i.Line;
        ProgressTrack.Visibility = i.HasProgress ? Visibility.Visible : Visibility.Collapsed;
        Fill();
    }

    private void Fill()
    {
        if (Item is { } i) ProgressFill.Width = Math.Max(4, ProgressTrack.ActualWidth * i.Fraction);
    }

    private async void Card_Tapped(object sender, TappedRoutedEventArgs e)
    {
        if (Item != null) await App.Model.Play(Item.Item);
    }

    private async void Remove_Click(object sender, RoutedEventArgs e)
    {
        if (Item != null) await App.Model.Forget(Item.Item);
    }
}
