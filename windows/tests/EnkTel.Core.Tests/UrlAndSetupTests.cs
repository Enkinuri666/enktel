using EnkTel.Core.Setup;
using EnkTel.Core.Xtream;
using Xunit;

namespace EnkTel.Core.Tests;

public class UrlAndSetupTests
{
    private static readonly XtreamLine Line = new("http://host:8080/", "user", "p@ss");

    [Fact]
    public void Live_urls_match_the_android_shape()
    {
        var ch = new LiveChannel { StreamId = 42 };
        Assert.Equal("http://host:8080/live/user/p%40ss/42.ts", StreamUrls.Live(Line, ch, StreamUrls.LiveFormat.Ts));
        Assert.Equal("http://host:8080/live/user/p%40ss/42.m3u8", StreamUrls.Live(Line, ch, StreamUrls.LiveFormat.Hls));
    }

    [Fact]
    public void Direct_source_wins()
    {
        var ch = new LiveChannel { StreamId = 42, DirectSource = "https://cdn/x.m3u8" };
        Assert.Equal("https://cdn/x.m3u8", StreamUrls.Live(Line, ch, StreamUrls.LiveFormat.Ts));
    }

    [Fact]
    public void Vod_and_episode_keep_container()
    {
        Assert.Equal("http://host:8080/movie/user/p%40ss/7.mkv", StreamUrls.Movie(Line, new Movie { StreamId = 7, Extension = "mkv" }));
        Assert.Equal("http://host:8080/series/user/p%40ss/8.mp4", StreamUrls.Episode(Line, new Episode { Id = 8, Extension = "" }));
    }

    [Fact]
    public void Catchup_uses_panel_zone_and_rounds_minutes_up()
    {
        var zone = TimeZoneInfo.CreateCustomTimeZone("cet", TimeSpan.FromHours(1), "cet", "cet");
        var start = new DateTimeOffset(2026, 12, 24, 19, 0, 0, TimeSpan.Zero);
        var urls = StreamUrls.Catchup(Line, new LiveChannel { StreamId = 5 }, start, start.AddMinutes(44.5), zone);
        Assert.Equal("http://host:8080/timeshift/user/p%40ss/45/2026-12-24:20-00/5.ts", urls[0]);
        Assert.Contains("timeshift.php", urls[1]);
        Assert.EndsWith("/5.m3u8", urls[2]);
    }

    [Fact]
    public void Catchup_window_respects_archive_days()
    {
        var now = DateTimeOffset.UtcNow;
        var ch = new LiveChannel { HasArchive = true, ArchiveDays = 3 };
        Assert.True(StreamUrls.CatchupAvailable(ch, now.AddDays(-2), now));
        Assert.False(StreamUrls.CatchupAvailable(ch, now.AddDays(-4), now));
        Assert.False(StreamUrls.CatchupAvailable(ch, now.AddMinutes(5), now));
        Assert.False(StreamUrls.CatchupAvailable(ch with { HasArchive = false }, now.AddHours(-1), now));
    }

    [Fact]
    public void Live_format_follows_what_the_line_allows()
    {
        var hlsOnly = new AccountInfo { AllowedOutputFormats = new[] { "m3u8" } };
        Assert.Equal(StreamUrls.LiveFormat.Hls, StreamUrls.PreferredLiveFormat(hlsOnly, StreamUrls.LiveFormat.Ts));
        var both = new AccountInfo { AllowedOutputFormats = new[] { "m3u8", "ts" } };
        Assert.Equal(StreamUrls.LiveFormat.Ts, StreamUrls.PreferredLiveFormat(both, StreamUrls.LiveFormat.Ts));
        Assert.Equal(StreamUrls.LiveFormat.Hls, StreamUrls.PreferredLiveFormat(both, StreamUrls.LiveFormat.Hls));
    }

    [Fact]
    public void Redact_hides_password()
    {
        Assert.DoesNotContain("p@ss", StreamUrls.Redact(StreamUrls.Movie(Line, new Movie { StreamId = 1 }), Line));
        Assert.DoesNotContain("p%40ss", StreamUrls.Redact(StreamUrls.Movie(Line, new Movie { StreamId = 1 }), Line));
    }

    [Fact]
    public void Api_url_escapes_credentials()
    {
        Assert.Equal("http://host:8080/player_api.php?username=user&password=p%40ss&action=get_vod_info&vod_id=3",
            XtreamClient.ApiUrl(Line, "get_vod_info", new Dictionary<string, string> { ["vod_id"] = "3" }));
    }

    [Theory]
    [InlineData("http://line.example:8080/get.php?username=enk&password=s3cr3t&type=m3u_plus&output=ts", "http://line.example:8080", "enk", "s3cr3t")]
    [InlineData("https://line.example/player_api.php?username=a%2Bb&password=x", "https://line.example", "a+b", "x")]
    public void Credentialled_links_become_xtream(string paste, string server, string user, string pass)
    {
        var r = Assert.IsType<SetupLink.Xtream>(SetupLink.Parse(paste));
        Assert.Equal(server, r.Server);
        Assert.Equal(user, r.Username);
        Assert.Equal(pass, r.Password);
    }

    [Fact]
    public void Welcome_email_block_pasted_whole()
    {
        var r = Assert.IsType<SetupLink.Xtream>(SetupLink.Parse("""
            Your EnkTel line is ready!
            Username: enktel_demo
            Password: 8fj3:kd92
            Server address: http://host:8080
            """));
        Assert.Equal("http://host:8080", r.Server);
        Assert.Equal("enktel_demo", r.Username);
        Assert.Equal("8fj3:kd92", r.Password);
    }

    [Fact]
    public void Bare_server_asks_for_credentials_and_typed_ones_win()
    {
        Assert.IsType<SetupLink.NeedsCredentials>(SetupLink.Parse("host.example:8080"));
        var r = Assert.IsType<SetupLink.Xtream>(SetupLink.Parse("http://h:1/get.php?username=a&password=b", "typed", "pw"));
        Assert.Equal("typed", r.Username);
        Assert.Equal("pw", r.Password);
    }

    [Fact]
    public void Credentials_alone_use_the_default_server_only_when_there_is_one()
    {
        var r = Assert.IsType<SetupLink.Xtream>(SetupLink.Parse("", "u", "p", "https://x-api.cc"));
        Assert.Equal("https://x-api.cc", r.Server);
        Assert.IsType<SetupLink.Unrecognised>(SetupLink.Parse("", "u", "p", ""));
        Assert.IsType<SetupLink.Unrecognised>(SetupLink.Parse(""));
    }
}
