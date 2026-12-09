package tv.enktel.app.data.download

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.InterruptedIOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

/**
 * Custom OkHttp-based downloader tuned for throughput *and* survivability on
 * IPTV panels, which routinely reset long-lived connections mid-transfer.
 *
 * Strategy per download:
 *   1. Ranged probe (`Range: bytes=0-0`) → learn Content-Length + Accept-Ranges.
 *   2. If ranges are supported AND size ≥ [PARALLEL_MIN_BYTES]: split into up
 *      to [MAX_STREAMS] concurrent ranged GETs, each writing straight into its
 *      own offset of a pre-allocated file.
 *   3. Otherwise: single-stream download.
 *
 * ### Why this file was rewritten (v1.34.0)
 *
 * The first cut worked on a good day and fell over on a bad one. Three
 * concrete defects, all reported as "downloads are slow" or
 * "connection stopped by software side":
 *
 *  - **No retries.** A single `SocketException: Software caused connection
 *    abort` — which an overloaded panel throws routinely, often minutes into
 *    a transfer — failed the whole download and threw away every byte. Each
 *    range worker now retries with exponential backoff, restarting at the
 *    exact byte it stopped on rather than at the start of its segment.
 *  - **Serialised writes.** Every 512 KB block took a global lock and did
 *    `RandomAccessFile.seek()` + `write()`, so the four "parallel" streams
 *    took turns and thrashed the disk head. Writes now go through
 *    [FileChannel.write] with an explicit position, which is safe for
 *    concurrent use and needs no lock at all.
 *  - **Shared HTTP client.** Downloads ran on the app-wide OkHttp client,
 *    whose dispatcher allows only 5 concurrent requests per host. Four range
 *    workers plus ordinary catalogue/EPG traffic meant range GETs sat queued
 *    behind other calls. Downloads now get a dedicated dispatcher and
 *    connection pool (sharing the parent's socket factory and interceptors).
 *
 * Repeated aborts also shrink concurrency on the fly ([shrinkConcurrency]),
 * because a panel that keeps hanging up is usually enforcing a per-IP
 * connection cap — backing off to two streams, then one, gets the file down
 * where hammering it with four never would.
 *
 * Targets both a plain File (app-scoped external storage, USB, legacy public
 * folder) and a SAF DocumentFile (user-picked folder). Both get positional
 * writes, and therefore full parallelism and mid-file resume, wherever the
 * target can take them: a File always, a SAF document whenever its provider
 * hands out a read-write descriptor, which a provider over local storage
 * does. A provider that only streams falls back to sequential writes and
 * resumes by appending, as every SAF download used to.
 */
class ParallelDownloader(
    private val app: Context,
    baseHttp: OkHttpClient,
) {

    companion object {
        /** Upper bound on concurrent range fetches per file. Four saturates
         *  most residential downlinks while staying under the 4-8 per-IP
         *  connection caps typical of Xtream panels. */
        private const val MAX_STREAMS = 4
        /** Below this, connection setup costs more than parallelism saves. */
        private const val PARALLEL_MIN_BYTES = 8L * 1024 * 1024
        // Chunk sizing moved to DownloadPlan. It used to live here as a target
        // size and a per-worker ceiling on the count, which contradicted each
        // other above 512 MB: the ceiling won, the size grew to hundreds of
        // megabytes, and the last connection standing was left alone with all
        // of it. That is the download that starts fast and decays.
        /** 256 KB read buffer: syscall overhead is already negligible here and
         *  smaller blocks keep progress (and pause latency) responsive. */
        private const val READ_BUFFER_BYTES = 256 * 1024
        /** Flush progress to the caller at most this often, by bytes… */
        private const val PROGRESS_TICK_BYTES = 4L * 1024 * 1024
        /** …and at most this often, by wall clock. */
        private const val PROGRESS_TICK_MS = 900L
        /** How often the resume record itself is rebuilt and stored. Slower
         *  than the progress tick on purpose — see [ProgressTicker.add]. */
        private const val STATE_TICK_MS = 5_000L
        /** Attempts per range worker, counted from its last real progress,
         *  before the download is declared failed. */
        private const val MAX_SEGMENT_ATTEMPTS = 6
        /** Hard ceiling on retry rounds for one chunk, so a server that keeps
         *  dribbling a few bytes and hanging up can't loop us forever. */
        private const val MAX_SEGMENT_ROUNDS = 200
        /** Aborts within this window of each other that trigger dropping one
         *  concurrent stream. */
        private const val ABORTS_BEFORE_SHRINK = 3
        /** Two aborts further apart than this are unrelated events, not a
         *  pattern — see [Throttle.noteAbort]. */
        private const val ABORT_WINDOW_MS = 20_000L
        /** Bytes an attempt must move to count as evidence the line is healthy
         *  at its current width. */
        private const val HEALTHY_TRANSFER_BYTES = 2L * 1024 * 1024
        /** Quiet, productive stretch before a retired stream is handed back. */
        private const val RECOVER_AFTER_MS = 60_000L
        /** Headroom left free after a download, so filling the volume doesn't
         *  take the rest of the device down with it. */
        private const val FREE_SPACE_MARGIN_BYTES = 128L * 1024 * 1024

        /**
         * Socket receive buffer asked for on every download connection.
         *
         * A single TCP connection cannot carry more than one receive window
         * per round trip. At the 64 KB a default window allows, a link with
         * 80 ms to the panel is capped near 6 Mbps however fast either end
         * is — the sender is idle, waiting for acknowledgements, and the
         * symptom is a steady rate that ignores the line's real speed.
         *
         * 4 MB is enough window for a far-away panel at a sensible rate. The
         * kernel may well grant less, and asking is free; it is set before
         * connect because window scaling is negotiated in the handshake and
         * cannot be raised afterwards. It matters most for exactly the case
         * that cannot open more sockets.
         */
        private const val RCV_BUFFER_BYTES = 4 * 1024 * 1024

        private fun humanBytes(b: Long): String {
            if (b <= 0) return "0 B"
            val units = arrayOf("B", "KB", "MB", "GB", "TB")
            var v = b.toDouble(); var u = 0
            while (v >= 1024 && u < units.lastIndex) { v /= 1024; u++ }
            return if (u == 0) "$b B" else "%.1f %s".format(v, units[u])
        }
    }

    /**
     * Dedicated client for download traffic. Derived from the app-wide client
     * so it inherits the UA + stream-health interceptors and proxy policy, but
     * with its own dispatcher and pool so range workers never queue behind
     * catalogue, EPG or artwork requests.
     */
    /**
     * Sockets with a receive buffer big enough for a distant panel.
     *
     * See [RCV_BUFFER_BYTES]. Every setting is best-effort: a kernel that
     * refuses the size simply keeps its own, which is the behaviour before
     * this existed, so a failure here costs nothing and is not worth failing
     * a download over.
     */
    private class TunedSocketFactory(private val rcvBytes: Int) : javax.net.SocketFactory() {
        private fun tune(s: java.net.Socket): java.net.Socket = s.apply {
            runCatching { receiveBufferSize = rcvBytes }
            runCatching { tcpNoDelay = true }
        }

        // OkHttp uses the no-argument form and connects afterwards, which is
        // the one that matters: the buffer has to be set before the handshake
        // for the window scale to be negotiated up. The others are here
        // because SocketFactory requires them.
        override fun createSocket(): java.net.Socket = tune(java.net.Socket())

        override fun createSocket(host: String, port: Int): java.net.Socket =
            tune(java.net.Socket(host, port))

        override fun createSocket(
            host: String,
            port: Int,
            localHost: java.net.InetAddress,
            localPort: Int,
        ): java.net.Socket = tune(java.net.Socket(host, port, localHost, localPort))

        override fun createSocket(host: java.net.InetAddress, port: Int): java.net.Socket =
            tune(java.net.Socket(host, port))

        override fun createSocket(
            host: java.net.InetAddress,
            port: Int,
            localHost: java.net.InetAddress,
            localPort: Int,
        ): java.net.Socket = tune(java.net.Socket(host, port, localHost, localPort))
    }

    private val http: OkHttpClient = baseHttp.newBuilder()
        .socketFactory(TunedSocketFactory(RCV_BUFFER_BYTES))
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 16
                maxRequestsPerHost = 8
            }
        )
        .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
        .connectTimeout(30, TimeUnit.SECONDS)
        // Deliberately shorter than the app-wide 180 s: a stalled range worker
        // should be recycled fast and retried from its last byte, not left
        // hanging for three minutes while the other workers finish.
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /**
     * Controls for an in-flight download.
     *  - [cancel] tears everything down and abandons the partial file.
     *  - [pause] stops the workers *cleanly*, flushes the byte offsets each one
     *    reached, and fires `onPaused` so the caller can persist them.
     */
    data class Handle(val cancel: () -> Unit, val pause: () -> Unit)

    /** One contiguous byte range and how far into it we've got. */
    /**
     * Raised to abandon a connection that is moving data far too slowly.
     *
     * An IOException so every existing retry path treats it as what it is —
     * a transfer that has to be made again — but handled explicitly in
     * [fetchSegment], because it is not a failure and must not spend the
     * chunk's error budget.
     */
    private class SlowEdge(rateBps: Long) :
        java.io.IOException("Edge serving ${rateBps / 1024} KB/s; re-dialling")

    private class Segment(val start: Long, val end: Long, @Volatile var done: Long) {
        /** Absolute offset of the next byte to fetch. */
        val cursor: Long get() = start + done
        val length: Long get() = end - start + 1
        val complete: Boolean get() = done >= length
    }

    interface Target {
        val displayPath: String
        /**
         * @param sizeBytes total file size (0 when unknown)
         * @param appendFrom for sequential (SAF) targets, the byte offset to
         *   continue writing at. Positional targets ignore it.
         * @return null when the target can't honour [appendFrom] (caller then
         *   restarts the download from zero).
         */
        suspend fun openWrite(sizeBytes: Long, appendFrom: Long): Writer?
        /** Bytes already on disk, for validating a resume. */
        fun existingLength(): Long
        /** Free bytes on the volume this target writes to, or -1 when unknown
         *  (SAF providers don't reliably expose it). -1 skips the check. */
        fun freeSpaceBytes(): Long

        /**
         * Whether this target can be written at arbitrary offsets, which is
         * what lets several range workers share one file.
         *
         * Asked before the download is planned, because it decides whether
         * the file is split at all. For SAF this means actually trying the
         * provider: a `DocumentsProvider` may sit on local storage, which
         * handles random access fine, or on something that only streams.
         */
        fun positionalCapable(): Boolean

        data class FileTarget(val file: File) : Target {
            override val displayPath: String get() = file.absolutePath
            override fun positionalCapable(): Boolean = true
            override fun existingLength(): Long = if (file.exists()) file.length() else 0L
            override fun freeSpaceBytes(): Long = try {
                val dir = file.parentFile ?: return -1L
                dir.mkdirs()
                android.os.StatFs(dir.absolutePath).let { it.availableBlocksLong * it.blockSizeLong }
            } catch (_: Throwable) { -1L }
            override suspend fun openWrite(sizeBytes: Long, appendFrom: Long): Writer {
                file.parentFile?.mkdirs()
                return FileWriter(file, sizeBytes)
            }
        }

        data class SafTarget(val ctx: Context, val doc: DocumentFile) : Target {
            override val displayPath: String get() = doc.uri.toString()
            override fun existingLength(): Long = try { doc.length() } catch (_: Throwable) { 0L }
            // A DocumentsProvider can sit on anything — SD card, USB, a cloud
            // mount — and there's no portable way to ask it for free space.
            // Unknown is honest; the write will surface ENOSPC if it comes to it.
            override fun freeSpaceBytes(): Long = -1L

            /**
             * Opening the descriptor read-write is the only honest test: a
             * provider advertises nothing about random access, and the ones
             * that cannot do it throw here rather than later, mid-download.
             * The descriptor is closed again immediately — this is a question,
             * not the write itself.
             */
            override fun positionalCapable(): Boolean = try {
                ctx.contentResolver.openFileDescriptor(doc.uri, "rw")?.use { true } ?: false
            } catch (_: Throwable) { false }

            override suspend fun openWrite(sizeBytes: Long, appendFrom: Long): Writer? {
                // appendFrom < 0 is the caller saying it has planned a
                // positional download and needs a writer that can deliver one.
                if (appendFrom < 0) {
                    val pfd = try {
                        ctx.contentResolver.openFileDescriptor(doc.uri, "rw")
                    } catch (_: Throwable) { null }
                    if (pfd != null) return PfdWriter(pfd, sizeBytes)
                    // The provider changed its mind between the probe and now.
                    // Fall through to the sequential writer from byte 0, which
                    // is always correct, only slower.
                }
                // "wa" = write-append. Most DocumentsProviders support it; the
                // ones that don't throw, and returning null tells the caller to
                // fall back to a clean restart from byte 0.
                val appending = appendFrom > 0
                val os = try {
                    ctx.contentResolver.openOutputStream(doc.uri, if (appending) "wa" else "w")
                } catch (_: Throwable) { null }
                if (os == null) {
                    if (appending) return null
                    throw java.io.IOException("Could not open SAF output stream")
                }
                return StreamWriter(os)
            }
        }
    }

    interface Writer {
        /** Whether positional writes are supported (drives parallel vs. sequential). */
        val supportsParallel: Boolean
        fun writeAt(offset: Long, buf: ByteArray, len: Int)
        fun writeSequential(buf: ByteArray, len: Int)
        fun close()
    }

    /**
     * Positional writer backed by a [FileChannel]. `write(ByteBuffer, position)`
     * does not mutate the channel's shared file position, so concurrent range
     * workers can write different offsets simultaneously without a lock — the
     * single biggest throughput win over the previous seek-under-lock writer.
     */
    private class FileWriter(file: File, sizeBytes: Long) : Writer {
        private val raf = RandomAccessFile(file, "rw").apply {
            // Pre-allocate so the filesystem can lay the file out contiguously
            // and later writes never have to extend it.
            if (sizeBytes > 0 && length() != sizeBytes) setLength(sizeBytes)
        }
        private val channel: FileChannel = raf.channel
        private var seqPos = 0L
        override val supportsParallel: Boolean = true
        override fun writeAt(offset: Long, buf: ByteArray, len: Int) {
            val bb = ByteBuffer.wrap(buf, 0, len)
            var pos = offset
            while (bb.hasRemaining()) pos += channel.write(bb, pos)
        }
        override fun writeSequential(buf: ByteArray, len: Int) {
            writeAt(seqPos, buf, len)
            seqPos += len
        }
        override fun close() {
            try { channel.force(false) } catch (_: Throwable) {}
            try { raf.close() } catch (_: Throwable) {}
        }
    }

    /**
     * Positional writer over a SAF document, by way of its file descriptor.
     *
     * A `DocumentsProvider` backed by local storage — which is what the
     * folder the viewer picked almost always is — hands out a real descriptor,
     * and a [FileChannel] on it takes positional writes exactly like a plain
     * file. Without this every download to a chosen folder was single-stream
     * no matter what the line allowed, because the only SAF writer was an
     * append-only [OutputStream].
     */
    private class PfdWriter(
        private val pfd: android.os.ParcelFileDescriptor,
        sizeBytes: Long,
    ) : Writer {
        private val out = java.io.FileOutputStream(pfd.fileDescriptor)
        private val channel: FileChannel = out.channel
        private var seqPos = 0L
        override val supportsParallel: Boolean = true

        init {
            // Lay the file out at full size so range workers never race to
            // extend it. Best-effort: a provider that refuses still works,
            // the writes just extend the file as they land.
            if (sizeBytes > 0) {
                runCatching { android.system.Os.ftruncate(pfd.fileDescriptor, sizeBytes) }
            }
        }

        override fun writeAt(offset: Long, buf: ByteArray, len: Int) {
            val bb = ByteBuffer.wrap(buf, 0, len)
            var pos = offset
            while (bb.hasRemaining()) pos += channel.write(bb, pos)
        }

        override fun writeSequential(buf: ByteArray, len: Int) {
            writeAt(seqPos, buf, len)
            seqPos += len
        }

        override fun close() {
            try { channel.force(false) } catch (_: Throwable) {}
            try { out.close() } catch (_: Throwable) {}
            try { pfd.close() } catch (_: Throwable) {}
        }
    }

    private class StreamWriter(private val os: OutputStream) : Writer {
        override val supportsParallel: Boolean = false
        override fun writeAt(offset: Long, buf: ByteArray, len: Int) = writeSequential(buf, len)
        override fun writeSequential(buf: ByteArray, len: Int) { os.write(buf, 0, len) }
        override fun close() {
            try { os.flush() } catch (_: Throwable) {}
            try { os.close() } catch (_: Throwable) {}
        }
    }

    // ---- resume-state codec ------------------------------------------------
    // Format: "<total>|<start>-<end>-<done>;<start>-<end>-<done>;…"
    // Deliberately a flat string rather than JSON so it drops straight into a
    // Room TEXT column with no type converter.

    private fun encodeState(total: Long, segments: List<Segment>): String =
        buildString {
            append(total).append('|')
            segments.forEachIndexed { i, s ->
                if (i > 0) append(';')
                append(s.start).append('-').append(s.end).append('-').append(s.done)
            }
        }

    private fun decodeState(encoded: String, expectedTotal: Long): List<Segment>? {
        if (encoded.isBlank()) return null
        return try {
            val (totalPart, segPart) = encoded.split('|', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            val total = totalPart.toLongOrNull() ?: return null
            // A different size means the remote file changed under us — the
            // saved offsets are meaningless, so start over.
            if (expectedTotal > 0 && total != expectedTotal) return null
            val segs = segPart.split(';').filter { it.isNotBlank() }.map { chunk ->
                val parts = chunk.split('-')
                if (parts.size != 3) return null
                Segment(
                    start = parts[0].toLongOrNull() ?: return null,
                    end = parts[1].toLongOrNull() ?: return null,
                    done = parts[2].toLongOrNull() ?: return null,
                )
            }
            segs.ifEmpty { null }
        } catch (_: Throwable) { null }
    }

    /**
     * Kicks off (or resumes) a download.
     *
     * @param resumeState blob previously handed to `onProgress` / `onPaused`.
     *   Blank starts fresh. Silently ignored if it no longer matches the file
     *   on the server or on disk.
     */
    fun start(
        url: String,
        target: Target,
        userAgent: String,
        /**
         * Hard ceiling on concurrent range fetches, from the panel's declared
         * per-line connection cap. Exceeding it doesn't download faster, it
         * gets the extra sockets killed mid-transfer — which surfaces as
         * "unexpected end of stream" and a dead download. See
         * DownloadHub.streamsFor.
         */
        maxStreams: Int = MAX_STREAMS,
        resumeState: String = "",
        onProgress: (downloaded: Long, total: Long, state: String) -> Unit,
        onDone: (path: String) -> Unit,
        onError: (message: String) -> Unit,
        onPaused: (downloaded: Long, total: Long, state: String) -> Unit = { _, _, _ -> },
        /**
         * The panel's real cap, when [maxStreams] has deliberately been set
         * above it by the over-cap probe. 0 means "not probing".
         */
        lineCap: Int = 0,
        /** Best sustained rate this line has been seen to carry, 0 if unknown. */
        lineBestBps: Long = 0,
        /** Each completed measurement window's rate, for the line's memory. */
        onRateObserved: (Long) -> Unit = {},
        /** Called once if the panel refuses the over-cap connection. */
        onOverCapRefused: () -> Unit = {},
    ): Handle {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val pauseFlag = PauseFlag()

        scope.launch {
            var writer: Writer? = null
            var segments: List<Segment> = emptyList()
            var total = 0L
            try {
                val probe = probe(url, userAgent)
                total = probe.contentLength

                // Decide whether the saved offsets are still trustworthy: the
                // server must report the same size, and the bytes must still be
                // on disk. Either check failing just costs us a restart.
                val saved = decodeState(resumeState, total)
                val onDisk = target.existingLength()

                // A download already part-written by the sequential SAF writer
                // has only its real bytes on disk, not a full-size file. It has
                // to keep being written that way: switching it to positional
                // now would fail the resume check below and throw away every
                // byte of it. New downloads get the faster shape; one in flight
                // keeps the shape it started in.
                val sequentialPartial = saved != null &&
                    total > 0 &&
                    onDisk in 1 until total &&
                    onDisk == saved.sumOf { it.done }
                val positional = target.positionalCapable() && !sequentialPartial

                val resumable = saved != null &&
                    total > 0 &&
                    probe.acceptsRanges &&
                    onDisk >= (if (positional) total else saved.sumOf { it.done })

                // Fail before the transfer, not two gigabytes into it.
                //
                // The probe already told us the file size, and the target knows
                // its own free space, so there's no excuse for discovering this
                // at the last write — which surfaces as a cryptic ENOSPC after a
                // long wait and leaves a large useless partial file behind. The
                // headroom margin keeps us from filling the volume completely,
                // which makes the whole device misbehave, not just this app.
                val free = target.freeSpaceBytes()
                if (total > 0 && free >= 0 && total + FREE_SPACE_MARGIN_BYTES > free) {
                    throw java.io.IOException(
                        "Not enough free storage — needs ${humanBytes(total)}, " +
                            "${humanBytes(free)} available",
                    )
                }

                // The line's cap counts sockets, so it stops counting against
                // us when the sockets stop being separate. See
                // DownloadBudget.streamsForProtocol.
                val lineStreams = maxStreams.coerceIn(1, MAX_STREAMS)
                val streams = DownloadBudget.streamsForProtocol(lineStreams, probe.multiplexed)
                segments = when {
                    // No `!!` needed: `resumable` is a val derived from
                    // `saved != null`, and Kotlin 2.3 propagates that through
                    // to smart-cast `saved` here. Under 2.2 this needed the
                    // assertion, which is the sort of thing that quietly turns
                    // into a crash when the surrounding logic is edited.
                    resumable -> saved
                    total > 0 && probe.acceptsRanges && total >= PARALLEL_MIN_BYTES &&
                        streams > 1 && positional ->
                        planSegments(total, streams)
                    else -> listOf(Segment(0, max(total - 1, 0), 0))
                }

                // Negative asks the target for a positional writer; zero and
                // above are byte offsets for the sequential one.
                val appendFrom = when {
                    positional -> -1L
                    resumable && target is Target.SafTarget -> segments.sumOf { it.done }
                    else -> 0L
                }
                val sink = target.openWrite(total, appendFrom)
                    ?: run {
                        // SAF provider refused append — restart cleanly.
                        segments = listOf(Segment(0, max(total - 1, 0), 0))
                        target.openWrite(total, 0)
                    }
                    ?: throw java.io.IOException("Could not open the download target for writing")
                writer = sink

                val useParallel = sink.supportsParallel &&
                    probe.acceptsRanges &&
                    total >= PARALLEL_MIN_BYTES &&
                    segments.size > 1

                val ticker = ProgressTicker(total, segments, onProgress) { t, s -> encodeState(t, s) }

                if (useParallel) {
                    runParallel(url, userAgent, sink, segments, streams, ticker, pauseFlag,
                        onRefusal = if (lineCap in 1 until streams) onOverCapRefused else null,
                        lineBestBps = lineBestBps, onRateObserved = onRateObserved)
                } else {
                    runSingle(url, userAgent, sink, segments.first(), total, ticker, pauseFlag,
                        lineBestBps = lineBestBps, onRateObserved = onRateObserved)
                }

                val got = segments.sumOf { it.done }
                if (pauseFlag.paused) {
                    onPaused(got, total, encodeState(total, segments))
                } else if (total > 0 && segments.any { !it.complete }) {
                    // Every worker returned without throwing and the file is
                    // still short. That happens when a relay caps the bytes it
                    // serves per request and closes the body cleanly, and
                    // calling it DONE writes a truncated film to disk and tells
                    // the user it's ready to watch. Fail instead — the bytes and
                    // the offsets are on disk, so ↻ picks up where it stopped.
                    throw java.io.IOException(
                        "Transfer ended early — got ${humanBytes(got)} of ${humanBytes(total)}",
                    )
                } else {
                    ticker.flush()
                    onProgress(total.coerceAtLeast(got), total, "")
                    onDone(target.displayPath)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (pauseFlag.paused) {
                    // Racing pause vs. an in-flight socket error: treat it as a
                    // pause, since the bytes are safe and the user asked to stop.
                    onPaused(segments.sumOf { it.done }, total, encodeState(total, segments))
                } else {
                    onError(friendlyError(t))
                }
            } finally {
                writer?.close()
            }
        }

        return Handle(
            cancel = { scope.cancel() },
            pause = { pauseFlag.paused = true },
        )
    }

    /** Shared, mutable "stop cleanly" flag readable from every range worker. */
    private class PauseFlag { @Volatile var paused = false }

    /**
     * Throttled progress publisher. Range workers call [add] on every read;
     * the caller only hears about it once per [PROGRESS_TICK_BYTES] or
     * [PROGRESS_TICK_MS], whichever comes first, so Room and the UI aren't
     * churned hundreds of times a second.
     */
    private class ProgressTicker(
        private val total: Long,
        private val segments: List<Segment>,
        private val onProgress: (Long, Long, String) -> Unit,
        private val encode: (Long, List<Segment>) -> String,
    ) {
        private val downloaded = AtomicLong(segments.sumOf { it.done })
        private val nextTickBytes = AtomicLong(downloaded.get() + PROGRESS_TICK_BYTES)
        @Volatile private var lastTickMs = 0L
        @Volatile private var lastStateMs = 0L

        fun add(bytes: Int) {
            val now = downloaded.addAndGet(bytes.toLong())
            val nowMs = System.currentTimeMillis()
            if (now < nextTickBytes.get() && nowMs - lastTickMs < PROGRESS_TICK_MS) return
            nextTickBytes.set(now + PROGRESS_TICK_BYTES)
            lastTickMs = nowMs
            // The resume record is rebuilt on a slower clock than the progress
            // bar. It is a few kilobytes of string joined from every chunk in
            // the plan and then written to the database, and at speed the byte
            // trigger above fires several times a second — so it was being
            // rebuilt and rewritten five times a second on a device with one
            // slow flash chip that is also busy taking delivery of the file.
            //
            // Its only job is to survive a crash. Once every few seconds loses
            // at most a few seconds of a resumable transfer, which the segment
            // cursors would recover from anyway.
            val withState = nowMs - lastStateMs >= STATE_TICK_MS
            if (withState) lastStateMs = nowMs
            onProgress(now, total, if (withState) encode(total, segments) else "")
        }

        fun flush() = onProgress(downloaded.get(), total, encode(total, segments))
    }

    private data class Probe(
        val contentLength: Long,
        val acceptsRanges: Boolean,
        /** The handshake negotiated HTTP/2, so concurrent requests share one
         *  TCP connection. See [DownloadBudget.streamsForProtocol]. */
        val multiplexed: Boolean = false,
    )

    private suspend fun probe(url: String, ua: String): Probe = withContext(Dispatchers.IO) {
        // A ranged GET of byte 0 works on servers that refuse a bare HEAD
        // (common on Xtream). Content-Range still reports the whole size.
        val req = Request.Builder().url(url)
            .header("User-Agent", ua)
            .header("Range", "bytes=0-0")
            .header("Accept-Encoding", "identity")
            .get()
            .build()
        http.newCall(req).execute().use { r ->
            val contentRange = r.header("Content-Range").orEmpty()
            // 206 only — the proof, not the claim.
            //
            // This used to also accept an `Accept-Ranges: bytes` header. Plenty
            // of Xtream panels advertise that header and then serve the whole
            // file with a 200 for any Range request. Believing the header meant
            // splitting into four workers that each downloaded the entire file
            // from byte 0 and wrote it at four different offsets — a silently
            // corrupt file, which is far worse than a slow one. A 206 with a
            // Content-Range is the only answer that actually demonstrates
            // range support, so that's what we require.
            val acceptsRanges = r.code == 206 && contentRange.isNotBlank()
            val total = when {
                contentRange.contains('/') ->
                    contentRange.substringAfterLast('/').trim().toLongOrNull() ?: -1L
                else -> r.header("Content-Length")?.toLongOrNull() ?: -1L
            }
            // Drain the single probe byte so the connection returns to the pool
            // clean; abandoning an unread body forces a socket teardown, which
            // some panels log (and then punish) as a client-side abort.
            try { r.body.bytes() } catch (_: Throwable) {}
            Probe(
                contentLength = total.coerceAtLeast(0),
                acceptsRanges = acceptsRanges,
                multiplexed = r.protocol == okhttp3.Protocol.HTTP_2 ||
                    r.protocol == okhttp3.Protocol.H2_PRIOR_KNOWLEDGE,
            )
        }
    }

    /**
     * Cuts the file into work chunks — deliberately more of them than there are
     * workers.
     *
     * One fixed chunk per worker sounds tidy and behaves badly: the connections
     * never run at the same speed, so three workers finish their quarter, go
     * idle, and the last stretch of every film arrives single-stream while the
     * slowest connection grinds through the rest of its share. Splitting into
     * smaller chunks that workers pull from a shared queue lets a fast
     * connection simply take more of them, and keeps every stream busy until
     * the file is actually finished.
     */
    /**
     * See [DownloadPlan] — the sizing lives there because it decides how fast
     * a download finishes and it was silently wrong, which is worth a test.
     */
    private fun planSegments(total: Long, streams: Int): List<Segment> =
        DownloadPlan.segments(total, streams).map { Segment(it.start, it.end, 0) }

    private suspend fun runParallel(
        url: String, ua: String, writer: Writer, segments: List<Segment>,
        workers: Int, ticker: ProgressTicker, pause: PauseFlag,
        onRefusal: (() -> Unit)? = null,
        lineBestBps: Long = 0,
        onRateObserved: (Long) -> Unit = {},
    ) = withContext(Dispatchers.IO) {
        // Every worker holds a permit while its socket is open. Starts fully
        // open and ratchets down via [Throttle] as the server hangs up on us,
        // so a panel enforcing a per-IP connection cap sees fewer sockets
        // instead of the same four being retried.
        val throttle = Throttle(workers, this, onRefusal)
        val next = AtomicInteger(0)
        val jobs: List<Deferred<Unit>> = (0 until workers).map {
            async {
                while (true) {
                    if (pause.paused) return@async
                    val seg = segments.getOrNull(next.getAndIncrement()) ?: return@async
                    if (seg.complete) continue
                    fetchSegment(url, ua, seg, writer, positional = true, ticker, pause, throttle,
                        multiSegment = segments.size > 1,
                        lineBestBps = lineBestBps, onRateObserved = onRateObserved)
                }
            }
        }
        jobs.awaitAll()
    }

    private suspend fun runSingle(
        url: String, ua: String, writer: Writer, seg: Segment,
        total: Long, ticker: ProgressTicker, pause: PauseFlag,
        lineBestBps: Long = 0,
        onRateObserved: (Long) -> Unit = {},
    ) = withContext(Dispatchers.IO) {
        fetchSegment(
            url, ua, seg, writer,
            positional = writer.supportsParallel,
            ticker = ticker, pause = pause,
            throttle = Throttle(1, this),
            // A whole-file worker with an unknown length can't send a Range
            // header at all — a bare GET is the only option.
            rangeless = total <= 0,
            lineBestBps = lineBestBps,
            onRateObserved = onRateObserved,
        )
    }

    /**
     * Adaptive concurrency limiter. Workers must hold a permit to have a socket
     * open; [retireOne] withdraws one so repeated aborts converge on however
     * many parallel connections the server is actually willing to serve.
     *
     * ### Why this was rewritten (v1.37.2)
     *
     * The original counted *lifetime* aborts and only reset on a fully
     * completed chunk, so the "consecutive" in [ABORTS_BEFORE_SHRINK] was
     * fiction: three aborts anywhere in a transfer retired a stream, three more
     * retired another, and nothing ever gave one back. On the flaky panels this
     * app exists to talk to, three resets happen in the first few seconds — so
     * a download that started at four streams was down to one almost
     * immediately and stayed there, even though every one of those aborts was
     * retried successfully. That is the "speed drops after a few seconds"
     * everyone was seeing: not the server throttling us, us throttling
     * ourselves.
     *
     * Three changes make the signal mean what it claims:
     *  - **Aborts expire.** Two resets twenty seconds apart are weather, not a
     *    pattern, and the counter resets between them.
     *  - **Only empty aborts count.** A per-IP connection cap kills the surplus
     *    socket immediately, before it delivers anything. A reset forty
     *    megabytes into a chunk is an ordinary mid-transfer hiccup that the
     *    retry already handled, and it says nothing about how many connections
     *    the line will carry.
     *  - **Streams come back.** After a productive minute at the reduced width,
     *    one retired stream is returned. A single bad patch no longer costs the
     *    rest of the download.
     */
    private class Throttle(
        initialPermits: Int,
        private val scope: CoroutineScope,
        /**
         * Set only when this download is running wider than the panel's
         * declared cap (the opt-in over-cap probe). Fired at most once, on
         * the first sign the panel will not carry the extra connection.
         */
        private val onRefusal: (() -> Unit)? = null,
    ) {
        private val refused = java.util.concurrent.atomic.AtomicBoolean(false)

        /**
         * The panel turned a connection away. When running over the cap that
         * is the answer to the probe: report it once, and give back the
         * extra stream now rather than after the usual run of aborts.
         */
        fun noteRefusal() {
            val cb = onRefusal ?: return
            if (!refused.compareAndSet(false, true)) return
            runCatching { cb() }
            retireOne(System.currentTimeMillis())
        }

        private val semaphore = kotlinx.coroutines.sync.Semaphore(max(initialPermits, 1))
        private val live = AtomicInteger(max(initialPermits, 1))
        private val aborts = AtomicInteger(0)
        /** Permits actually withdrawn — only incremented once held, so
         *  [restoreOne] can never release more than we own. */
        private val held = AtomicInteger(0)
        @Volatile private var lastAbortMs = 0L
        @Volatile private var lastChangeMs = 0L

        suspend fun <T> withSlot(block: suspend () -> T): T {
            semaphore.acquire()
            try { return block() } finally { semaphore.release() }
        }

        /**
         * Record an abort that delivered nothing. Shrinks the stream count once
         * several land close together.
         */
        fun noteAbort() {
            val now = System.currentTimeMillis()
            if (now - lastAbortMs > ABORT_WINDOW_MS) aborts.set(0)
            lastAbortMs = now
            if (aborts.incrementAndGet() < ABORTS_BEFORE_SHRINK) return
            aborts.set(0)
            retireOne(now)
        }

        /**
         * Record an attempt that moved real data. Clears the abort run, and
         * after a sustained healthy stretch hands back one retired stream.
         */
        fun noteHealthy(bytes: Long) {
            aborts.set(0)
            if (bytes < HEALTHY_TRANSFER_BYTES) return
            val now = System.currentTimeMillis()
            if (now - lastChangeMs < RECOVER_AFTER_MS) return
            restoreOne(now)
        }

        /**
         * Withdraw one permit — never dropping below a single stream. Acquired
         * on a detached coroutine so the worker that noticed the aborts isn't
         * itself blocked waiting for a sibling's socket to finish.
         */
        private fun retireOne(now: Long) {
            while (true) {
                val cur = live.get()
                if (cur <= 1) return
                if (live.compareAndSet(cur, cur - 1)) {
                    lastChangeMs = now
                    scope.launch {
                        semaphore.acquire()
                        held.incrementAndGet()
                    }
                    return
                }
            }
        }

        private fun restoreOne(now: Long) {
            while (true) {
                val cur = held.get()
                if (cur <= 0) return
                if (held.compareAndSet(cur, cur - 1)) {
                    live.incrementAndGet()
                    lastChangeMs = now
                    semaphore.release()
                    return
                }
            }
        }
    }

    /**
     * Fetches one byte range, retrying on transient network failure and always
     * restarting at [Segment.cursor] — the byte after the last one actually
     * written — so a mid-transfer reset costs the retry, not the segment.
     */
    private suspend fun fetchSegment(
        url: String,
        ua: String,
        seg: Segment,
        writer: Writer,
        positional: Boolean,
        ticker: ProgressTicker,
        pause: PauseFlag,
        throttle: Throttle,
        rangeless: Boolean = false,
        /** True when this worker is one of several splitting the file, so a
         *  non-206 response means its bytes would land at the wrong offset. */
        multiSegment: Boolean = false,
        lineBestBps: Long = 0,
        onRateObserved: (Long) -> Unit = {},
    ) {
        // A rangeless stream can't be resumed: the server would replay from
        // byte 0 and we'd write those bytes over the wrong offsets. One shot
        // only — the caller reports the failure and the user can retry, which
        // starts a clean transfer.
        val maxAttempts = if (rangeless) 1 else MAX_SEGMENT_ATTEMPTS
        // Counted from the last time this worker actually moved data, not from
        // the start of the chunk: a transfer that keeps making headway through
        // repeated resets is working, and burning a fixed budget on it fails
        // downloads that were seconds from finishing.
        var attempt = 0
        var rounds = 0
        var lastError: Throwable? = null
        // Shared across every attempt on this chunk, so the re-dial budget is
        // spent once rather than renewed by each reconnect.
        val breaker = StallBreaker(
            remainingBytes = seg.length - seg.done,
            lineBestBps = lineBestBps,
            onWindow = onRateObserved,
        )
        while (attempt < maxAttempts && rounds++ < MAX_SEGMENT_ROUNDS) {
            if (pause.paused) return
            if (seg.complete && !rangeless) return
            val before = seg.done
            try {
                throttle.withSlot {
                    fetchOnce(url, ua, seg, writer, positional, ticker, pause, rangeless, multiSegment, breaker)
                }
                val moved = seg.done - before
                if (rangeless || seg.complete || pause.paused) {
                    throttle.noteHealthy(moved)
                    return
                }
                // The body ended cleanly but short. Plenty of reseller relays
                // cap the bytes they'll serve per request and simply close the
                // stream — no exception, no error code. Treating that as
                // success is how a truncated film gets written to disk and
                // marked DONE, so pick up from the cursor instead.
                if (moved <= 0) {
                    lastError = java.io.IOException("Server closed the transfer early at byte ${seg.cursor}")
                    attempt++
                    if (attempt >= maxAttempts) break
                    delay(1000L shl min(attempt - 1, 4))
                    continue
                }
                throttle.noteHealthy(moved)
                attempt = 0
            } catch (ce: CancellationException) {
                throw ce
            } catch (slow: SlowEdge) {
                // Not a failure: the bytes so far are on disk and the cursor
                // moved with them. Dial again for a different delivery node
                // and leave the error budget untouched, because nothing went
                // wrong — this chunk is simply being fetched from somewhere
                // better.
                if (pause.paused) return
                // Deliberately not recorded as lastError: if the loop does run
                // out of rounds, "the server was slow" is not the reason the
                // download failed, and it would read like one.
                android.util.Log.i("ParallelDownloader", "re-dialling: ${slow.message}")
                throttle.noteHealthy(seg.done - before)
                attempt = 0
                delay(500)
            } catch (t: Throwable) {
                if (pause.paused) return
                lastError = t
                val moved = seg.done - before
                if (isRefusal(t) || (isAbort(t) && moved < HEALTHY_TRANSFER_BYTES)) {
                    throttle.noteRefusal()
                }
                if (isAbort(t)) {
                    // Only an abort that delivered nothing suggests a per-IP
                    // connection cap. One that arrives after megabytes of good
                    // data is an ordinary mid-transfer reset, and shrinking the
                    // stream count for it is how a healthy four-way download
                    // ratchets itself down to one.
                    if (moved >= HEALTHY_TRANSFER_BYTES) throttle.noteHealthy(moved) else throttle.noteAbort()
                } else if (!isRetryable(t)) {
                    throw t
                }
                attempt = if (moved >= HEALTHY_TRANSFER_BYTES) 0 else attempt + 1
                if (attempt >= maxAttempts) break
                // 1s, 2s, 4s, 8s, 16s — long enough for a rate-limited panel to
                // forgive us, short enough that a blip barely registers.
                delay(1000L shl min(max(attempt - 1, 0), 4))
            }
        }
        throw lastError ?: java.io.IOException("range ${seg.start}-${seg.end} failed")
    }

    /** One attempt at draining a segment's remaining bytes. */
    private fun fetchOnce(
        url: String, ua: String, seg: Segment, writer: Writer,
        positional: Boolean, ticker: ProgressTicker, pause: PauseFlag,
        rangeless: Boolean, multiSegment: Boolean,
        breaker: StallBreaker? = null,
    ) {
        val builder = Request.Builder().url(url)
            .header("User-Agent", ua)
            // Ranges and transfer encodings interact badly on some reseller
            // relays: asking for identity keeps byte offsets meaning what we
            // think they mean.
            .header("Accept-Encoding", "identity")
            .get()
        if (!rangeless) builder.header("Range", "bytes=${seg.cursor}-${seg.end}")
        val req = builder.build()

        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) {
                throw java.io.IOException("HTTP ${r.code} on bytes ${seg.cursor}-${seg.end}")
            }
            // A server that ignores Range and replays from byte 0 corrupts the
            // file if we write those bytes at our cursor. The probe should have
            // caught that, but a panel can behave differently on the real
            // request than on a 0-0 probe, so verify here too.
            //
            // Only when it actually matters, though: a lone worker fetching the
            // whole file from byte 0 gets the right bytes whether the answer is
            // 200 or 206, and rejecting those would break downloads from every
            // panel that doesn't do ranges at all. It matters when this worker
            // is one of several, or when it's resuming part-way in — in both
            // cases a 200 means the stream starts at the wrong place.
            if (!rangeless && (multiSegment || seg.cursor > 0) && r.code != 206) {
                throw java.io.IOException("Server ignored the range request (HTTP ${r.code})")
            }
            val input = r.body.byteStream()
            val buf = ByteArray(READ_BUFFER_BYTES)
            // A rangeless transfer cannot be re-dialled: the replacement would
            // replay from byte 0 over bytes already written.
            val watch = if (rangeless) null else breaker?.takeIf { it.armed }
            watch?.startConnection(System.currentTimeMillis())
            while (true) {
                if (pause.paused) return
                val n = input.read(buf)
                if (n == -1) break
                if (positional) writer.writeAt(seg.cursor, buf, n) else writer.writeSequential(buf, n)
                seg.done += n
                ticker.add(n)
                if (watch != null) {
                    val now = System.currentTimeMillis()
                    // The bytes already written stay written, and the cursor
                    // has moved with them, so the retry resumes exactly here.
                    if (watch.sample(n, now)) throw SlowEdge(watch.rateBps(now))
                }
            }
        }
    }

    /** The panel saying no outright: forbidden, rate-limited, or full. */
    private fun isRefusal(t: Throwable): Boolean {
        val msg = (t.message ?: "").lowercase()
        return listOf("http 403", "http 429", "http 458", "http 503", "http 509").any { it in msg }
    }

    /** The family of "the other end hung up" errors worth retrying. */
    private fun isAbort(t: Throwable): Boolean {
        val msg = (t.message ?: "").lowercase()
        return t is SocketException ||
            "connection reset" in msg ||
            "connection abort" in msg ||
            "broken pipe" in msg ||
            "unexpected end of stream" in msg ||
            "stream was reset" in msg
    }

    private fun isRetryable(t: Throwable): Boolean =
        isAbort(t) ||
            t is SocketTimeoutException ||
            t is InterruptedIOException ||
            t is java.io.IOException

    /**
     * Turns the JVM's networking vocabulary into something a customer can act
     * on. "Software caused connection abort" in particular reads like the app
     * broke, when it means the server (or a middlebox) closed the socket.
     */
    private fun friendlyError(t: Throwable): String {
        val raw = t.message ?: t::class.java.simpleName
        val msg = raw.lowercase()
        return when {
            "connection abort" in msg || "connection reset" in msg || "broken pipe" in msg ->
                "The server closed the connection — press ↻ to resume, or switch Settings → Downloads → Engine to System (single-stream)"
            "unexpected end of stream" in msg ->
                "The server ended the transfer early — retry to resume from where it stopped"
            t is SocketTimeoutException || "timeout" in msg ->
                "Timed out waiting for the server — the panel may be overloaded"
            "http 403" in msg -> "Access denied (403) — the panel rejected this download"
            "http 404" in msg -> "File not found (404) on the panel"
            "http 5" in msg -> "The panel returned a server error — try again shortly"
            "enospc" in msg || "no space" in msg -> "Not enough free storage on the device"
            else -> raw
        }
    }
}
