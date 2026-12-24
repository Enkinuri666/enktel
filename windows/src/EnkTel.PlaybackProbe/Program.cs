using System.Diagnostics;
using System.Net;
using System.Text;
using System.Text.Json;
using LibVLCSharp.Shared;

// Usage: EnkTel.PlaybackProbe <folder of clips> [report.json]
//
// Each clip is served over HTTP from 127.0.0.1, the way a panel serves a
// stream, and opened with the same options the app uses for a channel
// (VLC user agent, network caching). A clip passes when libVLC reaches
// Playing, decodes video frames and audio blocks, and, for clips with a
// subtitle track, lists it.

var folder = args.Length > 0 ? args[0] : "media";
var reportPath = args.Length > 1 ? args[1] : "playback-report.json";
var files = Directory.GetFiles(folder).Where(f => !Path.GetFileName(f).StartsWith('.')).OrderBy(f => f).ToArray();
if (files.Length == 0) { Console.Error.WriteLine($"No clips in {folder}"); return 2; }

Core.Initialize();
using var server = new ClipServer(files);
Console.WriteLine($"libVLC {new LibVLC("--quiet").Version}, serving {files.Length} clips on {server.Base}");

var results = new List<Result>();
foreach (var f in files)
{
    var r = await Probe(Path.GetFileName(f), server.Base + Uri.EscapeDataString(Path.GetFileName(f)));
    results.Add(r);
    Console.WriteLine($"{(r.Pass ? "PASS" : "FAIL")}  {r.Clip,-28} video={r.DecodedVideo,5} audio={r.DecodedAudio,5} subs={r.Subtitles} codecs={string.Join("/", r.Codecs)} {r.Note}");
}

await File.WriteAllTextAsync(reportPath, JsonSerializer.Serialize(results, new JsonSerializerOptions { WriteIndented = true }));
var summary = Environment.GetEnvironmentVariable("GITHUB_STEP_SUMMARY");
if (!string.IsNullOrEmpty(summary))
{
    var sb = new StringBuilder("### Playback on the Windows runner\n\n| Clip | Result | Codecs | Video frames | Audio blocks | Subtitle tracks |\n|---|---|---|---|---|---|\n");
    foreach (var r in results)
        sb.Append($"| {r.Clip} | {(r.Pass ? "pass" : "**fail** " + r.Note)} | {string.Join(" / ", r.Codecs)} | {r.DecodedVideo} | {r.DecodedAudio} | {r.Subtitles} |\n");
    await File.AppendAllTextAsync(summary, sb.ToString());
}
return results.All(r => r.Pass) ? 0 : 1;

static async Task<Result> Probe(string clip, string url)
{
    using var vlc = new LibVLC("--vout=dummy", "--aout=dummy", "--no-video-title-show", "--quiet",
        "--http-user-agent=VLC/3.0.20 LibVLC/3.0.20", "--deinterlace=-1");
    using var player = new MediaPlayer(vlc);
    var playing = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
    player.Playing += (_, _) => playing.TrySetResult(true);
    player.EncounteredError += (_, _) => playing.TrySetResult(false);
    using var media = new Media(vlc, new Uri(url));
    media.AddOption(":network-caching=1000");
    player.Play(media);

    var started = await Task.WhenAny(playing.Task, Task.Delay(15000)) == playing.Task && playing.Task.Result;
    if (!started) { player.Stop(); return new Result(clip, false, 0, 0, 0, Array.Empty<string>(), "never reached Playing"); }

    // Let it run long enough for several frames and audio blocks to decode.
    var sw = Stopwatch.StartNew();
    MediaStats stats = default;
    while (sw.ElapsedMilliseconds < 2500)
    {
        await Task.Delay(250);
        stats = media.Statistics;
        if (stats.DecodedVideo > 20 && stats.DecodedAudio > 20 && sw.ElapsedMilliseconds > 1200) break;
    }
    var tracks = media.Tracks;
    var codecs = tracks.Select(t => FourCc(t.Codec)).Distinct().ToArray();
    var subs = tracks.Count(t => t.TrackType == TrackType.Text);
    player.Stop();

    var wantSubs = clip.Contains("subs", StringComparison.OrdinalIgnoreCase);
    var pass = stats.DecodedVideo > 0 && stats.DecodedAudio > 0 && (!wantSubs || subs > 0);
    var note = pass ? "" : stats.DecodedVideo == 0 ? "no video decoded" : stats.DecodedAudio == 0 ? "no audio decoded" : "subtitle track missing";
    return new Result(clip, pass, stats.DecodedVideo, stats.DecodedAudio, subs, codecs, note);
}

static string FourCc(uint c)
{
    var b = BitConverter.GetBytes(c);
    return Encoding.ASCII.GetString(b).Trim('\0', ' ');
}

record Result(string Clip, bool Pass, int DecodedVideo, int DecodedAudio, int Subtitles, string[] Codecs, string Note);

/// <summary>Minimal HTTP server with Range support, standing in for a panel.</summary>
sealed class ClipServer : IDisposable
{
    private readonly HttpListener _l = new();
    private readonly Dictionary<string, string> _files;
    public string Base { get; }
    public ClipServer(string[] files)
    {
        _files = files.ToDictionary(f => Path.GetFileName(f), f => f, StringComparer.OrdinalIgnoreCase);
        var port = 47000 + Random.Shared.Next(1000);
        Base = $"http://127.0.0.1:{port}/";
        _l.Prefixes.Add(Base);
        _l.Start();
        _ = Task.Run(Loop);
    }
    private async Task Loop()
    {
        while (_l.IsListening)
        {
            HttpListenerContext ctx;
            try { ctx = await _l.GetContextAsync(); } catch { return; }
            _ = Task.Run(() => Serve(ctx));
        }
    }
    private async Task Serve(HttpListenerContext ctx)
    {
        try
        {
            var name = Uri.UnescapeDataString(ctx.Request.Url!.AbsolutePath.TrimStart('/'));
            if (!_files.TryGetValue(name, out var path)) { ctx.Response.StatusCode = 404; ctx.Response.Close(); return; }
            var bytes = await File.ReadAllBytesAsync(path);
            long from = 0;
            var range = ctx.Request.Headers["Range"];
            if (range != null && range.StartsWith("bytes=") && long.TryParse(range[6..].Split('-')[0], out var f) && f < bytes.Length)
            {
                from = f;
                ctx.Response.StatusCode = 206;
                ctx.Response.AddHeader("Content-Range", $"bytes {from}-{bytes.Length - 1}/{bytes.Length}");
            }
            ctx.Response.AddHeader("Accept-Ranges", "bytes");
            ctx.Response.ContentType = name.EndsWith(".ts") ? "video/mp2t" : "application/octet-stream";
            ctx.Response.ContentLength64 = bytes.Length - from;
            await ctx.Response.OutputStream.WriteAsync(bytes.AsMemory((int)from));
            ctx.Response.Close();
        }
        catch { try { ctx.Response.Abort(); } catch { } }
    }
    public void Dispose() { try { _l.Stop(); _l.Close(); } catch { } }
}
