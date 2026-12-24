using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Data;
using Microsoft.UI.Xaml.Media.Imaging;

namespace EnkTel.App;

/// <summary>
/// Poster and logo URLs from the panel: often empty, sometimes not a URL at
/// all. Gives null for those (shows nothing) instead of letting the binding
/// throw, and decodes at display size so a grid of 4K posters stays light.
/// </summary>
public sealed class ImageUrlConverter : IValueConverter
{
    public int Width { get; set; } = 240;

    public object? Convert(object value, Type targetType, object parameter, string language)
    {
        if (value is not string s || string.IsNullOrWhiteSpace(s)) return null;
        if (!Uri.TryCreate(s.Trim(), UriKind.Absolute, out var uri)) return null;
        if (uri.Scheme is not ("http" or "https" or "ms-appx" or "file")) return null;
        return new BitmapImage(uri) { DecodePixelWidth = Width, DecodePixelType = DecodePixelType.Logical };
    }

    public object ConvertBack(object value, Type targetType, object parameter, string language) => throw new NotSupportedException();
}

/// <summary>Visible for true, a non-empty string, a non-zero number or a non-null object.</summary>
public sealed class VisibleWhenConverter : IValueConverter
{
    public bool Invert { get; set; }

    public object Convert(object value, Type targetType, object parameter, string language)
    {
        var on = value switch
        {
            null => false,
            bool b => b,
            string s => !string.IsNullOrWhiteSpace(s),
            int i => i != 0,
            long l => l != 0,
            double d => d > 0,
            _ => true,
        };
        if (Invert) on = !on;
        return on ? Visibility.Visible : Visibility.Collapsed;
    }

    public object ConvertBack(object value, Type targetType, object parameter, string language) => throw new NotSupportedException();
}
