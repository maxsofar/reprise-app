using Microsoft.UI.Xaml;
using Reprise.Core;

namespace Reprise;

public partial class App : Application
{
    public static AppModel Model { get; } = new();
    public static MainWindow Main { get; private set; } = null!;

    public App()
    {
        InitializeComponent();
        UnhandledException += (_, e) => System.IO.File.AppendAllText(System.IO.Path.Combine(Core.Settings.AppDir, "crash.log"), DateTime.Now + " " + e.Exception + "\n");
    }

    protected override void OnLaunched(LaunchActivatedEventArgs args)
    {
        Main = new MainWindow();
        Main.Activate();
        _ = Model.Start();
    }
}

