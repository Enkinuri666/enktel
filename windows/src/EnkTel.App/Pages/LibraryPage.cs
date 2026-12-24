using EnkTel.App.Services;
using EnkTel.Core.Util;
using Microsoft.UI.Xaml.Controls;

namespace EnkTel.App.Pages;

/// <summary>What the Movies and Series pages share: categories, filter and sort over a poster grid.</summary>
internal static class Library
{
    public static List<Tile> FilterAndSort(IEnumerable<(Tile Tile, long Added, double Rating, string Year)> items, string filter, int sort)
    {
        var tokens = TextFold.Tokens(filter);
        var q = items.Where(i => tokens.Length == 0 || tokens.All(TextFold.Fold(i.Tile.Title).Contains));
        q = sort switch
        {
            1 => q.OrderBy(i => i.Tile.Title, StringComparer.CurrentCultureIgnoreCase),
            2 => q.OrderByDescending(i => i.Rating).ThenBy(i => i.Tile.Title),
            3 => q.OrderByDescending(i => i.Year).ThenByDescending(i => i.Added),
            _ => q.OrderByDescending(i => i.Added),
        };
        return q.Select(i => i.Tile).ToList();
    }

    public static string Count(int n, string noun) => n == 1 ? $"1 {noun}" : $"{n:N0} {noun}s";
}
