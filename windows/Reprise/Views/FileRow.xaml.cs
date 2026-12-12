using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;

namespace Reprise.Views;

public sealed partial class FileRow : UserControl
{
    public static readonly DependencyProperty ItemProperty =
        DependencyProperty.Register(nameof(Item), typeof(FileItem), typeof(FileRow), new PropertyMetadata(null, (d, _) => ((FileRow)d).Update()));

    public FileItem? Item { get => (FileItem?)GetValue(ItemProperty); set => SetValue(ItemProperty, value); }

    public FileRow() => InitializeComponent();

    private void Update()
    {
        if (Item is not { } i) return;
        NameText.Text = i.Name;
        StateText.Text = string.Join(" · ", new[] { i.Episode, i.State }.Where(s => s.Length > 0));
        StateText.Visibility = StateText.Text.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
        Bar.Value = i.Fraction;
        Bar.Visibility = i.Fraction > 0 ? Visibility.Visible : Visibility.Collapsed;
        SizeText.Text = i.Size;
    }

    private void Row_PointerEntered(object sender, PointerRoutedEventArgs e)
    {
        Row.Background = (Brush)Application.Current.Resources["RaisedBrush"];
        PlayIcon.Opacity = 1;
    }

    private void Row_PointerExited(object sender, PointerRoutedEventArgs e)
    {
        Row.Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent);
        PlayIcon.Opacity = 0.55;
    }

    private void Row_Tapped(object sender, TappedRoutedEventArgs e)
    {
        if (Item != null) App.Model.Play(Item.Torrent, Item.File);
    }
}
