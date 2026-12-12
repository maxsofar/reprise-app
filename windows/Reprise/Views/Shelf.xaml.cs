using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace Reprise.Views;

/// <summary>A titled row of cards that scrolls sideways, with arrows under the pointer.</summary>
public sealed partial class Shelf : UserControl
{
    private bool hovering;

    public Shelf(string title)
    {
        InitializeComponent();
        Heading.Text = title;
        Host.PointerEntered += (_, _) => { hovering = true; UpdateArrows(); };
        Host.PointerExited += (_, _) => { hovering = false; UpdateArrows(); };
        Scroller.SizeChanged += (_, _) => UpdateArrows();
    }

    public void SetHeading(string text) => Heading.Text = text;

    public void Set(IEnumerable<UIElement> cards, params UIElement[] headerExtras)
    {
        Items.Children.Clear();
        foreach (var c in cards) Items.Children.Add(c);
        HeaderSlot.Children.Clear();
        foreach (var h in headerExtras) HeaderSlot.Children.Add(h);
        Visibility = Items.Children.Count == 0 ? Visibility.Collapsed : Visibility.Visible;
    }

    private void UpdateArrows()
    {
        var canLeft = hovering && Scroller.HorizontalOffset > 4;
        var canRight = hovering && Scroller.HorizontalOffset < Scroller.ScrollableWidth - 4;
        LeftButton.Visibility = canLeft ? Visibility.Visible : Visibility.Collapsed;
        RightButton.Visibility = canRight ? Visibility.Visible : Visibility.Collapsed;
        LeftButton.Opacity = canLeft ? 1 : 0;
        RightButton.Opacity = canRight ? 1 : 0;
    }

    private void Scroller_ViewChanged(object? sender, ScrollViewerViewChangedEventArgs e) => UpdateArrows();
    private void Left_Click(object sender, RoutedEventArgs e) => Scroller.ChangeView(Math.Max(0, Scroller.HorizontalOffset - Scroller.ViewportWidth * 0.8), null, null);
    private void Right_Click(object sender, RoutedEventArgs e) => Scroller.ChangeView(Scroller.HorizontalOffset + Scroller.ViewportWidth * 0.8, null, null);
}
