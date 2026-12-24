using System.Globalization;

namespace EnkTel.Core.Xtream;

/// <summary>
/// Builds playback URLs the same way the Android apps do
/// (androidtv/.../data/xtream/XtreamClient.kt and catchup/CatchupUrls.kt), so a
/// stream that plays on the TV plays here from the same address.
/// </summary>
public static class StreamUrls
{
    public enum LiveFormat { Ts, Hls }

    private static string Base(XtreamLine l) => l.Server.TrimEnd('/');
    private static string U(XtreamLine l) => Uri.EscapeDataString(l.Username);
    private static string P(XtreamLine l) => Uri.EscapeDataString(l.Password);

    /// <summary>
    /// Picks the live container. MPEG-TS is the panel's native output and
    /// starts fastest under libVLC; HLS only when the line does not allow TS.
    /// </summary>
    public static LiveFormat PreferredLiveFormat(AccountInfo? account, LiveFormat userChoice)
    {
        var allowed = account?.AllowedOutputFormats ?? Array.Empty<string>();
        if (allowed.Count == 0) return userChoice;
        bool ts = allowed.Any(f => f.Equals("ts", StringComparison.OrdinalIgnoreCase));
        bool hls = allowed.Any(f => f.Equals("m3u8", StringComparison.OrdinalIgnoreCase) || f.Equals("hls", StringComparison.OrdinalIgnoreCase));
        if (userChoice == LiveFormat.Ts && ts) return LiveFormat.Ts;
        if (userChoice == LiveFormat.Hls && hls) return LiveFormat.Hls;
        return ts ? LiveFormat.Ts : hls ? LiveFormat.Hls : userChoice;
    }

    public static string Live(XtreamLine l, LiveChannel ch, LiveFormat format)
    {
        if (!string.IsNullOrWhiteSpace(ch.DirectSource) && ch.DirectSource.StartsWith("http", StringComparison.OrdinalIgnoreCase))
            return ch.DirectSource;
        var ext = format == LiveFormat.Hls ? "m3u8" : "ts";
        return $"{Base(l)}/live/{U(l)}/{P(l)}/{ch.StreamId}.{ext}";
    }

    public static string Movie(XtreamLine l, Movie m)
    {
        if (!string.IsNullOrWhiteSpace(m.DirectSource) && m.DirectSource.StartsWith("http", StringComparison.OrdinalIgnoreCase))
            return m.DirectSource;
        return $"{Base(l)}/movie/{U(l)}/{P(l)}/{m.StreamId}.{Ext(m.Extension)}";
    }

    public static string Episode(XtreamLine l, Episode e)
    {
        if (!string.IsNullOrWhiteSpace(e.DirectSource) && e.DirectSource.StartsWith("http", StringComparison.OrdinalIgnoreCase))
            return e.DirectSource;
        return $"{Base(l)}/series/{U(l)}/{P(l)}/{e.Id}.{Ext(e.Extension)}";
    }

    /// <summary>
    /// Catch-up candidates for a past programme, most likely first. Panels
    /// differ in which shape they answer, so the player tries them in order.
    /// The start time is written in the panel's time zone when it told us one,
    /// which is what the timeshift endpoint expects.
    /// </summary>
    public static IReadOnlyList<string> Catchup(XtreamLine l, LiveChannel ch, DateTimeOffset start, DateTimeOffset end, TimeZoneInfo? panelZone = null)
    {
        if (end <= start) return Array.Empty<string>();
        var minutes = Math.Max(1, (long)Math.Ceiling((end - start).TotalMinutes));
        var local = panelZone is null ? start.ToLocalTime() : TimeZoneInfo.ConvertTime(start, panelZone);
        var s = local.ToString("yyyy-MM-dd:HH-mm", CultureInfo.InvariantCulture);
        var b = Base(l);
        return new[]
        {
            $"{b}/timeshift/{U(l)}/{P(l)}/{minutes}/{s}/{ch.StreamId}.ts",
            $"{b}/streaming/timeshift.php?username={U(l)}&password={P(l)}&stream={ch.StreamId}&start={s}&duration={minutes}",
            $"{b}/timeshift/{U(l)}/{P(l)}/{minutes}/{s}/{ch.StreamId}.m3u8",
        };
    }

    public static bool CatchupAvailable(LiveChannel ch, DateTimeOffset start, DateTimeOffset now)
    {
        if (!ch.HasArchive) return false;
        var days = Math.Max(1, ch.ArchiveDays);
        return start < now && start >= now.AddDays(-days);
    }

    public static string Xmltv(XtreamLine l) => $"{Base(l)}/xmltv.php?username={U(l)}&password={P(l)}";

    public static string M3uPlus(XtreamLine l) => $"{Base(l)}/get.php?username={U(l)}&password={P(l)}&type=m3u_plus&output=ts";

    private static string Ext(string e)
    {
        var x = (e ?? "").Trim().TrimStart('.');
        return x.Length == 0 ? "mp4" : x;
    }

    /// <summary>Removes the password from a URL before it goes in a log or an error message.</summary>
    public static string Redact(string url, XtreamLine l)
    {
        if (string.IsNullOrEmpty(url)) return url;
        var r = url;
        foreach (var secret in new[] { l.Password, Uri.EscapeDataString(l.Password) })
        {
            if (secret.Length > 0) r = r.Replace(secret, "***", StringComparison.Ordinal);
        }
        return r;
    }
}
