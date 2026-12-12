using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;

namespace Reprise.Views;

/// <summary>Cards light up under the pointer the way Windows 11 list items do: a soft fill and a hairline, no zoom.</summary>
public static class Hover
{
    public static void Attach(FrameworkElement element, float scale = 1f)
    {
        if (element is not UserControl { Content: StackPanel panel }) return;
        panel.CornerRadius = new CornerRadius(8);
        panel.Padding = new Thickness(6);
        void On() { panel.Background = (Brush)Application.Current.Resources["CardBackgroundFillColorDefaultBrush"]; }
        void Off() { panel.Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent); }
        element.PointerEntered += (_, _) => On();
        element.PointerExited += (_, _) => Off();
        element.PointerCanceled += (_, _) => Off();
        Off();
    }
}

