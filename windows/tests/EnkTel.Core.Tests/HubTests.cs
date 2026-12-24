using System.Net;
using EnkTel.Core.Downloads;
using EnkTel.Core.Epg;
using EnkTel.Core.Library;
using EnkTel.Core.Search;
using EnkTel.Core.Sports;
using EnkTel.Core.Util;
using EnkTel.Core.Xtream;
using Xunit;

namespace EnkTel.Core.Tests;

public class HubTests
{
    [Theory]
    [InlineData("Đorđe Balašević – Četvrtak", "dorde balasevic cetvrtak")]
    [InlineData("ŠČĆŽ ščćž", "sccz sccz")]
    [InlineData("  Hello,   World!! ", "hello world")]
    public void Fold_handles_exyu_letters(string input, string expected) => Assert.Equal(expected, TextFold.Fold(input));

    [Fact]
    public void Search_finds_without_diacritics_and_ranks_exact_first()
    {
        var snap = new CatalogSnapshot
        {
            Channels = { new LiveChannel { StreamId = 1, Name = "Nova TV HD" }, new LiveChannel { StreamId = 2, Name = "Adult X", IsAdult = true } },
            Movies = { new Movie { StreamId = 3, Name = "Što je muškarac bez brkova" }, new Movie { StreamId = 4, Name = "Nova" } },
            Series = { new SeriesItem { SeriesId = 5, Name = "Larin izbor" } },
        };
        var idx = new SearchIndex();
        idx.Build(snap, hideAdult: true);
        Assert.Equal(3, Assert.Single(idx.Query("sto muskarac")).Id);
        var nova = idx.Query("nova");
        Assert.Equal(4, nova[0].Id);
        Assert.Equal(2, nova.Count);
        Assert.Empty(idx.Query("adult"));
        Assert.Empty(idx.Query("   "));
    }

    [Theory]
    [InlineData("Arena Sport 1 HD", "Sport", true)]
    [InlineData("SK 1", "EX-YU | SPORT KLUB", true)]
    [InlineData("HRT 1", "EX-YU | Hrvatska", false)]
    [InlineData("Eurosport 2", "UK", true)]
    [InlineData("Film1 Action", "NL", false)]
    public void Sports_channels(string name, string category, bool expected) =>
        Assert.Equal(expected, SportsHub.IsSportsChannel(new LiveChannel { Name = name }, category));

    [Theory]
    [InlineData("Dinamo - Hajduk", true)]
    [InlineData("NBA: Lakers vs Celtics", true)]
    [InlineData("UŽIVO: Wimbledon", true)]
    [InlineData("Sportske vijesti", false)]
    public void Match_detection(string title, bool expected) => Assert.Equal(expected, SportsHub.LooksLikeMatch(title));

    [Fact]
    public void Sports_build_live_and_upcoming()
    {
        var now = new DateTimeOffset(2026, 12, 24, 20, 0, 0, TimeSpan.Zero);
        var ch = new LiveChannel { StreamId = 1, Name = "Arena Sport 1" };
        var rows = new[]
        {
            new Programme { Title = "Magazin", Start = now.AddHours(-1), End = now.AddMinutes(-1) },
            new Programme { Title = "Partizan - Zvezda", Start = now.AddMinutes(-30), End = now.AddMinutes(60) },
            new Programme { Title = "Studio", Start = now.AddMinutes(60), End = now.AddMinutes(90) },
            new Programme { Title = "Real Madrid vs Barcelona", Start = now.AddHours(3), End = now.AddHours(5) },
        };
        var (live, up) = SportsHub.Build(new[] { (ch, (IReadOnlyList<Programme>)rows) }, now, TimeSpan.FromHours(24));
        Assert.Equal("Partizan - Zvezda", Assert.Single(live).Programme.Title);
        Assert.Equal(Sport.Other, live[0].Sport);
        Assert.Equal("Real Madrid vs Barcelona", Assert.Single(up).Programme.Title);
    }

    [Theory]
    [InlineData("Film: Part 2?", "mkv", "Film Part 2.mkv")]
    [InlineData("CON", "mp4", "_CON.mp4")]
    [InlineData("Name...", "mp4", "Name.mp4")]
    [InlineData("", "", "EnkTel download.mp4")]
    [InlineData("x", "m/k", "x.mp4")]
    public void Safe_file_names(string title, string ext, string expected) => Assert.Equal(expected, SafeFileName.Make(title, ext));

    [Fact]
    public void Continue_watching_one_per_series_and_skips_finished()
    {
        AppPaths.Root = Path.Combine(Path.GetTempPath(), "enktel-tests-" + Guid.NewGuid().ToString("N"));
        var u = new UserData("t");
        u.SaveProgress(UserData.EpisodeKey(1), "S1E1", "", 9, 20 * 60_000, 25 * 60_000);
        u.SaveProgress(UserData.EpisodeKey(2), "S1E2", "", 9, 5 * 60_000, 25 * 60_000);
        u.SaveProgress(UserData.MovieKey(3), "Done", "", 0, 99 * 60_000, 100 * 60_000);
        u.SaveProgress(UserData.MovieKey(4), "Barely", "", 0, 10_000, 100 * 60_000);
        var cw = u.ContinueWatching(10);
        Assert.Equal("S1E2", Assert.Single(cw).Title);
    }

    [Fact]
    public async Task Download_resumes_with_range_and_finishes()
    {
        AppPaths.Root = Path.Combine(Path.GetTempPath(), "enktel-tests-" + Guid.NewGuid().ToString("N"));
        var data = Enumerable.Range(0, 300_000).Select(i => (byte)(i % 251)).ToArray();
        var handler = new RangeHandler(data, failAfter: 100_000);
        var http = new HttpClient(handler);
        var folder = Path.Combine(AppPaths.Root, "dl");
        using var dm = new DownloadManager(http, () => folder);
        var done = new TaskCompletionSource();
        dm.Changed += (_, i) => { if (i?.State == DownloadState.Completed) done.TrySetResult(); };
        var item = dm.Enqueue("movie:1", "Test: film", "", "http://x/film.mkv", "mkv");
        var finished = await Task.WhenAny(done.Task, Task.Delay(TimeSpan.FromSeconds(30)));
        Assert.Same(done.Task, finished);
        Assert.Equal(Path.Combine(folder, "Test film.mkv"), item.FilePath);
        Assert.Equal(data, await File.ReadAllBytesAsync(item.FilePath));
        Assert.True(handler.SawRange);
        Assert.False(File.Exists(item.PartPath));
    }

    /// <summary>Serves a file, drops the first connection part-way, then honours Range.</summary>
    private sealed class RangeHandler : HttpMessageHandler
    {
        private readonly byte[] _data; private int _failAfter; public bool SawRange;
        public RangeHandler(byte[] data, int failAfter) { _data = data; _failAfter = failAfter; }
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
        {
            long from = 0;
            if (request.Headers.Range?.Ranges.FirstOrDefault() is { From: { } f }) { from = f; SawRange = true; }
            var body = _data.AsSpan((int)from).ToArray();
            Stream content = new MemoryStream(body);
            if (_failAfter > 0) { content = new FailingStream(body, _failAfter); _failAfter = 0; }
            var resp = new HttpResponseMessage(from > 0 ? HttpStatusCode.PartialContent : HttpStatusCode.OK) { Content = new StreamContent(content) };
            resp.Content.Headers.ContentLength = body.Length;
            if (from > 0) resp.Content.Headers.ContentRange = new System.Net.Http.Headers.ContentRangeHeaderValue(from, _data.Length - 1, _data.Length);
            return Task.FromResult(resp);
        }
    }

    private sealed class FailingStream : MemoryStream
    {
        private readonly int _limit;
        public FailingStream(byte[] b, int limit) : base(b) { _limit = limit; }
        public override int Read(byte[] buffer, int offset, int count)
        {
            if (Position >= _limit) throw new IOException("connection reset");
            return base.Read(buffer, offset, (int)Math.Min(count, _limit - Position));
        }
        public override ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken ct = default)
        {
            if (Position >= _limit) throw new IOException("connection reset");
            return base.ReadAsync(buffer[..(int)Math.Min(buffer.Length, _limit - Position)], ct);
        }
    }
}
