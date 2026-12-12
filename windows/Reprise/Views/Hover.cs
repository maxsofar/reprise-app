using System.Numerics;
using Microsoft.UI.Xaml;

namespace Reprise.Views;

/// <summary>Cards grow a little under the pointer, as they do on the Mac and the TV.</summary>
public static class Hover
{
    public static void Attach(FrameworkElement element, float scale = 1.035f)
    {
        element.ScaleTransition = new Vector3Transition { Duration = TimeSpan.FromMilliseconds(160) };
        element.SizeChanged += (_, _) => element.CenterPoint = new Vector3((float)element.ActualWidth / 2, (float)element.ActualHeight / 2, 0);
        element.PointerEntered += (_, _) => element.Scale = new Vector3(scale, scale, 1);
        element.PointerExited += (_, _) => element.Scale = Vector3.One;
        element.PointerCanceled += (_, _) => element.Scale = Vector3.One;
    }
}
