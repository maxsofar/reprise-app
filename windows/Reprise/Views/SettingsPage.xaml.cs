using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Reprise.Core;

namespace Reprise.Views;

public sealed partial class SettingsPage : Page
{
    private readonly bool ready;

    public SettingsPage()
    {
        InitializeComponent();
        var s = App.Model.Settings;
        MpvPath.Text = s["mpv"];
        Audio.Text = s["audioLanguage"];
        Subtitles.Text = s["subtitleLanguage"];
        SyncAddress.Text = s["syncAddress"];
        SyncToken.Password = s["syncToken"];
        FolderUrl.Text = s["folderUrl"];
        FolderUser.Text = s["folderUser"];
        FolderPassword.Password = s["folderPassword"];
        SyncKind.SelectedIndex = App.Model.SyncKind switch { "server" => 1, "folder" => 2, _ => 0 };
        Form.Connected += () => App.Main.Reset(typeof(HomePage));
        About.Text = $"Reprise for Windows {typeof(App).Assembly.GetName().Version?.ToString(3)} · settings and progress in {Settings.AppDir}";
        ready = true;
        ShowFields();
        UpdateMpv();
        Loaded += (_, _) => { App.Model.Changed += OnChanged; ShowStatus(); };
        Unloaded += (_, _) => App.Model.Changed -= OnChanged;
    }

    private void OnChanged() => DispatcherQueue.TryEnqueue(ShowStatus);

    private void ShowStatus() => SyncStatus.Text = App.Model.SyncState switch
    {
        SyncState.Off => "Off: your place in each video stays on this PC.",
        SyncState.Syncing => "Syncing…",
        SyncState.Synced => "Synced.",
        SyncState.Failed f => $"Sync failed: {f.Message}",
        _ => "",
    };

    private void UpdateMpv()
    {
        var found = Mpv.Find(MpvPath.Text);
        MpvStatus.Text = found != null ? $"Using {found}" : "mpv isn't found. Install it, or choose its program file.";
    }

    private void MpvPath_Changed(object sender, TextChangedEventArgs e)
    {
        if (!ready) return;
        App.Model.Settings["mpv"] = MpvPath.Text.Trim();
        UpdateMpv();
    }

    private void Audio_Changed(object sender, TextChangedEventArgs e) { if (ready) App.Model.Settings["audioLanguage"] = Audio.Text.Trim(); }
    private void Subtitles_Changed(object sender, TextChangedEventArgs e) { if (ready) App.Model.Settings["subtitleLanguage"] = Subtitles.Text.Trim(); }

    private async void Browse_Click(object sender, RoutedEventArgs e)
    {
        var picker = new Windows.Storage.Pickers.FileOpenPicker();
        WinRT.Interop.InitializeWithWindow.Initialize(picker, App.Main.Handle);
        picker.FileTypeFilter.Add(".exe");
        if (await picker.PickSingleFileAsync() is { } file)
        {
            MpvPath.Text = file.Path;
            App.Model.Message = null;
        }
    }

    private string Kind => (SyncKind.SelectedItem as RadioButton)?.Tag as string ?? "off";

    private void ShowFields()
    {
        ServerFields.Visibility = Kind == "server" ? Visibility.Visible : Visibility.Collapsed;
        FolderFields.Visibility = Kind == "folder" ? Visibility.Visible : Visibility.Collapsed;
        SyncError.Visibility = Visibility.Collapsed;
    }

    private async void SyncKind_Changed(object sender, SelectionChangedEventArgs e)
    {
        if (!ready) return;
        ShowFields();
        if (Kind == "off" && App.Model.SyncKind != "off") await Run(App.Model.StopSync);
    }

    private Task Run(Func<Task> work) => RunAsync(work);

    private async Task RunAsync(Func<Task> work)
    {
        SyncError.Visibility = Visibility.Collapsed;
        try { await work(); }
        catch (Exception ex)
        {
            SyncError.Text = ex is TaskCanceledException ? "The server didn't answer in time." : ex.Message;
            SyncError.Visibility = Visibility.Visible;
        }
    }

    private async void SaveServer_Click(object sender, RoutedEventArgs e) => await Run(() => App.Model.SetSyncServer(SyncAddress.Text, SyncToken.Password));
    private async void SaveFolder_Click(object sender, RoutedEventArgs e) => await Run(() => App.Model.SetSyncFolder(FolderUrl.Text, FolderUser.Text, FolderPassword.Password));
}
