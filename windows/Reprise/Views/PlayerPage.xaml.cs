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
        StartControls();
        Loaded += (_, _) =>
        {
            try { surface = new PlayerSurface(App.Main.Handle); Place(); ready.TrySetResult(surface.Handle); }
            catch (Exception e) { ready.TrySetException(e); }
        };
        Unloaded += (_, _) => { surface?.Dispose(); surface = null; ipc?.Dispose(); };
    }

    public void SetTitle(string title) => TitleText.Text = title;

    public void Attach(MpvIpc connection)
    {
        ipc = connection;
        _ = SyncOsc();
        connection.Message += name => DispatcherQueue.TryEnqueue(() =>
        {
            if (name == "reprise-fullscreen") { if (Mini) ToggleMini(); else ToggleFullscreen(); }
            else if (name == "reprise-escape") { if (Fullscreen) ToggleFullscreen(); else if (Mini) ToggleMini(); }
            else if (name == "reprise-down" && Mini) DragWindow();
            else if (name == "reprise-up" && !Mini) _ = TogglePause();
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
        _ = SyncOsc();
        DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, Place);
    }

    private void Full_Click(object sender, RoutedEventArgs e) => ToggleFullscreen();

    public bool Mini { get; private set; }

    private void ToggleMini()
    {
        Mini = !Mini;
        Bar.Visibility = Mini ? Visibility.Collapsed : Visibility.Visible;
        MiniRestore.Visibility = MiniClose.Visibility = Mini ? Visibility.Visible : Visibility.Collapsed;
        App.Main.SetMini(Mini);
        _ = SyncOsc();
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

    // Controls under the video

    private readonly Microsoft.UI.Xaml.DispatcherTimer ticker = new() { Interval = TimeSpan.FromMilliseconds(500) };
    private bool seeking, settingControls;

    private void StartControls()
    {
        ticker.Tick += async (_, _) => { AutoHide(); await Poll(); };
        ticker.Start();
        Seek.AddHandler(UIElement.PointerPressedEvent, new Microsoft.UI.Xaml.Input.PointerEventHandler((_, _) => seeking = true), true);
        Seek.AddHandler(UIElement.PointerReleasedEvent, new Microsoft.UI.Xaml.Input.PointerEventHandler(async (_, _) =>
        {
            seeking = false;
            if (ipc != null) await ipc.Command("seek", Seek.Value, "absolute");
        }), true);
        Seek.AddHandler(UIElement.PointerCaptureLostEvent, new Microsoft.UI.Xaml.Input.PointerEventHandler((_, _) => seeking = false), true);
        Unloaded += (_, _) => ticker.Stop();
    }

    private static string Clock(double seconds)
    {
        var t = TimeSpan.FromSeconds(Math.Max(0, seconds));
        return t.TotalHours >= 1 ? $"{(int)t.TotalHours}:{t.Minutes:00}:{t.Seconds:00}" : $"{t.Minutes}:{t.Seconds:00}";
    }

    private async Task Poll()
    {
        if (ipc == null) return;
        var pos = await ipc.Command("get_property", "time-pos");
        var dur = await ipc.Command("get_property", "duration");
        var paused = await ipc.Command("get_property", "pause");
        var vol = await ipc.Command("get_property", "volume");
        var mute = await ipc.Command("get_property", "mute");
        settingControls = true;
        try
        {
            if (dur != null) { var d = dur.GetValue<double>(); Seek.Maximum = Math.Max(1, d); Total.Text = Clock(d); }
            if (pos != null && !seeking) { var p = pos.GetValue<double>(); Seek.Value = p; Elapsed.Text = Clock(p); }
            if (paused != null) PlayIcon.Glyph = paused.GetValue<bool>() ? "\uE768" : "\uE769";
            if (vol != null) Volume.Value = vol.GetValue<double>();
            VolumeIcon.Glyph = mute?.GetValue<bool>() == true || Volume.Value == 0 ? "\uE74F" : "\uE767";
        }
        catch { }
        finally { settingControls = false; }
    }


    [System.Runtime.InteropServices.DllImport("user32.dll")] private static extern IntPtr SendMessageW(IntPtr h, uint msg, IntPtr w, IntPtr l);

    /// <summary>In the mini window the video itself is the handle: press and drag moves the window, a plain click pauses.</summary>
    private void DragWindow()
    {
        GetCursorPos(out var before);
        SendMessageW(App.Main.Handle, 0x00A1 /* WM_NCLBUTTONDOWN */, (IntPtr)2 /* HTCAPTION */, IntPtr.Zero);
        GetCursorPos(out var after);
        if (before == after) _ = TogglePause();
    }

    private async Task TogglePause() { if (ipc != null) { await ipc.Command("cycle", "pause"); await Poll(); } }
    private async void Back10_Click(object sender, RoutedEventArgs e) { if (ipc != null) { await ipc.Command("seek", -10); await Poll(); } }
    private async void Fwd10_Click(object sender, RoutedEventArgs e) { if (ipc != null) { await ipc.Command("seek", 10); await Poll(); } }
    private async void PlayPause_Click(object sender, RoutedEventArgs e) { if (ipc != null) { await ipc.Command("cycle", "pause"); await Poll(); } }
    private async void Mute_Click(object sender, RoutedEventArgs e) { if (ipc != null) { await ipc.Command("cycle", "mute"); await Poll(); } }
    private async void Volume_Changed(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e)
    {
        if (!settingControls && ipc != null) await ipc.Command("set_property", "volume", e.NewValue);
    }

    [System.Runtime.InteropServices.DllImport("user32.dll")] private static extern bool GetCursorPos(out System.Drawing.Point p);
    private System.Drawing.Point lastCursor;
    private DateTime lastMove = DateTime.UtcNow;

    /// <summary>The bar is always there in the window; in full screen and the mini window it shows when the mouse moves and hides after a few seconds.</summary>
    private void AutoHide()
    {
        if (!Fullscreen && !Mini) { Controls.Visibility = Visibility.Visible; return; }
        GetCursorPos(out var p);
        if (p != lastCursor) { lastCursor = p; lastMove = DateTime.UtcNow; }
        var show = seeking || DateTime.UtcNow - lastMove < TimeSpan.FromSeconds(3);
        if ((Controls.Visibility == Visibility.Visible) != show) Controls.Visibility = show ? Visibility.Visible : Visibility.Collapsed;
    }

    private async Task SyncOsc()
    {
        lastMove = DateTime.UtcNow;
        Controls.Visibility = Visibility.Visible;
        // mpv's own on-screen controls stay off: this bar does that job.
        if (ipc != null) await ipc.Command("script-message", "osc-visibility", "never");
    }
}
