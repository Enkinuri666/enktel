using System.Text.Json;
using EnkTel.Core.Epg;
using EnkTel.Core.Util;
using EnkTel.Core.Xtream;
using Xunit;

namespace EnkTel.Core.Tests;

public class XtreamParsingTests
{
    private static JsonElement J(string json) => JsonDocument.Parse(json).RootElement.Clone();

    [Fact]
    public void Account_reads_numbers_sent_as_strings_and_formats_as_array()
    {
        var a = XtreamClient.ParseAccount(J("""
        {"user_info":{"username":"u","auth":1,"status":"Active","exp_date":"1798761600","is_trial":"0",
          "active_cons":"0","created_at":"1700000000","max_connections":"2","allowed_output_formats":["m3u8","ts","rtmp"]},
         "server_info":{"url":"x-api.cc","port":"80","https_port":"443","server_protocol":"https","timezone":"Europe/Zagreb","timestamp_now":1766570000}}
        """));
        Assert.True(a.IsActive);
        Assert.Equal(2, a.MaxConnections);
        Assert.Equal(DateTimeOffset.FromUnixTimeSeconds(1798761600), a.Expires);
        Assert.Contains("ts", a.AllowedOutputFormats);
        Assert.Equal("Europe/Zagreb", a.ServerTimezone);
    }

    [Fact]
    public void Account_with_null_expiry_is_unlimited_and_auth_zero_is_refused()
    {
        var a = XtreamClient.ParseAccount(J("""{"user_info":{"auth":0,"status":"Disabled","exp_date":null}}"""));
        Assert.False(a.Authenticated);
        Assert.False(a.IsActive);
        Assert.Null(a.Expires);
    }

    [Fact]
    public void Not_a_panel_says_so()
    {
        Assert.Throws<XtreamException>(() => XtreamClient.ParseAccount(J("""{"hello":"world"}""")));
        Assert.Throws<XtreamException>(() => XtreamClient.ParseAccount(J("[]")));
    }

    [Fact]
    public void Live_stream_with_category_ids_and_archive()
    {
        var c = XtreamClient.ParseLive(J("""
        {"num":3,"name":" HRT 1 HD ","stream_type":"live","stream_id":"1234","stream_icon":"http://l/h.png",
         "epg_channel_id":"HRT1.hr","added":"1700000000","category_id":null,"category_ids":[45,12],
         "tv_archive":1,"tv_archive_duration":"7","direct_source":""}
        """))!;
        Assert.Equal(1234, c.StreamId);
        Assert.Equal("HRT 1 HD", c.Name);
        Assert.Equal("45", c.CategoryId);
        Assert.True(c.HasArchive);
        Assert.Equal(7, c.ArchiveDays);
    }

    [Fact]
    public void Row_without_id_is_skipped()
    {
        Assert.Null(XtreamClient.ParseLive(J("""{"name":"x"}""")));
        Assert.Null(XtreamClient.ParseMovie(J("""{"name":"x","stream_id":0}""")));
    }

    [Fact]
    public void Movie_year_from_field_or_title()
    {
        var a = XtreamClient.ParseMovie(J("""{"stream_id":1,"name":"Kauboji (2013)","rating":"7.1","container_extension":"mkv"}"""))!;
        Assert.Equal("2013", a.Year);
        Assert.Equal("mkv", a.Extension);
        Assert.Equal(7.1, a.Rating, 3);
        var b = XtreamClient.ParseMovie(J("""{"stream_id":2,"name":"X","year":"2024"}"""))!;
        Assert.Equal("2024", b.Year);
    }

    [Fact]
    public void Series_info_with_episodes_as_object_keyed_by_season()
    {
        var s = new SeriesItem { SeriesId = 9, Name = "Bitange i princeze" };
        var d = XtreamClient.ParseSeriesInfo(J("""
        {"seasons":[{"season_number":1,"name":"Sezona 1","cover":"c1"},{"season_number":3,"name":"Empty"}],
         "info":{"plot":"P","cast":"A, B","youtube_trailer":"dQw4w9WgXcQ"},
         "episodes":{"2":[{"id":"22","episode_num":"1","title":"S2E1","container_extension":"mkv","season":2,"info":{"duration_secs":"1500"}}],
                     "1":[{"id":"12","episode_num":2,"title":"S1E2","season":"1"},{"id":"11","episode_num":1,"title":"S1E1","season":1}]}}
        """), s);
        Assert.Equal(2, d.Seasons.Count);
        Assert.Equal(1, d.Seasons[0].Number);
        Assert.Equal("Sezona 1", d.Seasons[0].Name);
        Assert.Equal(new long[] { 11, 12 }, d.Seasons[0].Episodes.Select(e => e.Id));
        Assert.Equal(TimeSpan.FromSeconds(1500), d.Seasons[1].Episodes[0].Duration);
        Assert.Equal("https://www.youtube.com/watch?v=dQw4w9WgXcQ", d.TrailerUrl);
        Assert.Equal("P", d.Series.Plot);
    }

    [Fact]
    public void Series_info_with_episodes_as_array_of_arrays()
    {
        var d = XtreamClient.ParseSeriesInfo(J("""{"episodes":[[{"id":1,"episode_num":1,"title":"a"}],[{"id":2,"episode_num":1,"title":"b"}]]}"""), new SeriesItem { SeriesId = 1 });
        Assert.Equal(new[] { 1, 2 }, d.Seasons.Select(x => x.Number));
    }

    [Fact]
    public void Movie_info_reads_backdrop_array_and_codecs()
    {
        var d = XtreamClient.ParseMovieInfo(J("""
        {"info":{"plot":"Plot","duration_secs":5400,"backdrop_path":["http://b/1.jpg"],
                 "video":{"codec_name":"hevc","width":3840,"height":2160},"audio":{"codec_name":"eac3","channels":6}},
         "movie_data":{"stream_id":5,"container_extension":"mkv"}}
        """), new Movie { StreamId = 5, Name = "M", Extension = "mp4" });
        Assert.Equal("mkv", d.Movie.Extension);
        Assert.Equal(TimeSpan.FromMinutes(90), d.Duration);
        Assert.Equal("http://b/1.jpg", d.Backdrop);
        Assert.Equal("HEVC 3840×2160", d.VideoInfo);
        Assert.Equal("EAC3 6ch", d.AudioInfo);
    }

    [Fact]
    public void Movie_info_for_empty_answer_keeps_list_row()
    {
        var m = new Movie { StreamId = 5, Name = "M" };
        Assert.Same(m, XtreamClient.ParseMovieInfo(J("[]"), m).Movie);
    }

    [Fact]
    public void Short_epg_decodes_base64_and_prefers_timestamps()
    {
        var title = Convert.ToBase64String(System.Text.Encoding.UTF8.GetBytes("Dnevnik – Đakovo"));
        var rows = ProgrammeParser.FromListings(J($$"""
        {"epg_listings":[
          {"id":"1","title":"{{title}}","description":"","start":"2026-12-24 20:00:00","end":"2026-12-24 20:30:00","start_timestamp":"1766602800","stop_timestamp":"1766604600","has_archive":1},
          {"id":"1","title":"{{title}}","start_timestamp":"1766602800","stop_timestamp":"1766604600"},
          {"id":"2","title":"Plain title","start_timestamp":"1766604600","stop_timestamp":"1766604000"}
        ]}
        """), 77);
        var p = Assert.Single(rows);
        Assert.Equal("Dnevnik – Đakovo", p.Title);
        Assert.Equal(DateTimeOffset.FromUnixTimeSeconds(1766602800), p.Start);
        Assert.True(p.HasArchive);
        Assert.Equal(77, p.StreamId);
    }

    [Fact]
    public void Base64_lookalike_plain_text_is_left_alone()
    {
        Assert.Equal("News", Lenient.MaybeBase64("News"));
        Assert.Equal("Sport 1", Lenient.MaybeBase64("Sport 1"));
    }

    [Fact]
    public async Task Xmltv_keeps_only_window_and_channels_and_reads_offsets()
    {
        var xml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE tv SYSTEM "xmltv.dtd">
        <tv>
          <channel id="HRT1.hr"><display-name>HRT 1</display-name></channel>
          <programme start="20261224200000 +0100" stop="20261224203000 +0100" channel="HRT1.hr"><title lang="hr">Dnevnik</title><desc>Vijesti</desc></programme>
          <programme start="20261230200000 +0100" stop="20261230203000 +0100" channel="HRT1.hr"><title>Too late</title></programme>
          <programme start="20261224200000 +0100" stop="20261224203000 +0100" channel="Other"><title>Other</title></programme>
        </tv>
        """;
        using var ms = new MemoryStream(System.Text.Encoding.UTF8.GetBytes(xml));
        var from = new DateTimeOffset(2026, 12, 24, 0, 0, 0, TimeSpan.Zero);
        var r = await XmltvReader.ReadAsync(ms, new HashSet<string> { "HRT1.hr" }, from, from.AddDays(2));
        var p = Assert.Single(r["HRT1.hr"]);
        Assert.Equal("Dnevnik", p.Title);
        Assert.Equal(new DateTimeOffset(2026, 12, 24, 19, 0, 0, TimeSpan.Zero), p.Start.ToUniversalTime());
        Assert.False(r.ContainsKey("Other"));
    }

    [Fact]
    public async Task Xmltv_gzip_is_detected()
    {
        var xml = """<tv><programme start="20261224200000" stop="20261224210000" channel="a"><title>T</title></programme></tv>""";
        using var raw = new MemoryStream();
        using (var gz = new System.IO.Compression.GZipStream(raw, System.IO.Compression.CompressionLevel.Fastest, true))
            gz.Write(System.Text.Encoding.UTF8.GetBytes(xml));
        raw.Position = 0;
        var from = new DateTimeOffset(2026, 12, 24, 0, 0, 0, TimeSpan.Zero);
        var r = await XmltvReader.ReadAsync(raw, null, from, from.AddDays(1));
        Assert.Single(r["a"]);
    }
}
