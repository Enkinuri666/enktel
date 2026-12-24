using EnkTel.Core.Epg;
using EnkTel.Core.Library;
using EnkTel.Core.Xtream;
using Microsoft.UI.Xaml;

namespace EnkTel.App.Services;

/// <summary>One card in a row or grid: a channel, a film, a series or a resume point.</summary>
public sealed class Tile
{
    public string Title { get; init; } = "";
    public string Subtitle { get; set; } = "";
    public string Image { get; init; } = "";
    /// <summary>0..1, shown as a thin bar under the image when above zero.</summary>
    public double Progress { get; init; }
    public double ProgressPercent => Progress * 100;
    public Visibility ProgressVisible => Progress > 0 ? Visibility.Visible : Visibility.Collapsed;
    public string Badge { get; init; } = "";
    public Visibility BadgeVisible => Badge.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
    public object Item { get; init; } = new();

    public static Tile From(LiveChannel c, Programme? now = null) => new()
    {
        Title = c.Name,
        Subtitle = now?.Title ?? "",
        Image = c.Logo,
        Item = c,
        Badge = c.HasArchive ? "CATCH-UP" : "",
    };

    public static Tile From(Movie m) => new()
    {
        Title = m.Name,
        Subtitle = Join(m.Year, m.Rating > 0 ? $"★ {m.Rating:0.0}" : ""),
        Image = m.Poster,
        Item = m,
        Progress = AppServices.User?.ProgressFor(UserData.MovieKey(m.StreamId)) is { Finished: false } p ? p.Fraction : 0,
    };

    public static Tile From(SeriesItem s) => new()
    {
        Title = s.Name,
        Subtitle = Join(s.Year, s.Rating > 0 ? $"★ {s.Rating:0.0}" : ""),
        Image = s.Cover,
        Item = s,
    };

    public static Tile From(WatchProgress p) => new()
    {
        Title = p.Title,
        Subtitle = $"{TimeSpan.FromMilliseconds(p.DurationMs - p.PositionMs):h\\:mm} left",
        Image = p.Image,
        Progress = p.Fraction,
        Item = p,
    };

    private static string Join(params string[] xs) => string.Join(" · ", xs.Where(x => !string.IsNullOrWhiteSpace(x)));
}
