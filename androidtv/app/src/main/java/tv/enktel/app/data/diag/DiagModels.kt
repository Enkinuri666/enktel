package tv.enktel.app.data.diag

/**
 * Results of the panel diagnostics.
 *
 * Every field is either a measured fact or an explicit "not determined".
 * Nothing here is inferred — the advisor in [SettingsAdvisor] is the only
 * place that turns facts into opinions, which keeps the probe layer honest
 * and the advice testable on its own.
 */

/** How a URL responded to a byte-range request. */
data class RangeSupport(
    val tested: Boolean = false,
    /** The ranged GET advertised `Accept-Ranges: bytes`. Advisory only —
     *  plenty of panels omit or lie about it while still honouring ranges.
     *
     *  This used to come from a separate HEAD request. On an Xtream panel a
     *  HEAD to a stream path is a stream open like any other, so it cost a
     *  whole extra connection to learn something the GET's own headers say. */
    val acceptRangesHeader: Boolean = false,
    /** Server answered 206 Partial Content to a ranged `GET`. This is the
     *  authoritative signal; the header is only corroboration. */
    val partialContent: Boolean = false,
    /** Total length known, either from Content-Range or Content-Length. */
    val totalBytes: Long = 0,
    /** A mid-file range came back at the offset we asked for. */
    val midFileSeekOk: Boolean = false,
    val httpCode: Int = 0,
    val error: String? = null,
) {
    /** True only when the *server* side of seeking is fully proven. */
    val usable: Boolean get() = partialContent && totalBytes > 0 && midFileSeekOk
}

/** What the first bytes of a stream actually are, regardless of its URL. */
data class ContainerFacts(
    val url: String = "",
    /** The channel or film the sample came from, so the reader can try it. */
    val sampleName: String = "",
    val declaredContentType: String = "",
    /** From magic bytes: MATROSKA / WEBM / MP4 / MPEG-TS / HLS / UNKNOWN. */
    val detected: String = "UNKNOWN",
    /** Set when the URL extension disagrees with the bytes on the wire. */
    val mismatch: Boolean = false,
    val matroska: Ebml.Head? = null,
    val range: RangeSupport = RangeSupport(),
    /** Content-Type is the one the spec expects for [detected]. */
    val mimeCorrect: Boolean = true,
    /** What the Content-Type should have been, when it is wrong. */
    val mimeExpected: String = "",
    /** `Transfer-Encoding: chunked` — no length, so no scrub bar. */
    val chunked: Boolean = false,
    val keepAlive: Boolean = false,
    /** Set when [detected] is HLS and the playlist parsed. */
    val hls: HlsInspector.Playlist? = null,
    /** Time to first byte, ms. Feeds the before/after comparison. */
    val ttfbMs: Long = 0,
    val error: String? = null,
)

/** Catch-up URL schemes an Xtream/M3U line can advertise. */
enum class CatchupScheme { UNKNOWN, XTREAM_TIMESHIFT, APPEND, SHIFT, FLUSSONIC, DEFAULT }

/**
 * What the Xtream API says the line carries, as distinct from what the bytes
 * on the wire turn out to be. The two disagreeing is itself a finding.
 */
data class LineStructure(
    val queried: Boolean = false,
    val liveCount: Int = 0,
    val vodCount: Int = 0,
    /** `container_extension` histogram from get_vod_streams, e.g. mkv=412, mp4=88. */
    val vodContainers: Map<String, Int> = emptyMap(),
    /** Channels advertising `tv_archive` / catchup-days. */
    val archiveCount: Int = 0,
    val error: String? = null,
) {
    /** The container the panel says most of its VOD library uses. */
    val dominantVodContainer: String?
        get() = vodContainers.maxByOrNull { it.value }?.key?.takeIf { it.isNotBlank() }
}

/** Whether the panel's catch-up/timeshift endpoint answers at all. */
data class CatchupFacts(
    val tested: Boolean = false,
    val scheme: CatchupScheme = CatchupScheme.UNKNOWN,
    val available: Boolean = false,
    val httpCode: Int = 0,
    /** Channels in the catalogue advertising an archive window. */
    val channelsWithArchive: Int = 0,
    val sampleUrl: String = "",
    /** Channel the sample was taken from, so the reader can try it themselves. */
    val channelName: String = "",
    /** URL shapes tried, in the order the player tries them. */
    val shapesTried: Int = 0,
    /** 1-based position of the shape that answered; 0 when none did. Above 1
     *  means the player's first guess fails on this line and it walks on. */
    val workingShape: Int = 0,
    /** True when every shape was tried, so a "no" is a real no rather than a
     *  run cut short by the line limit. */
    val conclusive: Boolean = false,
    val error: String? = null,
)

/**
 * What the panel says about the subscription itself, from the login answer.
 *
 * One `player_api.php` call that the app makes anyway — it is an API request,
 * not a stream, so it does not take one of the line's connections.
 */
data class AccountFacts(
    val queried: Boolean = false,
    /** `Active`, `Expired`, `Banned`, `Disabled`… as the panel spells it. */
    val status: String = "",
    /** 0 when the panel reports no expiry (unlimited). */
    val expiresAtMs: Long = 0,
    val isTrial: Boolean = false,
    /** Streams open on the line right now, across every device. */
    val activeConnections: Int = -1,
    /** The line's cap; 0 when the panel publishes none. */
    val maxConnections: Int = 0,
    /** `allowed_output_formats`, lower-cased: `m3u8`, `ts`, `rtmp`. Empty when
     *  the panel does not say, which means nothing is restricted. */
    val allowedFormats: List<String> = emptyList(),
    /** `server_info.timezone`, e.g. `Europe/Zagreb`. Blank when absent. */
    val serverTimezone: String = "",
    /** `server_info.timestamp_now` in ms; 0 when absent. */
    val serverNowMs: Long = 0,
    val error: String? = null,
) {
    val isActive: Boolean get() = status.equals("Active", ignoreCase = true)

    /** Every connection the line was sold is already in use elsewhere. */
    val lineFull: Boolean
        get() = maxConnections > 0 && activeConnections >= maxConnections

    fun daysLeft(nowMs: Long = System.currentTimeMillis()): Long? =
        if (expiresAtMs <= 0) null else (expiresAtMs - nowMs).floorDiv(86_400_000L)
}

/**
 * How the run used the line. Shown on the report so "one connection at a
 * time" is something the reader can check rather than take on trust.
 */
data class LineUse(
    /** Stream requests made (live, VOD, catch-up), each opened only after the
     *  previous one was closed. API calls are not counted: they are not streams. */
    val streamOpens: Int = 0,
    /** Most stream connections open at the same moment. Should always be 0 or 1. */
    val peakConcurrent: Int = 0,
    /** Why the stream checks were not run, when they were not. */
    val skippedReason: String? = null,
    /** The panel answered a probe the way it answers a line over its limit,
     *  so the remaining stream checks were stopped. */
    val limitHit: Boolean = false,
)

/** One setting the advisor wants changed, with the reason it thinks so. */
data class SettingChange(
    val key: String,
    val label: String,
    val current: String,
    val suggested: String,
    val reason: String,
) {
    val differs: Boolean get() = current != suggested
}

/** The settings the diagnostics actually touch. */
data class PlaybackSettings(
    val streamFormat: String = "hls",
    val bufferProfile: String = "balanced",
    val decoderMode: String = "hwplus",
    val vodForceMp4: Boolean = false,
    val liveShiftEnabled: Boolean = true,
    /** Blank = app default (VLC). */
    val customUserAgent: String = "",
    val vodBufferProfile: String = "auto",
    val liveBufferProfile: String = "auto",
    val vodMinBufferMs: Int = 25_000,
    val vodMaxBufferMs: Int = 120_000,
    val vodPlaybackMs: Int = 2_000,
    val vodRebufferMs: Int = 5_000,
    val liveMinBufferMs: Int = 2_000,
    val liveMaxBufferMs: Int = 8_000,
    val livePlaybackMs: Int = 500,
    val liveRebufferMs: Int = 1_500,
    val allocatorSizeKb: Int = 0,
)

/** A complete diagnostic pass. */
data class PanelReport(
    val profileId: Long = 0,
    val ranAtMs: Long = 0,
    val account: AccountFacts = AccountFacts(),
    val lineUse: LineUse = LineUse(),
    val structure: LineStructure = LineStructure(),
    val epg: EpgOffset.Audit = EpgOffset.Audit(),
    val live: ContainerFacts? = null,
    val vod: ContainerFacts? = null,
    val catchup: CatchupFacts = CatchupFacts(),
    val settingsAtRun: PlaybackSettings = PlaybackSettings(),
    val changes: List<SettingChange> = emptyList(),
    val notes: List<String> = emptyList(),
    val error: String? = null,
) {
    val suggestedChanges: List<SettingChange> get() = changes.filter { it.differs }
    val healthy: Boolean get() = error == null && suggestedChanges.isEmpty()

    /** Compact score used to say whether a re-run improved anything. */
    val score: Int
        get() {
            var s = 0
            if (live?.error == null && live != null) s += 2
            if (vod?.error == null && vod != null) s += 2
            if (vod?.range?.usable == true) s += 3
            if (vod?.matroska?.seekable == true) s += 2
            if (catchup.available) s += 1
            s -= suggestedChanges.size
            return s
        }
}
