using System.Collections.Concurrent;
using EnkTel.Core.Xtream;

namespace EnkTel.Core.Epg;

/// <summary>
/// Fetches and caches the TV guide per channel.
///
/// The guide screen shows one category at a time, so it asks for the rows it
/// is about to draw rather than downloading the whole XMLTV file. Requests run
/// a few at a time, because a panel that sees forty parallel calls from one
/// line starts refusing them, and each answer is kept for 30 minutes.
/// </summary>
public sealed class GuideService
{
    private readonly XtreamClient _client;
    private readonly ConcurrentDictionary<long, (DateTimeOffset At, List<Programme> Rows)> _short = new();
    private readonly ConcurrentDictionary<long, (DateTimeOffset At, List<Programme> Rows)> _full = new();
    private readonly SemaphoreSlim _gate = new(4);
    private static readonly TimeSpan Fresh = TimeSpan.FromMinutes(30);

    public GuideService(XtreamClient client) { _client = client; }

    public async Task<List<Programme>> UpcomingAsync(XtreamLine line, long streamId, CancellationToken ct = default)
    {
        if (_short.TryGetValue(streamId, out var hit) && DateTimeOffset.UtcNow - hit.At < Fresh && StillCovers(hit.Rows))
            return hit.Rows;
        await _gate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            var rows = await _client.ShortEpgAsync(line, streamId, 24, ct).ConfigureAwait(false);
            _short[streamId] = (DateTimeOffset.UtcNow, rows);
            return rows;
        }
        catch (XtreamException)
        {
            return hit.Rows ?? new List<Programme>();
        }
        finally { _gate.Release(); }
    }

    /// <summary>Past and future rows, for catch-up. Not cached as long, since archive flags change.</summary>
    public async Task<List<Programme>> FullAsync(XtreamLine line, long streamId, CancellationToken ct = default)
    {
        if (_full.TryGetValue(streamId, out var hit) && DateTimeOffset.UtcNow - hit.At < TimeSpan.FromMinutes(10))
            return hit.Rows;
        await _gate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            var rows = await _client.FullEpgAsync(line, streamId, ct).ConfigureAwait(false);
            _full[streamId] = (DateTimeOffset.UtcNow, rows);
            return rows;
        }
        finally { _gate.Release(); }
    }

    public async Task<Programme?> NowAsync(XtreamLine line, long streamId, CancellationToken ct = default)
    {
        var now = DateTimeOffset.UtcNow;
        var rows = await UpcomingAsync(line, streamId, ct).ConfigureAwait(false);
        return rows.FirstOrDefault(p => p.IsOn(now));
    }

    public static (Programme? Now, Programme? Next) NowNext(IReadOnlyList<Programme> rows, DateTimeOffset now)
    {
        Programme? cur = null, next = null;
        foreach (var p in rows)
        {
            if (p.IsOn(now)) cur = p;
            else if (p.Start >= now) { next = p; break; }
        }
        return (cur, next);
    }

    private static bool StillCovers(List<Programme> rows) =>
        rows.Count == 0 || rows[^1].End > DateTimeOffset.UtcNow.AddHours(1);

    public void Clear() { _short.Clear(); _full.Clear(); }
}
