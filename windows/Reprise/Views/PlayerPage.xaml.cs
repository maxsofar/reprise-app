using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Reprise.Core;

namespace Reprise.Views;

/// <summary>The video plays here, inside the app: mpv draws into the area below the bar, and the bar's buttons steer it.</summary>
public sealed partial class PlayerPage : Page
{
    private PlayerSurface? surface;
    private MpvIpc? ipc;
    private readonly TaskCompletionSource<IntPtr> ready = new();

    public Task<IntPtr> SurfaceReady => ready.Task;
    public bool Fullscreen { get; private set; }

    public PlayerPage()
    {
        InitializeComponent();
        Loaded += (_, _) =>
        {
            try { surface = new PlayerSurface(App.Main.Handle); Place(); ready.TrySetResult(surface.Handle); }
            catch (Exception e) { ready.TrySetException(e); }
        };
        Unloaded += (_, _) => { surface?.Dispose(); surface = null; ipc?.Dispose(); };
    }

    public void SetTitle(string title) { TitleText.Text = title; MiniTitle.Text = title; }

    public void Attach(MpvIpc connection)
    {
        ipc = connection;
        connection.Message += name => DispatcherQueue.TryEnqueue(() =>
        {
            if (name == "reprise-fullscreen") { if (Mini) ToggleMini(); else ToggleFullscreen(); }
            else if (name == "reprise-escape") { if (Fullscreen) ToggleFullscreen(); else if (Mini) ToggleMini(); }
        });
    }

    private void Place()
    {
        if (surface == null || XamlRoot == null || !Surface.IsLoaded) return;
        var scale = XamlRoot.RasterizationScale;
        var p = Surface.TransformToVisual(null).TransformPoint(new Windows.Foundation.Point(0, 0));
        surface.Place((int)Math.Round(p.X * scale), (int)Math.Round(p.Y * scale), (int)Math.Round(Surface.ActualWidth * scale), (int)Math.Round(Surface.ActualHeight * scale));
    }

    private void Surface_SizeChanged(object sender, SizeChangedEventArgs e) => Place();

    private void ToggleFullscreen()
    {
        Fullscreen = !Fullscreen;
        Bar.Visibility = Fullscreen ? Visibility.Collapsed : Visibility.Visible;
        App.Main.SetFullscreen(Fullscreen);
        DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, Place);
    }

    private void Full_Click(object sender, RoutedEventArgs e) => ToggleFullscreen();

    public bool Mini { get; private set; }

    private void ToggleMini()
    {
        Mini = !Mini;
        Bar.Visibility = Mini ? Visibility.Collapsed : Visibility.Visible;
        MiniBar.Visibility = Mini ? Visibility.Visible : Visibility.Collapsed;
        App.Main.SetMini(Mini, MiniBar);
        DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, Place);
    }

    private void Mini_Click(object sender, RoutedEventArgs e) => ToggleMini();

    /// <summary>Esc leaves full screen or the mini window; it never stops the video.</summary>
    public void EscapePressed() { if (Fullscreen) ToggleFullscreen(); else if (Mini) ToggleMini(); }

    /// <summary>Leaving the player (by any Back): full screen and the mini window end, and the video stops.</summary>
    public void Leave()
    {
        if (Fullscreen) ToggleFullscreen();
        if (Mini) ToggleMini();
        App.Model.StopPlayback();
    }

    private void Back_Click(object sender, RoutedEventArgs e) => App.Main.GoBack();

    private async Task Pick(Button anchor, string type, string off)
    {
        if (ipc == null) return;
        var tracks = await ipc.Tracks(type);
        var flyout = new MenuFlyout();
        var prop = type == "audio" ? "aid" : "sid";
        foreach (var t in tracks)
        {
            var item = new ToggleMenuFlyoutItem { Text = t.Label, IsChecked = t.Selected };
            item.Click += async (_, _) => await ipc.Command("set_property", prop, t.Id);
            flyout.Items.Add(item);
        }
        if (type == "sub")
        {
            var none = new ToggleMenuFlyoutItem { Text = off, IsChecked = tracks.All(t => !t.Selected) };
            none.Click += async (_, _) => await ipc.Command("set_property", prop, "no");
            flyout.Items.Insert(0, none);
        }
        if (flyout.Items.Count == 0) flyout.Items.Add(new MenuFlyoutItem { Text = "None in this video", IsEnabled = false });
        flyout.ShowAt(anchor);
    }

    private async void Audio_Click(object sender, RoutedEventArgs e) => await Pick(AudioButton, "audio", "");
    private async void Subs_Click(object sender, RoutedEventArgs e) => await Pick(SubsButton, "sub", "Off");

    private async void Night_Click(object sender, RoutedEventArgs e)
    {
        if (ipc == null) return;
        await ipc.Command("set_property", "af", NightButton.IsChecked == true ? Mpv.NightFilter : "");
        App.Model.Settings["night"] = NightButton.IsChecked == true ? "1" : "";
    }

    public async Task ApplyNight()
    {
        if (App.Model.Settings["night"] != "1" || ipc == null) return;
        NightButton.IsChecked = true;
        await ipc.Command("set_property", "af", Mpv.NightFilter);
    }
}
