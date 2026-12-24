using System.Globalization;
using System.Text.Json;
using EnkTel.Core.Util;

namespace EnkTel.Core.Epg;

public sealed record Programme
{
    public long StreamId { get; init; }
    public string ChannelId { get; init; } = "";
    public string Title { get; init; } = "";
    public string Description { get; init; } = "";
    public DateTimeOffset Start { get; init; }
    public DateTimeOffset End { get; init; }
    public bool HasArchive { get; init; }
    public string Category { get; init; } = "";

    public TimeSpan Duration => End - Start;
    public bool IsOn(DateTimeOffset now) => Start <= now && now < End;
    public double Progress(DateTimeOffset now) =>
        End <= Start ? 0 : Math.Clamp((now - Start).TotalSeconds / (End - Start).TotalSeconds, 0, 1);
}

/// <summary>
/// Reads <c>get_short_epg</c> and <c>get_simple_data_table</c> answers.
///
/// Both wrap the rows in <c>{"epg_listings":[...]}</c>. Each row has
/// <c>start_timestamp</c>/<c>stop_timestamp</c> as Unix seconds (preferred:
/// they are UTC and need no time-zone guess) and <c>start</c>/<c>end</c> as
/// "yyyy-MM-dd HH:mm:ss" in the panel's own zone as a fallback. Titles and
/// descriptions are base64 on most panels.
/// </summary>
public static class ProgrammeParser
{
    public static List<Programme> FromListings(JsonElement? root, long streamId, TimeZoneInfo? panelZone = null)
    {
        var list = new List<Programme>();
        if (root is not { } r) return list;
        JsonElement rows;
        if (r.ValueKind == JsonValueKind.Object && r.Prop("epg_listings") is { ValueKind: JsonValueKind.Array } a) rows = a;
        else if (r.ValueKind == JsonValueKind.Array) rows = r;
        else return list;

        foreach (var row in rows.EnumerateArray())
        {
            if (row.ValueKind != JsonValueKind.Object) continue;
            var start = Time(row, "start_timestamp", "start", panelZone);
            var end = Time(row, "stop_timestamp", "end", panelZone) ?? Time(row, "stop_timestamp", "stop", panelZone);
            if (start is null || end is null || end <= start) continue;
            list.Add(new Programme
            {
                StreamId = streamId,
                ChannelId = row.Str("channel_id"),
                Title = Lenient.MaybeBase64(row.Str("title")).Trim(),
                Description = Lenient.MaybeBase64(row.Str("description")).Trim(),
                Start = start.Value,
                End = end.Value,
                HasArchive = row.Bool("has_archive"),
            });
        }
        list.Sort((x, y) => x.Start.CompareTo(y.Start));
        // Panels repeat rows; keep one per start time.
        return list.GroupBy(p => p.Start).Select(g => g.First()).ToList();
    }

    private static DateTimeOffset? Time(JsonElement row, string epochKey, string textKey, TimeZoneInfo? zone)
    {
        var secs = row.Long(epochKey);
        if (secs > 0) return DateTimeOffset.FromUnixTimeSeconds(secs);
        var text = row.Str(textKey);
        if (DateTime.TryParseExact(text, "yyyy-MM-dd HH:mm:ss", CultureInfo.InvariantCulture, DateTimeStyles.None, out var dt))
        {
            var z = zone ?? TimeZoneInfo.Utc;
            return new DateTimeOffset(dt, z.GetUtcOffset(dt));
        }
        return null;
    }
}
