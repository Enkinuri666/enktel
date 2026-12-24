using System.Net;
using System.Text.Json;
using EnkTel.Core.Util;

namespace EnkTel.Core.Xtream;

public sealed class XtreamException : Exception
{
    public XtreamException(string message, Exception? inner = null) : base(message, inner) { }
}

/// <summary>
/// Client for the Xtream Codes <c>player_api.php</c> API, as served by the
/// Eagle 4K panel and every other XC-compatible panel.
///
/// Actions covered: account (no action), get_live_categories,
/// get_live_streams, get_vod_categories, get_vod_streams, get_vod_info,
/// get_series_categories, get_series, get_series_info, get_short_epg and
/// get_simple_data_table.
///
/// Large lists (get_vod_streams on a big line is tens of megabytes) are
/// read element by element off the socket and mapped as they arrive, so the
/// whole JSON document is never held at once.
/// </summary>
public sealed class XtreamClient
{
    /// <summary>
    /// Same default as the Android apps (data/net/UserAgents.kt). Many panels,
    /// Eagle 4K's included, answer a VLC user agent and refuse unknown ones.
    /// </summary>
    public const string DefaultUserAgent = "VLC/3.0.20 LibVLC/3.0.20";

    private static readonly JsonSerializerOptions JsonOpts = new() { AllowTrailingCommas = true };
    private readonly HttpClient _http;

    public XtreamClient(HttpClient http) { _http = http; }

    public static HttpClient CreateHttpClient(string? userAgent = null, TimeSpan? timeout = null)
    {
        var handler = new SocketsHttpHandler
        {
            AutomaticDecompression = DecompressionMethods.All,
            PooledConnectionLifetime = TimeSpan.FromMinutes(5),
            ConnectTimeout = TimeSpan.FromSeconds(15),
            AllowAutoRedirect = true,
            MaxAutomaticRedirections = 8,
        };
        var http = new HttpClient(handler) { Timeout = timeout ?? TimeSpan.FromSeconds(90) };
        http.DefaultRequestHeaders.UserAgent.ParseAdd(string.IsNullOrWhiteSpace(userAgent) ? DefaultUserAgent : userAgent);
        return http;
    }

    internal static string ApiUrl(XtreamLine l, string? action, IReadOnlyDictionary<string, string>? extra = null)
    {
        var url = $"{l.Server.TrimEnd('/')}/player_api.php?username={Uri.EscapeDataString(l.Username)}&password={Uri.EscapeDataString(l.Password)}";
        if (action != null) url += "&action=" + action;
        if (extra != null)
            foreach (var (k, v) in extra) url += $"&{k}={Uri.EscapeDataString(v)}";
        return url;
    }

    private async Task<HttpResponseMessage> SendAsync(XtreamLine l, string? action, IReadOnlyDictionary<string, string>? extra, CancellationToken ct)
    {
        HttpResponseMessage resp;
        try
        {
            resp = await _http.GetAsync(ApiUrl(l, action, extra), HttpCompletionOption.ResponseHeadersRead, ct).ConfigureAwait(false);
        }
        catch (HttpRequestException e)
        {
            throw new XtreamException($"Couldn't reach the server ({e.Message}).", e);
        }
        catch (TaskCanceledException e) when (!ct.IsCancellationRequested)
        {
            throw new XtreamException("The server took too long to answer.", e);
        }
        if (resp.StatusCode is HttpStatusCode.Unauthorized or HttpStatusCode.Forbidden)
        {
            resp.Dispose();
            throw new XtreamException("The server refused this username or password.");
        }
        if (!resp.IsSuccessStatusCode)
        {
            var code = (int)resp.StatusCode;
            resp.Dispose();
            throw new XtreamException($"The server answered with an error (HTTP {code}).");
        }
        return resp;
    }

    /// <summary>Reads a whole small response as a JSON tree. Null for an empty body.</summary>
    public async Task<JsonElement?> CallAsync(XtreamLine l, string? action, IReadOnlyDictionary<string, string>? extra = null, CancellationToken ct = default)
    {
        using var resp = await SendAsync(l, action, extra, ct).ConfigureAwait(false);
        var bytes = await resp.Content.ReadAsByteArrayAsync(ct).ConfigureAwait(false);
        if (bytes.Length == 0 || bytes.All(b => b is (byte)' ' or (byte)'\n' or (byte)'\r' or (byte)'\t')) return null;
        try
        {
            using var doc = JsonDocument.Parse(bytes, new JsonDocumentOptions { AllowTrailingCommas = true });
            return doc.RootElement.Clone();
        }
        catch (JsonException e)
        {
            throw new XtreamException("The server's answer wasn't valid data. It may not be an Xtream Codes panel.", e);
        }
    }

    /// <summary>
    /// Streams a top-level JSON array and maps each element. A panel that
    /// answers with an object or nothing (no content in that section) gives
    /// an empty list rather than an error.
    /// </summary>
    public async Task<List<T>> MapArrayAsync<T>(XtreamLine l, string action, Func<JsonElement, T?> map, IReadOnlyDictionary<string, string>? extra = null, CancellationToken ct = default)
        where T : class
    {
        using var resp = await SendAsync(l, action, extra, ct).ConfigureAwait(false);
        await using var stream = await resp.Content.ReadAsStreamAsync(ct).ConfigureAwait(false);
        var buffered = new BufferedStream(stream, 64 * 1024);
        // Peek the first non-space byte to tell an array from anything else.
        int first;
        do { first = buffered.ReadByte(); } while (first is ' ' or '\n' or '\r' or '\t' or 0xEF or 0xBB or 0xBF);
        if (first != '[') return new List<T>();
        var rest = new PrefixedStream((byte)first, buffered);
        var list = new List<T>();
        try
        {
            await foreach (var el in JsonSerializer.DeserializeAsyncEnumerable<JsonElement>(rest, JsonOpts, ct).ConfigureAwait(false))
            {
                var item = map(el);
                if (item != null) list.Add(item);
            }
        }
        catch (JsonException e)
        {
            if (list.Count == 0) throw new XtreamException($"The server's {action} list wasn't valid data.", e);
            // A truncated tail (panel closed the socket early) keeps what arrived.
        }
        return list;
    }

    // ---------------------------------------------------------------- account

    public async Task<AccountInfo> LoginAsync(XtreamLine l, CancellationToken ct = default)
    {
        var root = await CallAsync(l, null, null, ct).ConfigureAwait(false)
                   ?? throw new XtreamException("The server answered with nothing. Check the server address.");
        return ParseAccount(root);
    }

    internal static AccountInfo ParseAccount(JsonElement root)
    {
        if (root.ValueKind != JsonValueKind.Object)
            throw new XtreamException("That address doesn't answer like an Xtream Codes panel.");
        var ui = root.Prop("user_info");
        var si = root.Prop("server_info");
        if (ui is null || ui.Value.ValueKind != JsonValueKind.Object)
            throw new XtreamException("That address doesn't answer like an Xtream Codes panel.");
        var u = ui.Value;
        var auth = u.Bool("auth");
        var info = new AccountInfo
        {
            Authenticated = auth,
            Status = u.Str("status"),
            Message = u.Str("message"),
            Expires = Epoch(u.Long("exp_date")),
            Created = Epoch(u.Long("created_at")),
            IsTrial = u.Bool("is_trial"),
            MaxConnections = (int)u.Long("max_connections"),
            ActiveConnections = (int)u.Long("active_cons"),
            AllowedOutputFormats = u.StrList("allowed_output_formats"),
        };
        if (si is { ValueKind: JsonValueKind.Object } s)
        {
            info = info with
            {
                ServerUrl = s.Str("url"),
                ServerPort = s.Str("port"),
                HttpsPort = s.Str("https_port"),
                ServerProtocol = s.Str("server_protocol"),
                ServerTimezone = s.Str("timezone"),
                ServerTime = Epoch(s.Long("timestamp_now")),
            };
        }
        return info;
    }

    private static DateTimeOffset? Epoch(long secs) => secs > 0 ? DateTimeOffset.FromUnixTimeSeconds(secs) : null;

    // ------------------------------------------------------------- categories

    public Task<List<Category>> LiveCategoriesAsync(XtreamLine l, CancellationToken ct = default) => CategoriesAsync(l, "get_live_categories", MediaKind.Live, ct);
    public Task<List<Category>> MovieCategoriesAsync(XtreamLine l, CancellationToken ct = default) => CategoriesAsync(l, "get_vod_categories", MediaKind.Movie, ct);
    public Task<List<Category>> SeriesCategoriesAsync(XtreamLine l, CancellationToken ct = default) => CategoriesAsync(l, "get_series_categories", MediaKind.Series, ct);

    private Task<List<Category>> CategoriesAsync(XtreamLine l, string action, MediaKind kind, CancellationToken ct) =>
        MapArrayAsync(l, action, e =>
        {
            var id = e.Str("category_id");
            return id.Length == 0 ? null : new Category(id, e.Str("category_name", "Other").Trim(), kind, e.Str("parent_id", "0"));
        }, null, ct);

    // ----------------------------------------------------------------- lists

    public Task<List<LiveChannel>> LiveStreamsAsync(XtreamLine l, CancellationToken ct = default) =>
        MapArrayAsync(l, "get_live_streams", ParseLive, null, ct);

    internal static LiveChannel? ParseLive(JsonElement e)
    {
        var id = e.Long("stream_id");
        if (id <= 0) return null;
        var cats = e.StrList("category_ids");
        var cat = e.Str("category_id");
        return new LiveChannel
        {
            StreamId = id,
            Number = (int)e.Long("num"),
            Name = e.Str("name").Trim(),
            Logo = e.Str("stream_icon"),
            EpgChannelId = e.Str("epg_channel_id"),
            CategoryId = cat.Length > 0 ? cat : cats.FirstOrDefault() ?? "",
            CategoryIds = cats.Count > 0 ? cats : (cat.Length > 0 ? new[] { cat } : Array.Empty<string>()),
            HasArchive = e.Bool("tv_archive"),
            ArchiveDays = (int)e.Long("tv_archive_duration"),
            IsAdult = e.Bool("is_adult"),
            DirectSource = e.Str("direct_source"),
            Added = e.Long("added"),
        };
    }

    public Task<List<Movie>> MoviesAsync(XtreamLine l, CancellationToken ct = default) =>
        MapArrayAsync(l, "get_vod_streams", ParseMovie, null, ct);

    internal static Movie? ParseMovie(JsonElement e)
    {
        var id = e.Long("stream_id");
        if (id <= 0) return null;
        var name = e.Str("name").Trim();
        return new Movie
        {
            StreamId = id,
            Name = name,
            Poster = e.Str("stream_icon"),
            Rating = e.Double("rating"),
            CategoryId = e.Str("category_id"),
            Extension = e.Str("container_extension", "mp4"),
            Added = e.Long("added"),
            Year = YearOf(e.Str("year"), name),
            TmdbId = e.Str("tmdb"),
            IsAdult = e.Bool("is_adult"),
            DirectSource = e.Str("direct_source"),
        };
    }

    public Task<List<SeriesItem>> SeriesAsync(XtreamLine l, CancellationToken ct = default) =>
        MapArrayAsync(l, "get_series", ParseSeries, null, ct);

    internal static SeriesItem? ParseSeries(JsonElement e)
    {
        var id = e.Long("series_id");
        if (id <= 0) return null;
        var name = e.Str("name").Trim();
        var release = e.Str("releaseDate");
        if (release.Length == 0) release = e.Str("release_date");
        return new SeriesItem
        {
            SeriesId = id,
            Name = name,
            Cover = e.Str("cover"),
            Plot = e.Str("plot"),
            Genre = e.Str("genre"),
            ReleaseDate = release,
            Rating = e.Double("rating"),
            CategoryId = e.Str("category_id"),
            LastModified = e.Long("last_modified"),
            Year = YearOf(e.Str("year").Length > 0 ? e.Str("year") : release, name),
        };
    }

    private static string YearOf(string field, string name)
    {
        if (field.Length >= 4 && int.TryParse(field[..4], out var y) && y is > 1900 and < 2100) return y.ToString();
        var m = System.Text.RegularExpressions.Regex.Match(name, @"\((19|20)\d{2}\)");
        return m.Success ? m.Value.Trim('(', ')') : "";
    }

    // --------------------------------------------------------------- details

    public async Task<MovieDetails> MovieInfoAsync(XtreamLine l, Movie m, CancellationToken ct = default)
    {
        var root = await CallAsync(l, "get_vod_info", new Dictionary<string, string> { ["vod_id"] = m.StreamId.ToString() }, ct).ConfigureAwait(false);
        return ParseMovieInfo(root, m);
    }

    internal static MovieDetails ParseMovieInfo(JsonElement? root, Movie m)
    {
        if (root is not { ValueKind: JsonValueKind.Object } r) return new MovieDetails { Movie = m };
        var info = r.Prop("info") is { ValueKind: JsonValueKind.Object } i ? i : default;
        var data = r.Prop("movie_data") is { ValueKind: JsonValueKind.Object } d ? d : default;
        string S(string k) => info.ValueKind == JsonValueKind.Object ? info.Str(k) : "";
        var secs = info.ValueKind == JsonValueKind.Object ? info.Long("duration_secs") : 0;
        var movie = m;
        if (data.ValueKind == JsonValueKind.Object)
        {
            var ext = data.Str("container_extension");
            if (ext.Length > 0) movie = movie with { Extension = ext };
        }
        var backdrop = "";
        if (info.ValueKind == JsonValueKind.Object && info.Prop("backdrop_path") is { } bp)
        {
            backdrop = bp.ValueKind == JsonValueKind.Array ? bp.EnumerateArray().Select(Lenient.AsString).FirstOrDefault(s => !string.IsNullOrEmpty(s)) ?? "" : Lenient.AsString(bp) ?? "";
        }
        return new MovieDetails
        {
            Movie = movie with { Poster = movie.Poster.Length > 0 ? movie.Poster : S("movie_image") },
            Plot = FirstNonEmpty(S("plot"), S("description")),
            Cast = FirstNonEmpty(S("cast"), S("actors")),
            Director = S("director"),
            Genre = S("genre"),
            ReleaseDate = FirstNonEmpty(S("releasedate"), S("release_date")),
            Duration = secs > 0 ? TimeSpan.FromSeconds(secs) : ParseDuration(S("duration")),
            TrailerUrl = TrailerUrl(S("youtube_trailer")),
            Backdrop = backdrop,
            Country = S("country"),
            VideoInfo = StreamInfo(info, "video"),
            AudioInfo = StreamInfo(info, "audio"),
        };
    }

    private static string StreamInfo(JsonElement info, string key)
    {
        if (info.ValueKind != JsonValueKind.Object || info.Prop(key) is not { ValueKind: JsonValueKind.Object } v) return "";
        var codec = v.Str("codec_name").ToUpperInvariant();
        if (key == "video")
        {
            var w = v.Long("width"); var h = v.Long("height");
            return w > 0 ? $"{codec} {w}×{h}" : codec;
        }
        var ch = v.Long("channels");
        return ch > 0 ? $"{codec} {ch}ch" : codec;
    }

    public async Task<SeriesDetails> SeriesInfoAsync(XtreamLine l, SeriesItem s, CancellationToken ct = default)
    {
        var root = await CallAsync(l, "get_series_info", new Dictionary<string, string> { ["series_id"] = s.SeriesId.ToString() }, ct).ConfigureAwait(false);
        return ParseSeriesInfo(root, s);
    }

    /// <summary>
    /// <c>episodes</c> is an object keyed by season number on most panels and
    /// a plain array of arrays on some; both are handled. Seasons with no
    /// episodes are dropped, because panels list empty placeholder seasons.
    /// </summary>
    internal static SeriesDetails ParseSeriesInfo(JsonElement? root, SeriesItem s)
    {
        if (root is not { ValueKind: JsonValueKind.Object } r) return new SeriesDetails { Series = s };
        var info = r.Prop("info") is { ValueKind: JsonValueKind.Object } i ? i : default;
        string S(string k) => info.ValueKind == JsonValueKind.Object ? info.Str(k) : "";

        var seasonMeta = new Dictionary<int, (string Name, string Cover)>();
        if (r.Prop("seasons") is { ValueKind: JsonValueKind.Array } sa)
        {
            foreach (var se in sa.EnumerateArray())
            {
                var n = (int)se.Long("season_number");
                seasonMeta[n] = (se.Str("name"), FirstNonEmpty(se.Str("cover_big"), se.Str("cover")));
            }
        }

        var bySeason = new SortedDictionary<int, List<Episode>>();
        void AddEpisode(JsonElement ep, int fallbackSeason)
        {
            var id = ep.Long("id");
            if (id <= 0) return;
            var season = (int)ep.Long("season", fallbackSeason);
            if (season <= 0) season = fallbackSeason;
            var epInfo = ep.Prop("info") is { ValueKind: JsonValueKind.Object } ei ? ei : default;
            string I(string k) => epInfo.ValueKind == JsonValueKind.Object ? epInfo.Str(k) : "";
            var secs = epInfo.ValueKind == JsonValueKind.Object ? epInfo.Long("duration_secs") : 0;
            var e = new Episode
            {
                Id = id,
                Season = season,
                Number = (int)ep.Long("episode_num"),
                Title = ep.Str("title").Trim(),
                Extension = ep.Str("container_extension", "mp4"),
                Plot = I("plot"),
                Image = FirstNonEmpty(I("movie_image"), I("cover_big")),
                Duration = secs > 0 ? TimeSpan.FromSeconds(secs) : ParseDuration(I("duration")),
                Rating = epInfo.ValueKind == JsonValueKind.Object ? epInfo.Double("rating") : 0,
                AirDate = FirstNonEmpty(I("air_date"), I("releasedate")),
                DirectSource = ep.Str("direct_source"),
            };
            if (!bySeason.TryGetValue(season, out var list)) bySeason[season] = list = new List<Episode>();
            list.Add(e);
        }

        if (r.Prop("episodes") is { } eps)
        {
            if (eps.ValueKind == JsonValueKind.Object)
            {
                foreach (var prop in eps.EnumerateObject())
                {
                    int.TryParse(prop.Name, out var sn);
                    if (prop.Value.ValueKind == JsonValueKind.Array)
                        foreach (var ep in prop.Value.EnumerateArray()) AddEpisode(ep, sn);
                }
            }
            else if (eps.ValueKind == JsonValueKind.Array)
            {
                var idx = 0;
                foreach (var group in eps.EnumerateArray())
                {
                    idx++;
                    if (group.ValueKind == JsonValueKind.Array)
                        foreach (var ep in group.EnumerateArray()) AddEpisode(ep, idx);
                    else if (group.ValueKind == JsonValueKind.Object) AddEpisode(group, 1);
                }
            }
        }

        var seasons = bySeason
            .Where(kv => kv.Value.Count > 0)
            .Select(kv =>
            {
                seasonMeta.TryGetValue(kv.Key, out var meta);
                var name = string.IsNullOrWhiteSpace(meta.Name) ? $"Season {kv.Key}" : meta.Name;
                var ordered = kv.Value.OrderBy(e => e.Number == 0 ? int.MaxValue : e.Number).ThenBy(e => e.Id).ToList();
                return new Season(kv.Key, name, meta.Cover ?? "", ordered);
            })
            .ToList();

        var backdrop = "";
        if (info.ValueKind == JsonValueKind.Object && info.Prop("backdrop_path") is { } bp)
            backdrop = bp.ValueKind == JsonValueKind.Array ? bp.EnumerateArray().Select(Lenient.AsString).FirstOrDefault(x => !string.IsNullOrEmpty(x)) ?? "" : Lenient.AsString(bp) ?? "";

        var series = s with
        {
            Plot = FirstNonEmpty(S("plot"), s.Plot),
            Genre = FirstNonEmpty(S("genre"), s.Genre),
            Cover = FirstNonEmpty(s.Cover, S("cover")),
        };
        return new SeriesDetails
        {
            Series = series,
            Cast = S("cast"),
            Director = S("director"),
            Backdrop = backdrop,
            TrailerUrl = TrailerUrl(S("youtube_trailer")),
            Seasons = seasons,
        };
    }

    // ------------------------------------------------------------------- EPG

    /// <summary>Now and next few programmes for one channel.</summary>
    public async Task<List<Epg.Programme>> ShortEpgAsync(XtreamLine l, long streamId, int limit = 10, CancellationToken ct = default)
    {
        var root = await CallAsync(l, "get_short_epg", new Dictionary<string, string> { ["stream_id"] = streamId.ToString(), ["limit"] = limit.ToString() }, ct).ConfigureAwait(false);
        return Epg.ProgrammeParser.FromListings(root, streamId);
    }

    /// <summary>
    /// The channel's full table, including past programmes with
    /// <c>has_archive</c>, which is what catch-up needs.
    /// </summary>
    public async Task<List<Epg.Programme>> FullEpgAsync(XtreamLine l, long streamId, CancellationToken ct = default)
    {
        var root = await CallAsync(l, "get_simple_data_table", new Dictionary<string, string> { ["stream_id"] = streamId.ToString() }, ct).ConfigureAwait(false);
        return Epg.ProgrammeParser.FromListings(root, streamId);
    }

    // ---------------------------------------------------------------- helpers

    private static string FirstNonEmpty(params string[] xs) => xs.FirstOrDefault(x => !string.IsNullOrWhiteSpace(x))?.Trim() ?? "";

    internal static TimeSpan ParseDuration(string s)
    {
        if (string.IsNullOrWhiteSpace(s)) return TimeSpan.Zero;
        if (TimeSpan.TryParse(s, System.Globalization.CultureInfo.InvariantCulture, out var t) && t.TotalHours < 24) return t;
        if (int.TryParse(s.Trim(), out var mins)) return TimeSpan.FromMinutes(mins);
        return TimeSpan.Zero;
    }

    /// <summary>Panels send a bare YouTube id, a full URL, or nothing.</summary>
    internal static string TrailerUrl(string raw)
    {
        var t = (raw ?? "").Trim();
        if (t.Length == 0) return "";
        if (t.StartsWith("http", StringComparison.OrdinalIgnoreCase)) return t;
        foreach (var c in t) if (!(char.IsAsciiLetterOrDigit(c) || c is '-' or '_')) return "";
        return $"https://www.youtube.com/watch?v={t}";
    }

    /// <summary>Lets the array reader put back the byte it peeked.</summary>
    private sealed class PrefixedStream : Stream
    {
        private readonly Stream _inner;
        private int _prefix;
        public PrefixedStream(byte prefix, Stream inner) { _prefix = prefix; _inner = inner; }
        public override bool CanRead => true;
        public override bool CanSeek => false;
        public override bool CanWrite => false;
        public override long Length => throw new NotSupportedException();
        public override long Position { get => throw new NotSupportedException(); set => throw new NotSupportedException(); }
        public override void Flush() { }
        public override int Read(byte[] buffer, int offset, int count)
        {
            if (count == 0) return 0;
            if (_prefix >= 0) { buffer[offset] = (byte)_prefix; _prefix = -1; return 1; }
            return _inner.Read(buffer, offset, count);
        }
        public override async ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken ct = default)
        {
            if (buffer.Length == 0) return 0;
            if (_prefix >= 0) { buffer.Span[0] = (byte)_prefix; _prefix = -1; return 1; }
            return await _inner.ReadAsync(buffer, ct).ConfigureAwait(false);
        }
        public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();
        public override void SetLength(long value) => throw new NotSupportedException();
        public override void Write(byte[] buffer, int offset, int count) => throw new NotSupportedException();
    }
}
