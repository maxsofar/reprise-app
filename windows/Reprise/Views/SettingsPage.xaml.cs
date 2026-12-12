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
        Fill(AudioList, s["audioLanguage"], "Automatic");
        Fill(SubsList, s["subtitleLanguage"], "Off");
        External.IsChecked = s["externalPlayer"] == "1";
        SyncAddress.Text = s["syncAddress"];
        SyncToken.Password = s["syncToken"];
        FolderUrl.Text = s["folderUrl"];
        FolderUser.Text = s["folderUser"];
        FolderPassword.Password = s["folderPassword"];
        SyncKind.SelectedIndex = App.Model.SyncKind switch { "server" => 1, "folder" => 2, "drive" => 3, _ => 0 };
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
        DriveFields.Visibility = Kind == "drive" ? Visibility.Visible : Visibility.Collapsed;
        // Like the Mac app: with no address yet, look for the sync service on the network by itself.
        if (Kind == "server" && !syncScanned && SyncAddress.Text.Trim().Length == 0) { syncScanned = true; _ = ScanSyncServers(true); }
        ShowDrive();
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


    private static readonly string[] LanguageCodes = { "en", "ru", "uk", "be", "kk", "de", "fr", "es", "it", "pt", "pl", "cs", "nl", "sv", "fi", "tr", "he", "ar", "ja", "ko", "zh", "hi" };

    private sealed record Choice(string Code, string Name) { public override string ToString() => Name; }

    private static string LanguageName(string code)
    {
        try { var n = System.Globalization.CultureInfo.GetCultureInfo(code).DisplayName; return char.ToUpper(n[0]) + n[1..]; } catch { return code; }
    }

    private static void Fill(ListView list, string current, string none)
    {
        var items = new List<Choice> { new("", none) };
        items.AddRange(LanguageCodes.Select(c => new Choice(c, LanguageName(c))));
        list.ItemsSource = items;
        list.SelectedItem = items.FirstOrDefault(i => i.Code == current.Trim().ToLowerInvariant()) ?? items[0];
        if (list.SelectedItem != null) list.ScrollIntoView(list.SelectedItem, ScrollIntoViewAlignment.Leading);
    }

    private void AudioList_Changed(object sender, SelectionChangedEventArgs e) { if (ready && AudioList.SelectedItem is Choice c) App.Model.Settings["audioLanguage"] = c.Code; }
    private void SubsList_Changed(object sender, SelectionChangedEventArgs e) { if (ready && SubsList.SelectedItem is Choice c) App.Model.Settings["subtitleLanguage"] = c.Code; }

    private bool syncScanned;

    private async Task ScanSyncServers(bool quiet)
    {
        SyncScan.IsEnabled = false; SyncBusy.IsActive = true; SyncFound.Children.Clear();
        var any = false;
        try
        {
            await Task.Run(() => ServerDiscovery.ScanSync(a => DispatcherQueue.TryEnqueue(() =>
            {
                any = true;
                var link = new HyperlinkButton { Content = a, Padding = new Thickness(0, 2, 0, 2) };
                link.Click += (_, _) => { SyncAddress.Text = a; };
                SyncFound.Children.Add(link);
                // A single hit on an empty field is just filled in.
                if (SyncAddress.Text.Trim().Length == 0 && SyncFound.Children.Count == 1) SyncAddress.Text = a;
            })));
            if (!any && !quiet) { SyncError.Text = "No sync server found on this network. Type its address instead."; SyncError.Visibility = Visibility.Visible; }
        }
        finally { SyncBusy.IsActive = false; SyncScan.IsEnabled = true; }
    }

    private async void SyncScan_Click(object sender, RoutedEventArgs e) { SyncError.Visibility = Visibility.Collapsed; await ScanSyncServers(false); }
    private void External_Click(object sender, RoutedEventArgs e) => App.Model.Settings["externalPlayer"] = External.IsChecked == true ? "1" : "";

    private CancellationTokenSource? driveWait;

    private void ShowDrive()
    {
        var m = App.Model;
        var signedIn = m.SyncKind == "drive";
        DriveSignOut.Visibility = signedIn ? Visibility.Visible : Visibility.Collapsed;
        DriveSignIn.Visibility = signedIn ? Visibility.Collapsed : Visibility.Visible;
        DriveSignIn.IsEnabled = m.Google.Configured && driveWait == null;
        DriveStatus.Text = !m.Google.Configured ? "This build has no Google sign-in keys, so Google Drive isn't available. Use a build made with them."
            : signedIn ? "Signed in" + (m.Settings["driveEmail"].Length > 0 ? " as " + m.Settings["driveEmail"] : "") + ". Your place syncs through the “Reprise Sync” folder in your Drive."
            : "Sign in to sync your place through a “Reprise Sync” folder in your Google Drive. The app sees only files it makes itself.";
    }

    private async void DriveSignIn_Click(object sender, RoutedEventArgs e)
    {
        SyncError.Visibility = Visibility.Collapsed;
        driveWait = new CancellationTokenSource();
        var cts = driveWait;
        DriveSignIn.IsEnabled = false;
        try
        {
            var code = await App.Model.Google.Start();
            DriveCode.Text = code.UserCode;
            DriveCodeBox.Visibility = Visibility.Visible;
            await Windows.System.Launcher.LaunchUriAsync(new Uri(code.Url));
            await App.Model.FinishDrive(code, cts.Token);
        }
        catch (OperationCanceledException) { }
        catch (Exception ex) { SyncError.Text = ex.Message; SyncError.Visibility = Visibility.Visible; }
        finally { driveWait = null; DriveCodeBox.Visibility = Visibility.Collapsed; ShowDrive(); ShowStatus(); }
    }

    private async void DriveSignOut_Click(object sender, RoutedEventArgs e)
    {
        await Run(App.Model.SignOutDrive);
        SyncKind.SelectedIndex = 0;
        ShowDrive();
    }
}
