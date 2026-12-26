package tv.enktel.app.data.diag

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import tv.enktel.app.data.arr
import tv.enktel.app.data.bool
import tv.enktel.app.data.db.Profile
import tv.enktel.app.data.get
import tv.enktel.app.data.int
import tv.enktel.app.data.long
import tv.enktel.app.data.str
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs the panel diagnostics.
 *
 * Split from [SettingsAdvisor] on purpose: this layer only measures, and every
 * failure it meets becomes a recorded fact rather than an exception thrown at
 * the UI. A diagnostic tool that dies when the thing it is diagnosing is
 * broken would be useless precisely when it is needed.
 *
 * Network cost is the design constraint. A full pass reads a few kilobytes per
 * stream — never a whole file — and results are cached by [DiagnosticsCache]
 * so re-opening the panel does not re-probe the line.
 *
 * And it never uses more than one of the line's connections. Stream checks
 * run one after another through [LineSession], each closed before the next
 * opens, and none run at all while this device is playing or downloading or
 * the panel says every connection is already taken elsewhere.
 */
object PanelDoctor {

    /** Bytes pulled from the head of a stream. Enough for EBML + magic bytes. */
    private const val HEAD_BYTES = 8 * 1024
    private const val REQUEST_TIMEOUT_MS = 12_000L
    private const val READ_TIMEOUT_MS = 8_000L

    /**
     * Gap between closing one stream and opening the next.
     *
     * Panels free a session somewhere between the instant the socket closes
     * and a few seconds later, and there is no way to ask which. The player
     * waits [tv.enktel.app.player.ZapPlan.RELEASE_GRACE_MS] because a viewer
     * holding channel-up feels every millisecond; a diagnostic does not, so it
     * waits long enough that the panel has certainly let go of the last probe
     * before the next one arrives. Without it, the VOD check could land while
     * the panel still counted the live check, and on a one-connection line be
     * refused for a limit the doctor itself had just used up.
     */
    internal const val SETTLE_MS = 1_500L

    /** Where the stream checks get their samples from. */
    data class Samples(
        val liveUrl: String? = null,
        val liveName: String = "",
        val vodUrl: String? = null,
        val vodName: String = "",
        /** Catch-up URLs in the order the player tries them ([CatchupUrls.candidates]). */
        val catchupUrls: List<String> = emptyList(),
        val catchupChannel: String = "",
        /** The channel's own scheme, as the player reads it ([CatchupUrls.schemeOf]). */
        val catchupScheme: CatchupScheme = CatchupScheme.UNKNOWN,
        val channelsWithArchive: Int = 0,
    )

    suspend fun run(
        http: OkHttpClient,
        profile: Profile,
        xtream: tv.enktel.app.data.xtream.XtreamClient?,
        samples: Samples,
        nowProgrammes: List<Pair<Long, Long>>,
        settings: PlaybackSettings,
        /** Asked before every stream open, not once: playback or a download
         *  can start part-way through a run, and the next probe must notice. */
        playbackHoldsLine: () -> Boolean = { false },
        downloadsActive: () -> Boolean = { false },
        onProgress: (String) -> Unit = {},
    ): PanelReport = withContext(Dispatchers.IO) {
        // A client of its own for stream probes, with no connection pool.
        //
        // The shared pool keeps a finished socket open for reuse, and an open
        // socket to a /live or /movie path is how an Xtream panel decides the
        // line is in use (see PlaybackSession's teardown). A probe that left
        // one behind would hold a connection after the report was on screen —
        // the next thing the viewer played would be refused by the doctor's
        // leftover. With nothing kept idle, every probe socket closes when its
        // response does.
        val client = http.newBuilder()
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()

        onProgress("Reading account…")
        val login = if (xtream != null && profile.kind == "xtream") {
            runCatching { xtream.login(profile) }
        } else null
        val account = when {
            login == null -> AccountFacts()
            login.isSuccess -> parseAccount(login.getOrNull())
            else -> AccountFacts(
                queried = true,
                error = login.exceptionOrNull()?.message ?: "panel did not answer",
            )
        }

        onProgress("Reading line structure…")
        val structure = probeStructure(profile, xtream)

        onProgress("Auditing guide alignment…")
        val epg = runCatching {
            EpgOffset.audit(account.serverNowMs, System.currentTimeMillis(), nowProgrammes)
        }.getOrElse { EpgOffset.Audit(error = it.message) }

        val line = LineSession(client, profile, xtream) {
            DiagnosticLine.streamBlockReason(playbackHoldsLine(), downloadsActive(), account)
        }

        var live: ContainerFacts? = null
        var vod: ContainerFacts? = null
        var catchup = CatchupFacts(
            channelsWithArchive = samples.channelsWithArchive,
            channelName = samples.catchupChannel,
            error = if (samples.channelsWithArchive == 0) {
                "No channel in the catalogue advertises an archive window."
            } else null,
        )

        // Strictly one after another. Each check opens one stream, reads a few
        // kilobytes, closes it, and the next waits SETTLE_MS before opening.
        if (line.canOpen()) {
            samples.liveUrl?.let {
                onProgress("Inspecting live stream…")
                live = inspect(line, it, live = true).copy(sampleName = samples.liveName)
            }
        }
        if (line.canOpen()) {
            samples.vodUrl?.let {
                onProgress("Inspecting VOD container…")
                vod = inspect(line, it, live = false).copy(sampleName = samples.vodName)
            }
        }
        if (line.canOpen() && samples.catchupUrls.isNotEmpty()) {
            onProgress("Testing catch-up…")
            catchup = probeCatchup(line, samples, catchup)
        }

        val lineUse = line.summary()
        val changes = SettingsAdvisor.advise(settings, live, vod, catchup, account, lineUse)
        val notes = SettingsAdvisor.notes(live, vod) + SettingsAdvisor.accountNotes(account, lineUse)

        PanelReport(
            profileId = profile.id,
            ranAtMs = System.currentTimeMillis(),
            account = account,
            lineUse = lineUse,
            structure = structure,
            epg = epg,
            live = live,
            vod = vod,
            catchup = catchup,
            settingsAtRun = settings,
            changes = changes,
            notes = notes,
        )
    }

    /**
     * The line, as the stream checks see it: one connection, opened only when
     * nothing else holds one, and given back before the next is taken.
     *
     * Counts every open and the most ever open together, so the report can
     * show the reader it never went above one rather than ask to be believed.
     */
    internal class LineSession(
        private val client: OkHttpClient,
        private val profile: Profile,
        private val xtream: tv.enktel.app.data.xtream.XtreamClient?,
        private val blockReason: () -> String?,
    ) {
        private val open = AtomicInteger(0)
        private var opens = 0
        private var peak = 0
        private var lastClosedNs = 0L
        var skipped: String? = null
            private set
        var limitHit = false
            private set

        /** False once anything says the line is not ours to use. */
        fun canOpen(): Boolean {
            if (skipped != null || limitHit) return false
            blockReason()?.let { skipped = it; return false }
            return true
        }

        /**
         * One stream request: waits out the settle gap, re-checks that the line
         * is free, opens, hands the response to [read], and closes it.
         * Returns null when the line was not free, so nothing was opened.
         */
        suspend fun <T> stream(request: Request, read: (Response) -> T): T? {
            if (opens > 0) {
                val waitedMs = (System.nanoTime() - lastClosedNs) / 1_000_000
                if (waitedMs < PanelDoctor.SETTLE_MS) delay(PanelDoctor.SETTLE_MS - waitedMs)
            }
            if (!canOpen()) return null
            val withClose = request.newBuilder()
                // Belt and braces with the pool-less client: tell the server
                // too, so a proxy in between does not keep the socket warm.
                .header("Connection", "close")
                .build()
            val now = open.incrementAndGet()
            opens++
            if (now > peak) peak = now
            return try {
                val call = client.newCall(withClose)
                runInterruptible { call.execute() }.use { r ->
                    val out = read(r)
                    if (r.code in setOf(403, 429, 458, 509) && isLimit(r.code)) limitHit = true
                    out
                }
            } finally {
                open.decrementAndGet()
                lastClosedNs = System.nanoTime()
            }
        }

        private suspend fun isLimit(code: Int): Boolean {
            val api = xtream
            val recheck = if (code == 403 && api != null && profile.kind == "xtream") {
                runCatching { PanelDoctor.parseAccount(api.login(profile)) }.getOrNull()
            } else null
            return DiagnosticLine.isLimitAnswer(code, recheck)
        }

        fun summary() = LineUse(
            streamOpens = opens,
            peakConcurrent = peak,
            skippedReason = skipped,
            limitHit = limitHit,
        )
    }

    /** The login answer as account facts. Pure, for the tests. */
    internal fun parseAccount(login: JsonElement?): AccountFacts {
        val ui = login.get("user_info")
        val si = login.get("server_info")
        if (ui == null) {
            return AccountFacts(queried = true, error = "The panel's login answer had no account details.")
        }
        return AccountFacts(
            queried = true,
            status = ui.str("status").orEmpty(),
            expiresAtMs = (ui.long("exp_date") ?: 0L) * 1000L,
            isTrial = ui.bool("is_trial"),
            activeConnections = ui.int("active_cons") ?: -1,
            maxConnections = ui.int("max_connections") ?: 0,
            allowedFormats = ui.get("allowed_output_formats").arr()
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() }
                ?.filter { it.isNotBlank() }
                .orEmpty(),
            serverTimezone = si.str("timezone").orEmpty(),
            // Panels report this as `timestamp_now` (epoch seconds) and/or
            // `time_now` (formatted). The epoch form is the usable one.
            serverNowMs = (si.long("timestamp_now") ?: 0L) * 1000L,
        )
    }

    /**
     * Asks the panel what it thinks it serves, via the Xtream API.
     *
     * `container_extension` on get_vod_streams is the panel's own declaration
     * of each title's container, which is worth having next to the bytes we
     * actually pull — a library that says "mkv" while serving MP4 (or the
     * reverse) explains a whole class of playback failure.
     *
     * Read a row at a time through [XtreamClient.mapArray]. This used to load
     * both lists whole as JSON trees, which cost about seven times the size of
     * the download in memory — a big line's VOD list alone runs past what a
     * phone gives the app, so the doctor could crash on exactly the lines that
     * most needed it.
     */
    private suspend fun probeStructure(
        profile: Profile,
        xtream: tv.enktel.app.data.xtream.XtreamClient?,
    ): LineStructure {
        if (xtream == null || profile.kind != "xtream") return LineStructure()
        return try {
            val containers = mutableMapOf<String, Int>()
            var archive = 0
            var liveCount = 0
            var vodCount = 0
            runCatching {
                xtream.mapArray<Unit>(profile, "get_vod_streams") { row, _ ->
                    vodCount++
                    val ext = row.str("container_extension").orEmpty().lowercase()
                    if (ext.isNotBlank()) containers[ext] = (containers[ext] ?: 0) + 1
                    null
                }
            }
            runCatching {
                xtream.mapArray<Unit>(profile, "get_live_streams") { row, _ ->
                    liveCount++
                    val days = row.int("tv_archive_duration") ?: row.int("tv_archive") ?: 0
                    if (days > 0) archive++
                    null
                }
            }
            LineStructure(
                queried = true,
                liveCount = liveCount,
                vodCount = vodCount,
                vodContainers = containers,
                archiveCount = archive,
            )
        } catch (e: Exception) {
            LineStructure(queried = true, error = e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * Reads the head of [url] and its range behaviour.
     *
     * One request does double duty: `Range: bytes=0-N` both fetches the magic
     * bytes and tells us whether the server honours ranges at all, and its
     * headers carry the `Accept-Ranges` claim a separate HEAD used to fetch —
     * at the price of a second stream open.
     */
    private suspend fun inspect(line: LineSession, url: String, live: Boolean): ContainerFacts {
        val startNs = System.nanoTime()
        class Head(
            val code: Int,
            val contentType: String,
            val contentRange: String,
            val contentLength: Long,
            val chunked: Boolean,
            val keepAlive: Boolean,
            val acceptRanges: Boolean,
            val bytes: ByteArray,
        )
        val head = try {
            line.stream(
                Request.Builder()
                    .url(url)
                    .header("User-Agent", tv.enktel.app.DEFAULT_UA)
                    .header("Range", "bytes=0-${HEAD_BYTES - 1}")
                    .header("Accept-Encoding", "identity")
                    .get()
                    .build(),
            ) { r ->
                Head(
                    code = r.code,
                    contentType = r.header("Content-Type").orEmpty(),
                    contentRange = r.header("Content-Range").orEmpty(),
                    contentLength = r.header("Content-Length")?.toLongOrNull() ?: -1L,
                    chunked = r.header("Transfer-Encoding").orEmpty().contains("chunked", true),
                    keepAlive = !r.header("Connection").orEmpty().equals("close", true),
                    acceptRanges = r.header("Accept-Ranges").orEmpty().contains("bytes", true),
                    bytes = try {
                        r.body.byteStream().use { s -> s.readNBytesCompat(HEAD_BYTES) }
                    } catch (_: Exception) {
                        ByteArray(0)
                    },
                )
            }
        } catch (e: Exception) {
            return ContainerFacts(url = url, error = e.message ?: e.javaClass.simpleName)
        } ?: return ContainerFacts(url = url, error = line.skipped ?: "Not checked.")

        val code = head.code
        val bytes = head.bytes
        val contentType = head.contentType
        val ttfbMs = (System.nanoTime() - startNs) / 1_000_000
        val total = head.contentRange.substringAfterLast('/', "").trim().toLongOrNull()
            ?: head.contentLength.takeIf { it > 0 } ?: 0L
        val partial = code == 206

        val detected = detectContainer(bytes, contentType)
        // An HLS "container" is a text playlist, so it can be inspected
        // directly — variants, discontinuities, and audio groups that point
        // nowhere are all visible without playing anything.
        val hls = if (detected == "HLS") {
            runCatching { HlsInspector.parse(String(bytes, Charsets.UTF_8)) }.getOrNull()
        } else null
        val mkv = if (detected == "MATROSKA" || detected == "WEBM") {
            runCatching { Ebml.parseHead(bytes) }.getOrNull()
        } else null

        // Only worth a second request when the first proved ranges work and we
        // know how big the file is. Never for live: a live stream has no middle.
        val midOk = if (!live && partial && total > HEAD_BYTES * 2L && line.canOpen()) {
            probeMidFileRange(line, url, total)
        } else false

        val urlExt = url.substringBefore('?').substringAfterLast('.', "").lowercase()
        val mismatch = when (urlExt) {
            "mp4", "m4v" -> detected == "MATROSKA" || detected == "WEBM"
            "mkv" -> detected == "MP4"
            else -> false
        }

        val expectedMime = expectedMimeFor(detected)
        val mimeOk = expectedMime.isEmpty() || contentType.isBlank() ||
            expectedMime.split('|').any { contentType.contains(it, ignoreCase = true) }

        return ContainerFacts(
            url = url,
            declaredContentType = contentType,
            detected = detected,
            mismatch = mismatch,
            mimeCorrect = mimeOk,
            mimeExpected = if (mimeOk) "" else expectedMime.replace('|', '/'),
            chunked = head.chunked,
            keepAlive = head.keepAlive,
            hls = hls,
            ttfbMs = ttfbMs,
            matroska = mkv,
            range = RangeSupport(
                tested = true,
                acceptRangesHeader = head.acceptRanges,
                partialContent = partial,
                totalBytes = total,
                midFileSeekOk = midOk,
                httpCode = code,
            ),
            error = when {
                code in 200..299 -> null
                line.limitHit -> "HTTP $code — the panel refused it for the connection limit"
                else -> "HTTP $code"
            },
        )
    }

    /**
     * Asks for a range in the middle of the file and checks the server put us
     * there. Servers that answer 206 for `bytes=0-` but ignore a non-zero
     * offset are common enough to be worth catching — they present as "seek
     * jumps back to the start", which looks exactly like a player bug.
     */
    private suspend fun probeMidFileRange(line: LineSession, url: String, total: Long): Boolean {
        val start = total / 2
        return try {
            line.stream(
                Request.Builder()
                    .url(url)
                    .header("User-Agent", tv.enktel.app.DEFAULT_UA)
                    .header("Range", "bytes=$start-${start + 1023}")
                    .header("Accept-Encoding", "identity")
                    .get()
                    .build(),
            ) { r ->
                // Bounded: a server that ignores the range answers 200 with
                // the whole film, and reading "the body" would pull it until
                // the timeout while holding the connection.
                try { r.body.byteStream().use { it.readNBytesCompat(1024) } } catch (_: Exception) {}
                r.code == 206 && parseRangeStart(r.header("Content-Range").orEmpty()) == start
            } ?: false
        } catch (_: Exception) {
            false
        }
    }

    /**
     * The Content-Type a correctly configured server sends for [detected].
     * Pipe-separated where more than one spelling is legitimate.
     */
    internal fun expectedMimeFor(detected: String): String = when (detected) {
        "HLS" -> "mpegurl"
        "MPEG-TS" -> "mp2t"
        "MATROSKA" -> "matroska"
        "WEBM" -> "webm"
        "MP4" -> "mp4"
        else -> ""
    }

    /**
     * Which catch-up scheme a URL template implies.
     *
     * Panels advertise these inconsistently, and picking the wrong one is why
     * catch-up "works" on one line and 404s on another that looks identical.
     */
    internal fun detectCatchupScheme(template: String?, xtreamStyleUrl: String?): CatchupScheme = when {
        template.isNullOrBlank() && !xtreamStyleUrl.isNullOrBlank() -> CatchupScheme.XTREAM_TIMESHIFT
        template.isNullOrBlank() -> CatchupScheme.UNKNOWN
        template.contains("\${'$'}{start}") || template.contains("utc=") ||
            template.contains("start=") -> CatchupScheme.APPEND
        template.contains("timeshift", true) -> CatchupScheme.XTREAM_TIMESHIFT
        template.contains("shift", true) -> CatchupScheme.SHIFT
        template.contains("archive", true) || template.contains("flussonic", true) ->
            CatchupScheme.FLUSSONIC
        else -> CatchupScheme.DEFAULT
    }

    /** `bytes 12345-13000/99999` → 12345. Null when unparseable. */
    internal fun parseRangeStart(contentRange: String): Long? =
        contentRange.substringAfter("bytes", "")
            .trim()
            .substringBefore('-')
            .trim()
            .toLongOrNull()

    /** Container from magic bytes, falling back to the declared type. */
    internal fun detectContainer(bytes: ByteArray, contentType: String): String {
        if (bytes.size >= 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            // EBML header — Matroska and WebM share it; DocType separates them.
            if (b0 == 0x1A && b1 == 0x45 && b2 == 0xDF && b3 == 0xA3) {
                val doc = runCatching { Ebml.parseHead(bytes).docType }.getOrNull().orEmpty()
                return if (doc.equals("webm", true)) "WEBM" else "MATROSKA"
            }
            // MPEG-TS: 0x47 sync byte every 188 bytes.
            if (b0 == 0x47 &&
                (bytes.size <= 188 || (bytes[188].toInt() and 0xFF) == 0x47)
            ) return "MPEG-TS"
            // ISO-BMFF: 'ftyp' at offset 4.
            if (bytes.size >= 8 &&
                bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
                bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()
            ) return "MP4"
            // HLS playlists are text.
            val headText = String(bytes, 0, minOf(bytes.size, 64), Charsets.US_ASCII)
            if (headText.startsWith("#EXTM3U")) return "HLS"
        }
        return when {
            contentType.contains("mpegurl", true) -> "HLS"
            contentType.contains("matroska", true) -> "MATROSKA"
            contentType.contains("webm", true) -> "WEBM"
            contentType.contains("mp4", true) -> "MP4"
            contentType.contains("mp2t", true) -> "MPEG-TS"
            else -> "UNKNOWN"
        }
    }

    /**
     * Tries the catch-up URL shapes in the order the player does, one at a
     * time, and stops at the first that answers.
     *
     * This used to test a single guessed URL. The player walks several shapes
     * ([CatchupUrls.candidates]), so on a panel where only the second one
     * works the doctor reported the endpoint dead — and then suggested turning
     * time-shift off on a line where catch-up played fine.
     */
    private suspend fun probeCatchup(
        line: LineSession,
        samples: Samples,
        base: CatchupFacts,
    ): CatchupFacts {
        var tried = 0
        var lastCode = 0
        var lastError: String? = null
        for ((i, url) in samples.catchupUrls.withIndex()) {
            if (!line.canOpen()) break
            tried++
            val code = try {
                line.stream(
                    Request.Builder()
                        .url(url)
                        .header("User-Agent", tv.enktel.app.DEFAULT_UA)
                        .header("Range", "bytes=0-2047")
                        .get()
                        .build(),
                ) { r ->
                    try { r.body.byteStream().use { it.readNBytesCompat(2048) } } catch (_: Exception) {}
                    r.code
                }
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
                null
            } ?: continue
            lastCode = code
            if (code in 200..299) {
                return base.copy(
                    tested = true,
                    scheme = samples.catchupScheme,
                    available = true,
                    httpCode = code,
                    sampleUrl = url,
                    shapesTried = tried,
                    workingShape = i + 1,
                    conclusive = true,
                    error = null,
                )
            }
            if (line.limitHit) break
        }
        return base.copy(
            tested = tried > 0,
            scheme = samples.catchupScheme,
            available = false,
            httpCode = lastCode,
            sampleUrl = samples.catchupUrls.firstOrNull().orEmpty(),
            shapesTried = tried,
            conclusive = tried == samples.catchupUrls.size && !line.limitHit,
            error = when {
                line.limitHit -> "Stopped: the panel refused a check for the connection limit."
                tried < samples.catchupUrls.size -> line.skipped ?: lastError
                lastCode == 0 -> lastError ?: "No answer."
                else -> "None of the $tried URL shapes answered (last HTTP $lastCode)."
            },
        )
    }

    /** `readNBytes` is API 33; this app supports 23. */
    internal fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(minOf(max, 8192))
        val chunk = ByteArray(4096)
        var total = 0
        while (total < max) {
            val n = read(chunk, 0, minOf(chunk.size, max - total))
            if (n <= 0) break
            out.write(chunk, 0, n)
            total += n
        }
        return out.toByteArray()
    }
}
