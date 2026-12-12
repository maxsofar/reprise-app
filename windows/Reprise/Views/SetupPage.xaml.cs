using Microsoft.UI.Xaml.Controls;

namespace Reprise.Views;

public sealed partial class SetupPage : Page
{
    public SetupPage()
    {
        InitializeComponent();
        Form.Connected += () => App.Main.Reset(typeof(HomePage));
    }
}
