using Microsoft.UI;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Reprise.Views;
using Windows.Graphics;

namespace Reprise;

public sealed partial class MainWindow : Window
{
    public IntPtr Handle { get; }

    public MainWindow()
    {
        try { InitializeComponent(); } catch (Exception ex) { System.IO.File.AppendAllText(System.IO.Path.Combine(Core.Settings.AppDir, "crash.log"), "init: " + ex + "\n"); throw; }
        Handle = WinRT.Interop.WindowNative.GetWindowHandle(this);
        Title = "Reprise";
        ExtendsContentIntoTitleBar = true;
        SetTitleBar(AppTitleBar);
        AppWindow.TitleBar.PreferredTheme = TitleBarTheme.Dark;
        AppWindow.SetIcon(System.IO.Path.Combine(AppContext.BaseDirectory, "Assets", "Reprise.ico"));
        AppWindow.Resize(new SizeInt32(1280, 840));

        Closed += (_, _) => App.Model.Close();
        ContentFrame.Navigated += (_, _) => AppTitleBar.IsBackButtonVisible = ContentFrame.CanGoBack;
        var escape = new KeyboardAccelerator { Key = Windows.System.VirtualKey.Escape };
        escape.Invoked += (_, e) => { GoBack(); e.Handled = true; };
        Root.KeyboardAccelerators.Add(escape);
        var mouseBack = new KeyboardAccelerator { Key = Windows.System.VirtualKey.GoBack };
        mouseBack.Invoked += (_, e) => { GoBack(); e.Handled = true; };
        Root.KeyboardAccelerators.Add(mouseBack);

        App.Model.Changed += () => DispatcherQueue.TryEnqueue(Sync);
        ContentFrame.Navigate(App.Model.Config == null ? typeof(SetupPage) : typeof(HomePage));
        ContentFrame.BackStack.Clear();
        AppTitleBar.IsBackButtonVisible = false;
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
        if (ContentFrame.CanGoBack) ContentFrame.GoBack();
    }

    private void AppTitleBar_BackRequested(TitleBar sender, object args) => GoBack();

    private void Banner_Closed(InfoBar sender, object args) { App.Model.Message = null; shownMessage = null; }

    private async void Refresh_Click(object sender, RoutedEventArgs e) => await App.Model.Refresh();

    private void Settings_Click(object sender, RoutedEventArgs e)
    {
        if (ContentFrame.Content is not SettingsPage) Navigate(typeof(SettingsPage));
    }
}

