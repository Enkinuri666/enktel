namespace EnkTel.Core.Library;

public sealed class WatchProgress
{
    /// <summary>"movie:123" or "episode:456".</summary>
    public string Key { get; set; } = "";
    public string Title { get; set; } = "";
    public string Image { get; set; } = "";
    public long SeriesId { get; set; }
    public long PositionMs { get; set; }
    public long DurationMs { get; set; }
    public DateTimeOffset UpdatedAt { get; set; }

    public double Fraction => DurationMs <= 0 ? 0 : Math.Clamp((double)PositionMs / DurationMs, 0, 1);
    /// <summary>Past 95% counts as watched, so the credits don't leave it in Continue watching.</summary>
    public bool Finished => Fraction >= 0.95;
}

public sealed class UserDataFile
{
    public List<long> FavouriteChannels { get; set; } = new();
    public List<long> FavouriteMovies { get; set; } = new();
    public List<long> FavouriteSeries { get; set; } = new();
    public List<long> RecentChannels { get; set; } = new();
    public List<WatchProgress> Progress { get; set; } = new();
    public List<string> HiddenCategories { get; set; } = new();
}

/// <summary>Favourites, recently watched channels and resume points, per line.</summary>
public sealed class UserData
{
    private readonly string _path;
    private readonly object _lock = new();
    public UserDataFile Data { get; }
    public event EventHandler? Changed;

    public UserData(string lineKey)
    {
        _path = Path.Combine(AppPaths.Cache(lineKey), "userdata.json");
        Data = JsonStore.Load<UserDataFile>(_path) ?? new UserDataFile();
    }

    private void Save()
    {
        Changed?.Invoke(this, EventArgs.Empty);
        UserDataFile copy;
        lock (_lock)
        {
            copy = new UserDataFile
            {
                FavouriteChannels = Data.FavouriteChannels.ToList(),
                FavouriteMovies = Data.FavouriteMovies.ToList(),
                FavouriteSeries = Data.FavouriteSeries.ToList(),
                RecentChannels = Data.RecentChannels.ToList(),
                Progress = Data.Progress.ToList(),
                HiddenCategories = Data.HiddenCategories.ToList(),
            };
        }
        _ = JsonStore.SaveAsync(_path, copy);
    }

    public bool IsFavouriteChannel(long id) { lock (_lock) return Data.FavouriteChannels.Contains(id); }
    public bool IsFavouriteMovie(long id) { lock (_lock) return Data.FavouriteMovies.Contains(id); }
    public bool IsFavouriteSeries(long id) { lock (_lock) return Data.FavouriteSeries.Contains(id); }

    public bool ToggleFavouriteChannel(long id) => Toggle(Data.FavouriteChannels, id);
    public bool ToggleFavouriteMovie(long id) => Toggle(Data.FavouriteMovies, id);
    public bool ToggleFavouriteSeries(long id) => Toggle(Data.FavouriteSeries, id);

    private bool Toggle(List<long> list, long id)
    {
        bool now;
        lock (_lock)
        {
            if (list.Remove(id)) now = false;
            else { list.Add(id); now = true; }
        }
        Save();
        return now;
    }

    public void MarkChannelWatched(long id)
    {
        lock (_lock)
        {
            Data.RecentChannels.Remove(id);
            Data.RecentChannels.Insert(0, id);
            if (Data.RecentChannels.Count > 30) Data.RecentChannels.RemoveRange(30, Data.RecentChannels.Count - 30);
        }
        Save();
    }

    public WatchProgress? ProgressFor(string key) { lock (_lock) return Data.Progress.FirstOrDefault(p => p.Key == key); }

    public void SaveProgress(string key, string title, string image, long seriesId, long positionMs, long durationMs)
    {
        if (durationMs <= 0 || positionMs < 0) return;
        lock (_lock)
        {
            var p = Data.Progress.FirstOrDefault(x => x.Key == key);
            if (p == null) { p = new WatchProgress { Key = key }; Data.Progress.Add(p); }
            p.Title = title; p.Image = image; p.SeriesId = seriesId;
            p.PositionMs = positionMs; p.DurationMs = durationMs; p.UpdatedAt = DateTimeOffset.UtcNow;
            if (Data.Progress.Count > 300)
                Data.Progress = Data.Progress.OrderByDescending(x => x.UpdatedAt).Take(300).ToList();
        }
        Save();
    }

    public IReadOnlyList<WatchProgress> ContinueWatching(int n)
    {
        lock (_lock)
        {
            return Data.Progress
                .Where(p => !p.Finished && p.PositionMs > 60_000)
                .OrderByDescending(p => p.UpdatedAt)
                // One entry per series: the most recent episode.
                .GroupBy(p => p.SeriesId > 0 ? $"s{p.SeriesId}" : p.Key)
                .Select(g => g.First())
                .Take(n)
                .ToList();
        }
    }

    public static string MovieKey(long id) => $"movie:{id}";
    public static string EpisodeKey(long id) => $"episode:{id}";
}
