using System.Collections.ObjectModel;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Reprise.Core;

namespace Reprise.Views;

public sealed partial class ServerForm : UserControl
{
    private readonly ObservableCollection<string> found = new();
    public event Action? Connected;

    public ServerForm()
    {
        InitializeComponent();
        var s = App.Model.Settings;
        Address.Text = s["server"];
        User.Text = s["username"];
        Password.Password = s["password"];
        Found.ItemsSource = found;
    }

    private async void Connect_Click(object sender, RoutedEventArgs e)
    {
        Error.Visibility = Visibility.Collapsed;
        ConnectButton.IsEnabled = false;
        ConnectButton.Content = "Connecting…";
        try
        {
            await App.Model.SetServer(Address.Text, User.Text, Password.Password);
            Connected?.Invoke();
        }
        catch (Exception ex)
        {
            Error.Text = ex is TaskCanceledException ? "The server didn't answer in time." : ex.Message;
            Error.Visibility = Visibility.Visible;
        }
        finally
        {
            ConnectButton.IsEnabled = true;
            ConnectButton.Content = "Connect";
        }
    }

    private async void Scan_Click(object sender, RoutedEventArgs e)
    {
        ScanButton.IsEnabled = false;
        ScanButton.Content = "Searching…";
        Busy.IsActive = true;
        found.Clear();
        var queue = DispatcherQueue;
        try
        {
            await Task.Run(() => ServerDiscovery.Scan(a => queue.TryEnqueue(() => found.Add(a))));
            if (found.Count == 0)
            {
                Error.Text = "No TorrServer found on this network. Type its address instead.";
                Error.Visibility = Visibility.Visible;
            }
        }
        finally
        {
            Busy.IsActive = false;
            ScanButton.IsEnabled = true;
            ScanButton.Content = "Find on my network";
        }
    }

    private void Found_Click(object sender, RoutedEventArgs e)
    {
        Address.Text = ((HyperlinkButton)sender).Content?.ToString() ?? "";
        Error.Visibility = Visibility.Collapsed;
    }
}
