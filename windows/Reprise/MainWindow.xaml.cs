using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Navigation;
using Reprise.Views;
using Windows.Graphics;

namespace Reprise;

public sealed partial class MainWindow : Window
{
    public IntPtr Handle { get; }
    private bool syncingSelection;

    public MainWindow()
    {
        try { InitializeComponent(); }
        catch (Exception ex) { System.IO.File.AppendAllText(System.IO.Path.Combine(Core.Settings.AppDir, "crash.log"), "init: " + ex + "\n"); throw; }
        Handle = WinRT.Interop.WindowNative.GetWindowHandle(this);
        Title = "Reprise";
        ExtendsContentIntoTitleBar = true;
        SetTitleBar(AppTitleBar);
        AppWindow.TitleBar.PreferredTheme = TitleBarTheme.Dark;
        AppWindow.SetIcon(System.IO.Path.Combine(AppContext.BaseDirectory, "Assets", "Reprise.ico"));
        AppWindow.Resize(new SizeInt32(1360, 860));

        Closed += (_, _) => App.Model.Close();
        ContentFrame.Navigated += Frame_Navigated;
        var escape = new KeyboardAccelerator { Key = Windows.System.VirtualKey.Escape };
        escape.Invoked += (_, e) => { if (ContentFrame.Content is PlayerPage p) p.EscapePressed(); else GoBack(); e.Handled = true; };
        Root.KeyboardAccelerators.Add(escape);
        var mouseBack = new KeyboardAccelerator { Key = Windows.System.VirtualKey.GoBack };
        mouseBack.Invoked += (_, e) => { GoBack(); e.Handled = true; };
        Root.KeyboardAccelerators.Add(mouseBack);

        App.Model.Changed += () => DispatcherQueue.TryEnqueue(Sync);
        ContentFrame.Navigate(App.Model.Config == null ? typeof(SetupPage) : typeof(HomePage));
        ContentFrame.BackStack.Clear();
        Sync();
    }

    private string? shownMessage;

    private void Sync()
    {
        var m = App.Model;
        if (m.Message != shownMessage)
        {
            shownMessage = m.Message;
            Banner.Message = m.Message ?? "";
            Banner.IsOpen = m.Message != null;
        }
        PlayingText.Text = m.Playing == null ? "" : $"Playing in mpv: {m.Playing}";
        PlayingText.Visibility = m.Playing == null ? Visibility.Collapsed : Visibility.Visible;
        RefreshButton.IsEnabled = !m.Loading && m.Config != null;
    }

    private void Frame_Navigated(object sender, NavigationEventArgs e)
    {
        var setup = e.SourcePageType == typeof(SetupPage) || e.SourcePageType == typeof(PlayerPage);
        Nav.IsPaneVisible = !setup;
        SearchBox.Visibility = setup ? Visibility.Collapsed : Visibility.Visible;
        AppTitleBar.IsBackButtonVisible = ContentFrame.CanGoBack;
        syncingSelection = true;
        Nav.SelectedItem = e.SourcePageType == typeof(HomePage) ? Nav.MenuItems[0]
            : e.SourcePageType == typeof(BrowsePage) ? Nav.MenuItems[(string?)e.Parameter == "movies" ? 2 : 1]
            : e.SourcePageType == typeof(SettingsPage) ? Nav.SettingsItem
            : null;
        syncingSelection = false;
    }

    private void Nav_SelectionChanged(NavigationView sender, NavigationViewSelectionChangedEventArgs args)
    {
        if (syncingSelection) return;
        if (args.IsSettingsSelected) { if (ContentFrame.Content is not SettingsPage) Navigate(typeof(SettingsPage)); return; }
        switch ((args.SelectedItem as NavigationViewItem)?.Tag as string)
        {
            case "home" when ContentFrame.Content is not HomePage: Navigate(typeof(HomePage)); break;
            case "shows": Navigate(typeof(BrowsePage), "shows"); break;
            case "movies": Navigate(typeof(BrowsePage), "movies"); break;
        }
    }

    public async Task<PlayerPage> OpenPlayer(string title)
    {
        if (ContentFrame.Content is not PlayerPage) ContentFrame.Navigate(typeof(PlayerPage));
        var page = (PlayerPage)ContentFrame.Content;
        page.SetTitle(title);
        await page.SurfaceReady;
        return page;
    }

    /// <summary>The video ended or stopped: leave the player if it's still showing.</summary>
    public void ClosePlayer()
    {
        if (ContentFrame.Content is PlayerPage { Fullscreen: true } page) SetFullscreen(false);
        if (ContentFrame.Content is PlayerPage) GoBack();
    }

    private Windows.Graphics.SizeInt32 sizeBeforeMini;

    /// <summary>A small borderless window that stays on top of the others, with the video in it (Windows' picture-in-picture). <paramref name="dragBar"/> moves it.</summary>
    public void SetMini(bool on, UIElement? dragBar = null)
    {
        if (on) sizeBeforeMini = AppWindow.Size;
        if (on)
        {
            var p = OverlappedPresenter.Create();
            p.IsAlwaysOnTop = true;
            p.SetBorderAndTitleBar(false, false); // no frame and no title bar, like Edge's picture-in-picture
            AppWindow.SetPresenter(p);
            AppWindow.Resize(new SizeInt32(560, 330));
            if (dragBar != null) SetTitleBar(dragBar);
        }
        else
        {
            AppWindow.SetPresenter(AppWindowPresenterKind.Default);
            SetTitleBar(AppTitleBar);
            if (sizeBeforeMini.Width > 0) AppWindow.Resize(sizeBeforeMini);
        }
        AppTitleBar.Visibility = on ? Visibility.Collapsed : Visibility.Visible;
        Nav.IsPaneVisible = !on;
        Root.RowDefinitions[0].Height = new GridLength(on ? 0 : 48);
    }

    public void SetFullscreen(bool on)
    {
        AppWindow.SetPresenter(on ? AppWindowPresenterKind.FullScreen : AppWindowPresenterKind.Default);
        AppTitleBar.Visibility = on ? Visibility.Collapsed : Visibility.Visible;
        Nav.IsPaneVisible = !on;
        Root.RowDefinitions[0].Height = new GridLength(on ? 0 : 48);
    }

    public void Navigate(Type page, object? parameter = null) => ContentFrame.Navigate(page, parameter);

    /// <summary>The first screen, with nothing behind it to go back to.</summary>
    public void Reset(Type page)
    {
        ContentFrame.Navigate(page);
        ContentFrame.BackStack.Clear();
        AppTitleBar.IsBackButtonVisible = false;
    }

    public void GoBack()
    {
        if (ContentFrame.Content is PlayerPage player) player.Leave();
        if (ContentFrame.CanGoBack) ContentFrame.GoBack();
    }


    private void AppTitleBar_BackRequested(TitleBar sender, object args) => GoBack();
    private void AppTitleBar_PaneToggle(TitleBar sender, object args) => Nav.IsPaneOpen = !Nav.IsPaneOpen;
    private void Banner_Closed(InfoBar sender, object args) { App.Model.Message = null; shownMessage = null; }
    private async void Refresh_Click(object sender, RoutedEventArgs e) => await App.Model.Refresh();

    private void Search_TextChanged(AutoSuggestBox sender, AutoSuggestBoxTextChangedEventArgs args)
    {
        if (args.Reason != AutoSuggestionBoxTextChangeReason.UserInput) return;
        if (ContentFrame.Content is SearchPage page) page.Query = sender.Text;
        else if (sender.Text.Trim().Length > 0) Navigate(typeof(SearchPage), sender.Text);
    }

    private void Search_Submitted(AutoSuggestBox sender, AutoSuggestBoxQuerySubmittedEventArgs args)
    {
        if (ContentFrame.Content is SearchPage page) page.Query = args.QueryText;
        else Navigate(typeof(SearchPage), args.QueryText);
    }
}
