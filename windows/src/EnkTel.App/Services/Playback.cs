using EnkTel.Core.Epg;
using EnkTel.Core.Library;
using EnkTel.Core.Xtream;

namespace EnkTel.App.Services;

public enum PlayKind { Live, Catchup, Movie, Episode, File }

/// <summary>What to play, and enough about it to resume, zap and play the next episode.</summary>
public sealed class PlayRequest
{
    public PlayKind Kind { get; init; }
    public string Title { get; init; } = "";
    public string Subtitle { get; set; } = "";
    public string Image { get; init; } = "";
    /// <summary>Tried in order until one plays (catch-up shapes, TS then HLS for live).</summary>
    public IReadOnlyList<string> Urls { get; init; } = Array.Empty<string>();
    public LiveChannel? Channel { get; init; }
    /// <summary>Channels to zap through with up and down, in list order.</summary>
    public IReadOnlyList<LiveChannel>? ChannelList { get; init; }
    public string ProgressKey { get; init; } = "";
    public long SeriesId { get; init; }
    public long StartAtMs { get; init; }
    public IReadOnlyList<Episode>? Episodes { get; init; }
    public int EpisodeIndex { get; init; } = -1;
    public string SeriesName { get; init; } = "";
    public string SeriesCover { get; init; } = "";

    public bool IsLive => Kind == PlayKind.Live;
    public bool CanSeek => Kind != PlayKind.Live;
}

/// <summary>Turns catalogue items into play requests, choosing URLs the line allows.</summary>
public static class Playback
{
    public static PlayRequest ForChannel(LiveChannel ch, IReadOnlyList<LiveChannel>? list = null)
    {
        var line = AppServices.Line!;
        var pref = StreamUrls.PreferredLiveFormat(AppServices.Account, AppServices.Settings.LiveFormat);
        var other = pref == StreamUrls.LiveFormat.Ts ? StreamUrls.LiveFormat.Hls : StreamUrls.LiveFormat.Ts;
        var urls = new List<string> { StreamUrls.Live(line, ch, pref) };
        var alt = StreamUrls.Live(line, ch, other);
        // Only offer the other container when the line allows it, or when we can't tell.
        var allowed = AppServices.Account?.AllowedOutputFormats;
        if (alt != urls[0] && (allowed == null || allowed.Count == 0 || allowed.Any(f => alt.EndsWith("." + (f == "hls" ? "m3u8" : f), StringComparison.OrdinalIgnoreCase))))
            urls.Add(alt);
        return new PlayRequest
        {
            Kind = PlayKind.Live,
            Title = ch.Name,
            Image = ch.Logo,
            Urls = urls,
            Channel = ch,
            ChannelList = list,
        };
    }

    public static PlayRequest ForCatchup(LiveChannel ch, Programme p) => new()
    {
        Kind = PlayKind.Catchup,
        Title = p.Title.Length > 0 ? p.Title : ch.Name,
        Subtitle = $"{ch.Name} · {p.Start.ToLocalTime():ddd d MMM, HH:mm}",
        Image = ch.Logo,
        Urls = StreamUrls.Catchup(AppServices.Line!, ch, p.Start, p.End, AppServices.PanelZone),
        Channel = ch,
    };

    public static PlayRequest ForMovie(Movie m, bool resume)
    {
        var key = UserData.MovieKey(m.StreamId);
        var local = AppServices.Downloads?.CompletedFile(key);
        var progress = AppServices.User?.ProgressFor(key);
        return new PlayRequest
        {
            Kind = PlayKind.Movie,
            Title = m.Name,
            Subtitle = local != null ? "Downloaded" : m.Year,
            Image = m.Poster,
            Urls = local != null ? new[] { new Uri(local).AbsoluteUri } : new[] { StreamUrls.Movie(AppServices.Line!, m) },
            ProgressKey = key,
            StartAtMs = resume && progress is { Finished: false } ? progress.PositionMs : 0,
        };
    }

    public static PlayRequest ForEpisode(SeriesItem s, IReadOnlyList<Episode> episodes, int index, bool resume)
    {
        var e = episodes[index];
        var key = UserData.EpisodeKey(e.Id);
        var local = AppServices.Downloads?.CompletedFile(key);
        var progress = AppServices.User?.ProgressFor(key);
        return new PlayRequest
        {
            Kind = PlayKind.Episode,
            Title = s.Name,
            Subtitle = EpisodeLabel(e),
            Image = e.Image.Length > 0 ? e.Image : s.Cover,
            Urls = local != null ? new[] { new Uri(local).AbsoluteUri } : new[] { StreamUrls.Episode(AppServices.Line!, e) },
            ProgressKey = key,
            SeriesId = s.SeriesId,
            SeriesName = s.Name,
            SeriesCover = s.Cover,
            Episodes = episodes,
            EpisodeIndex = index,
            StartAtMs = resume && progress is { Finished: false } ? progress.PositionMs : 0,
        };
    }

    public static string EpisodeLabel(Episode e)
    {
        var code = $"S{e.Season:00}E{e.Number:00}";
        var title = e.Title;
        // Panels often repeat the series name and code in the episode title.
        return string.IsNullOrWhiteSpace(title) ? code : title.Contains(code, StringComparison.OrdinalIgnoreCase) ? title : $"{code} · {title}";
    }

    public static PlayRequest ForFile(string path, string title) => new()
    {
        Kind = PlayKind.File,
        Title = title,
        Urls = new[] { new Uri(path).AbsoluteUri },
    };
}
