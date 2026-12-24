using EnkTel.Core.Library;
using EnkTel.Core.Util;
using EnkTel.Core.Xtream;

namespace EnkTel.Core.Search;

public sealed record SearchHit(MediaKind Kind, long Id, string Title, string Subtitle, string Image, int Score, object Item);

/// <summary>
/// Searches channels, films and series at once. Every title is folded once
/// (diacritics, đ, case, punctuation) when the catalogue changes; a query is
/// then a token match over those strings, which is fast enough for a
/// six-figure catalogue on each keystroke without a database.
/// </summary>
public sealed class SearchIndex
{
    private sealed record Entry(string Folded, SearchHit Hit);
    private List<Entry> _entries = new();

    public void Build(CatalogSnapshot snap, bool hideAdult, Func<MediaKind, string, string>? categoryName = null)
    {
        var list = new List<Entry>(snap.Channels.Count + snap.Movies.Count + snap.Series.Count);
        foreach (var c in snap.Channels)
        {
            if (hideAdult && c.IsAdult) continue;
            list.Add(new Entry(TextFold.Fold(c.Name), new SearchHit(MediaKind.Live, c.StreamId, c.Name, categoryName?.Invoke(MediaKind.Live, c.CategoryId) ?? "Live TV", c.Logo, 0, c)));
        }
        foreach (var m in snap.Movies)
        {
            if (hideAdult && m.IsAdult) continue;
            list.Add(new Entry(TextFold.Fold(m.Name), new SearchHit(MediaKind.Movie, m.StreamId, m.Name, m.Year.Length > 0 ? $"Movie · {m.Year}" : "Movie", m.Poster, 0, m)));
        }
        foreach (var s in snap.Series)
            list.Add(new Entry(TextFold.Fold(s.Name), new SearchHit(MediaKind.Series, s.SeriesId, s.Name, s.Year.Length > 0 ? $"Series · {s.Year}" : "Series", s.Cover, 0, s)));
        _entries = list;
    }

    public IReadOnlyList<SearchHit> Query(string query, int limit = 120, MediaKind? only = null)
    {
        var tokens = TextFold.Tokens(query);
        if (tokens.Length == 0) return Array.Empty<SearchHit>();
        var whole = string.Join(' ', tokens);
        var hits = new List<SearchHit>();
        foreach (var e in _entries)
        {
            if (only is { } k && e.Hit.Kind != k) continue;
            var score = Score(e.Folded, tokens, whole);
            if (score > 0) hits.Add(e.Hit with { Score = score });
        }
        return hits
            .OrderByDescending(h => h.Score)
            .ThenBy(h => h.Title.Length)
            .Take(limit)
            .ToList();
    }

    /// <summary>0 = no match. Every token must appear; earlier and whole-word matches rank higher.</summary>
    internal static int Score(string folded, string[] tokens, string whole)
    {
        if (folded.Length == 0) return 0;
        var score = 0;
        foreach (var t in tokens)
        {
            var i = folded.IndexOf(t, StringComparison.Ordinal);
            if (i < 0) return 0;
            var wordStart = i == 0 || folded[i - 1] == ' ';
            var wordEnd = i + t.Length == folded.Length || folded[i + t.Length] == ' ';
            score += 10 + (wordStart ? 10 : 0) + (wordEnd ? 5 : 0);
        }
        if (folded == whole) score += 100;
        else if (folded.StartsWith(whole, StringComparison.Ordinal)) score += 50;
        else if (folded.Contains(whole, StringComparison.Ordinal)) score += 20;
        return score;
    }
}
