namespace EnkTel.Core.Xtream;

/// <summary>A subscriber's line: the panel address and the two credentials.</summary>
public sealed record XtreamLine(string Server, string Username, string Password)
{
    /// <summary>Stable short id for cache folders, so two lines never share a cache.</summary>
    public string Key
    {
        get
        {
            var bytes = System.Security.Cryptography.SHA256.HashData(
                System.Text.Encoding.UTF8.GetBytes($"{Server}|{Username}"));
            return Convert.ToHexString(bytes, 0, 8).ToLowerInvariant();
        }
    }
}

public enum MediaKind { Live, Movie, Series, Episode }

public sealed record Category(string Id, string Name, MediaKind Kind, string ParentId = "0");

/// <summary>What <c>player_api.php</c> with no action says about the account.</summary>
public sealed record AccountInfo
{
    public bool Authenticated { get; init; }
    public string Status { get; init; } = "";
    public string Message { get; init; } = "";
    /// <summary>Expiry, or null for an unlimited line.</summary>
    public DateTimeOffset? Expires { get; init; }
    public DateTimeOffset? Created { get; init; }
    public bool IsTrial { get; init; }
    public int MaxConnections { get; init; }
    public int ActiveConnections { get; init; }
    /// <summary>e.g. "ts", "m3u8", "rtmp". Decides which live URL to build.</summary>
    public IReadOnlyList<string> AllowedOutputFormats { get; init; } = Array.Empty<string>();
    public string ServerUrl { get; init; } = "";
    public string ServerPort { get; init; } = "";
    public string HttpsPort { get; init; } = "";
    public string ServerProtocol { get; init; } = "";
    public string ServerTimezone { get; init; } = "";
    public DateTimeOffset? ServerTime { get; init; }

    public bool IsActive => Authenticated && Status.Equals("Active", StringComparison.OrdinalIgnoreCase);
}

public sealed record LiveChannel
{
    public long StreamId { get; init; }
    public int Number { get; init; }
    public string Name { get; init; } = "";
    public string Logo { get; init; } = "";
    public string EpgChannelId { get; init; } = "";
    public string CategoryId { get; init; } = "";
    public IReadOnlyList<string> CategoryIds { get; init; } = Array.Empty<string>();
    public bool HasArchive { get; init; }
    public int ArchiveDays { get; init; }
    public bool IsAdult { get; init; }
    public string DirectSource { get; init; } = "";
    public long Added { get; init; }
}

public sealed record Movie
{
    public long StreamId { get; init; }
    public string Name { get; init; } = "";
    public string Poster { get; init; } = "";
    public double Rating { get; init; }
    public string CategoryId { get; init; } = "";
    public string Extension { get; init; } = "mp4";
    public long Added { get; init; }
    public string Year { get; init; } = "";
    public string TmdbId { get; init; } = "";
    public bool IsAdult { get; init; }
    public string DirectSource { get; init; } = "";
}

public sealed record SeriesItem
{
    public long SeriesId { get; init; }
    public string Name { get; init; } = "";
    public string Cover { get; init; } = "";
    public string Plot { get; init; } = "";
    public string Genre { get; init; } = "";
    public string ReleaseDate { get; init; } = "";
    public double Rating { get; init; }
    public string CategoryId { get; init; } = "";
    public long LastModified { get; init; }
    public string Year { get; init; } = "";
}

public sealed record MovieDetails
{
    public Movie Movie { get; init; } = new();
    public string Plot { get; init; } = "";
    public string Cast { get; init; } = "";
    public string Director { get; init; } = "";
    public string Genre { get; init; } = "";
    public string ReleaseDate { get; init; } = "";
    public TimeSpan Duration { get; init; }
    public string TrailerUrl { get; init; } = "";
    public string Backdrop { get; init; } = "";
    public string Country { get; init; } = "";
    public string VideoInfo { get; init; } = "";
    public string AudioInfo { get; init; } = "";
}

public sealed record Episode
{
    public long Id { get; init; }
    public int Season { get; init; }
    public int Number { get; init; }
    public string Title { get; init; } = "";
    public string Extension { get; init; } = "mp4";
    public string Plot { get; init; } = "";
    public string Image { get; init; } = "";
    public TimeSpan Duration { get; init; }
    public double Rating { get; init; }
    public string AirDate { get; init; } = "";
    public string DirectSource { get; init; } = "";
}

public sealed record Season(int Number, string Name, string Cover, IReadOnlyList<Episode> Episodes);

public sealed record SeriesDetails
{
    public SeriesItem Series { get; init; } = new();
    public string Cast { get; init; } = "";
    public string Director { get; init; } = "";
    public string Backdrop { get; init; } = "";
    public string TrailerUrl { get; init; } = "";
    public IReadOnlyList<Season> Seasons { get; init; } = Array.Empty<Season>();
}
