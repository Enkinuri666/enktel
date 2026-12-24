namespace EnkTel.Core.Library;

/// <summary>Where the app keeps its files. %LOCALAPPDATA%\EnkTel on Windows.</summary>
public static class AppPaths
{
    private static string? _root;

    /// <summary>Tests and the playback probe point this somewhere temporary.</summary>
    public static string Root
    {
        get => _root ??= Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "EnkTel");
        set => _root = value;
    }

    public static string Ensure(params string[] parts)
    {
        var p = Path.Combine(new[] { Root }.Concat(parts).ToArray());
        Directory.CreateDirectory(p);
        return p;
    }

    public static string Cache(string lineKey) => Ensure("cache", lineKey);
    public static string Data => Ensure("data");
    public static string Logs => Ensure("logs");

    public static string DefaultDownloads
    {
        get
        {
            var videos = Environment.GetFolderPath(Environment.SpecialFolder.MyVideos);
            if (string.IsNullOrEmpty(videos)) videos = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Videos");
            return Path.Combine(videos, "EnkTel");
        }
    }
}
