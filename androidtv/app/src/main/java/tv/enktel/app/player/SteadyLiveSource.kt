package tv.enktel.app.player

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InterruptedIOException

/**
 * [SteadyStream] as Media3 sees it: a data source for a raw live channel that
 * does not end when its connection does.
 *
 * Every connection is a fresh source from [upstream], opened at the channel's
 * own address. That matters on a panel that redirects: the address it
 * redirects to carries a token that runs out, and only the panel hands out new
 * ones.
 *
 * Only a stream with no end and no beginning goes through it. A request for
 * part of a file, or an answer that says how long it is, is passed on as it is.
 */
@UnstableApi
class SteadyLiveSource private constructor(
    private val upstream: DataSource.Factory,
    private val status: Status,
    private val cancelled: () -> Boolean,
    private val events: SteadyStream.Events,
) : DataSource {

    /** Shared with the engine, which reads it from its own thread. */
    class Status {
        @Volatile
        internal var current: SteadyStream? = null

        /** True while the channel has no connection that brings anything new. */
        val isReconnecting: Boolean get() = current?.isReconnecting == true

        /** True while a raw channel is open and looking after its own connection. */
        val isActive: Boolean get() = current != null

        private val bell = Object()

        /** Try again now rather than when the wait is over: there is a new network. */
        fun hurry() = synchronized(bell) { bell.notifyAll() }

        internal fun await(ms: Long) = synchronized(bell) { bell.wait(ms) }
    }

    /**
     * @param cancelled asked on the loader's thread for the stream being
     *   opened now; the answer is a test for that one stream, for as long as
     *   it lives
     */
    class Factory(
        private val upstream: DataSource.Factory,
        private val status: Status,
        private val cancelled: () -> (() -> Boolean),
        private val events: SteadyStream.Events,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = SteadyLiveSource(upstream, status, cancelled(), events)
    }

    private val listeners = mutableListOf<TransferListener>()

    @Volatile
    private var source: DataSource? = null
    private var steady: SteadyStream? = null

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        source?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        steady = null
        if (dataSpec.position != 0L || dataSpec.length != C.LENGTH_UNSET.toLong()) return connect(dataSpec)
        var length = C.LENGTH_UNSET.toLong()
        var first = true
        val stream = SteadyStream(
            connect = {
                val opened = connect(dataSpec)
                if (first) length = opened
                first = false
                Upstream(source ?: throw InterruptedIOException())
            },
            now = SystemClock::elapsedRealtime,
            sleep = { ms ->
                try {
                    status.await(ms)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException()
                }
            },
            cancelled = cancelled,
            events = events,
        )
        stream.open()
        if (length != C.LENGTH_UNSET.toLong()) return length
        steady = stream
        status.current = stream
        return length
    }

    private fun connect(dataSpec: DataSpec): Long {
        val s = upstream.createDataSource()
        listeners.forEach(s::addTransferListener)
        source = s
        return try {
            s.open(dataSpec)
        } catch (e: IOException) {
            runCatching { s.close() }
            throw e
        }
    }

    private class Upstream(private val source: DataSource) : SteadyStream.Connection {
        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            val n = source.read(into, offset, length)
            return if (n == C.RESULT_END_OF_INPUT) -1 else n
        }
        override fun close() = source.close()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val s = steady ?: return source?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT
        val n = s.read(buffer, offset, length)
        return if (n < 0) C.RESULT_END_OF_INPUT else n
    }

    override fun getUri(): Uri? = source?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = source?.responseHeaders ?: emptyMap()

    override fun close() {
        val s = steady
        steady = null
        if (s != null) {
            if (status.current === s) status.current = null
            s.close()
        } else {
            source?.close()
        }
        source = null
    }
}
