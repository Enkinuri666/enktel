using EnkTel.Core.Xtream;

namespace EnkTel.Core.Library;

/// <summary>Everything the line offers, as one snapshot.</summary>
public sealed class CatalogSnapshot
{
    public DateTimeOffset FetchedAt { get; set; }
    public List<Category> LiveCategories { get; set; } = new();
    public List<Category> MovieCategories { get; set; } = new();
    public List<Category> SeriesCategories { get; set; } = new();
    public List<LiveChannel> Channels { get; set; } = new();
    public List<Movie> Movies { get; set; } = new();
    public List<SeriesItem> Series { get; set; } = new();
}

/// <summary>
/// The line's catalogue, kept on disk so the app opens on what it had last
/// time and refreshes in the background, instead of making the subscriber
/// wait for tens of megabytes of film list on every start.
/// </summary>
public sealed class Catalog
{
    private readonly XtreamClient _client;
    private readonly XtreamLine _line;
    private readonly string _path;

    public CatalogSnapshot Current { get; private set; } = new();
    public event EventHandler? Changed;

    public static readonly TimeSpan RefreshAfter = TimeSpan.FromHours(12);

    public Catalog(XtreamClient client, XtreamLine line)
    {
        _client = client;
        _line = line;
        _path = Path.Combine(AppPaths.Cache(line.Key), "catalog.json");
    }

    public bool IsEmpty => Current.Channels.Count == 0 && Current.Movies.Count == 0 && Current.Series.Count == 0;
    public bool IsStale => DateTimeOffset.UtcNow - Current.FetchedAt > RefreshAfter;

    public async Task<bool> LoadCachedAsync(CancellationToken ct = default)
    {
        var snap = await JsonStore.LoadAsync<CatalogSnapshot>(_path, ct).ConfigureAwait(false);
        if (snap == null) return false;
        Current = snap;
        Changed?.Invoke(this, EventArgs.Empty);
        return true;
    }

    /// <summary>
    /// Downloads every section. Sections are fetched one after another, not in
    /// parallel: a line with one connection allowed counts an API call as a
    /// connection on some panels, and a parallel refresh would knock playback
    /// off the line. A section that fails keeps its previous contents.
    /// </summary>
    public async Task<IReadOnlyList<string>> RefreshAsync(IProgress<string>? progress = null, CancellationToken ct = default)
    {
        var errors = new List<string>();
        var prev = Current;
        var next = new CatalogSnapshot { FetchedAt = DateTimeOffset.UtcNow };

        async Task<List<T>> Section<T>(string label, Func<Task<List<T>>> fetch, List<T> fallback)
        {
            progress?.Report(label);
            try { return await fetch().ConfigureAwait(false); }
            catch (XtreamException e) { errors.Add($"{label}: {e.Message}"); return fallback; }
        }

        next.LiveCategories = await Section("Live TV categories", () => _client.LiveCategoriesAsync(_line, ct), prev.LiveCategories).ConfigureAwait(false);
        next.Channels = await Section("Live TV channels", () => _client.LiveStreamsAsync(_line, ct), prev.Channels).ConfigureAwait(false);
        next.MovieCategories = await Section("Movie categories", () => _client.MovieCategoriesAsync(_line, ct), prev.MovieCategories).ConfigureAwait(false);
        next.Movies = await Section("Movies", () => _client.MoviesAsync(_line, ct), prev.Movies).ConfigureAwait(false);
        next.SeriesCategories = await Section("Series categories", () => _client.SeriesCategoriesAsync(_line, ct), prev.SeriesCategories).ConfigureAwait(false);
        next.Series = await Section("Series", () => _client.SeriesAsync(_line, ct), prev.Series).ConfigureAwait(false);

        if (errors.Count == 6) return errors; // nothing worked: keep the old snapshot untouched

        next.Channels = next.Channels.OrderBy(c => c.Number == 0 ? int.MaxValue : c.Number).ThenBy(c => c.Name, StringComparer.CurrentCultureIgnoreCase).ToList();
        Current = next;
        Changed?.Invoke(this, EventArgs.Empty);
        progress?.Report("Saving");
        await JsonStore.SaveAsync(_path, next, ct).ConfigureAwait(false);
        return errors;
    }

    public IEnumerable<LiveChannel> ChannelsIn(string categoryId) =>
        Current.Channels.Where(c => c.CategoryId == categoryId || c.CategoryIds.Contains(categoryId));

    public IEnumerable<Movie> MoviesIn(string categoryId) => Current.Movies.Where(m => m.CategoryId == categoryId);
    public IEnumerable<SeriesItem> SeriesIn(string categoryId) => Current.Series.Where(s => s.CategoryId == categoryId);

    public IEnumerable<Movie> RecentlyAddedMovies(int n) => Current.Movies.OrderByDescending(m => m.Added).Take(n);
    public IEnumerable<SeriesItem> RecentlyUpdatedSeries(int n) => Current.Series.OrderByDescending(s => s.LastModified).Take(n);

    public LiveChannel? Channel(long streamId) => Current.Channels.FirstOrDefault(c => c.StreamId == streamId);
    public Movie? Movie(long streamId) => Current.Movies.FirstOrDefault(m => m.StreamId == streamId);
    public SeriesItem? Series(long id) => Current.Series.FirstOrDefault(s => s.SeriesId == id);

    public string CategoryName(MediaKind kind, string id)
    {
        var list = kind switch { MediaKind.Live => Current.LiveCategories, MediaKind.Movie => Current.MovieCategories, _ => Current.SeriesCategories };
        return list.FirstOrDefault(c => c.Id == id)?.Name ?? "";
    }

    public void ClearDisk()
    {
        try { File.Delete(_path); } catch (IOException) { }
    }
}
