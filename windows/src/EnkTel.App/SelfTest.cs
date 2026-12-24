using System.Text.Json;
using EnkTel.App.Services;
using Microsoft.UI.Xaml;

namespace EnkTel.App;

/// <summary>
/// "EnkTel.exe --selftest CLIP REPORT" — opens the real window and plays CLIP
/// through the real player (VideoView, Direct3D 11 swap chain, libVLC), then
/// writes what happened to REPORT as JSON and exits with 0 for a pass.
/// The Windows CI job runs it, so "it plays on Windows" is something a build
/// showed rather than something assumed.
/// </summary>
public sealed class SelfTest
{
    private readonly string _clip;
    private readonly string _report;
    private bool _done;

    public SelfTest(string clip, string report) { _clip = clip; _report = report; }

    public async Task RunAsync(MainWindow window)
    {
        var started = new TaskCompletionSource<string?>();
        var player = window.Player;
        player.PlaybackStarted += (_, _) => started.TrySetResult(null);
        player.PlaybackFailed += (_, msg) => started.TrySetResult(msg);
        var url = _clip.Contains("://") ? _clip : new Uri(Path.GetFullPath(_clip)).AbsoluteUri;
        window.Play(new PlayRequest { Kind = PlayKind.Movie, Title = "Self-test", Urls = new[] { url } });

        var first = await Task.WhenAny(started.Task, Task.Delay(TimeSpan.FromSeconds(45)));
        if (first != started.Task) { Finish(false, "timed out waiting for playback", 0, 0, 0); return; }
        if (started.Task.Result is { } failure) { Finish(false, failure, 0, 0, 0); return; }

        int video = 0, audio = 0, shown = 0;
        for (var i = 0; i < 12; i++)
        {
            await Task.Delay(250);
            var stats = player.CurrentMedia?.Statistics;
            if (stats is { } s) { video = s.DecodedVideo; audio = s.DecodedAudio; shown = s.DisplayedPictures; }
        }
        var pass = video > 0 && audio > 0 && shown > 0;
        Finish(pass, pass ? "" : $"decoded video {video}, audio {audio}, displayed {shown}", video, audio, shown);
    }

    public void Fail(string reason) => Finish(false, reason, 0, 0, 0);

    private void Finish(bool pass, string note, int video, int audio, int shown)
    {
        if (_done) return;
        _done = true;
        try
        {
            File.WriteAllText(_report, JsonSerializer.Serialize(new
            {
                pass, note, clip = Path.GetFileName(_clip), decodedVideo = video, decodedAudio = audio, displayedPictures = shown,
                libvlc = App.Main?.Player.MediaPlayer != null ? "ok" : "not started",
            }, new JsonSerializerOptions { WriteIndented = true }));
        }
        catch (Exception e) { Log.Error("selftest report", e); }
        App.ExitCode = pass ? 0 : 1;
        Log.Info($"selftest finished: pass={pass} {note}; shutting down");
        App.Main?.Player.Shutdown();
        Log.Info("selftest: player released, exiting");
        Application.Current.Exit();
    }
}
