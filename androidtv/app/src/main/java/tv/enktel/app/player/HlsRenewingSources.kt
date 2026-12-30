package tv.enktel.app.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.hls.HlsDataSourceFactory
import java.util.concurrent.ConcurrentHashMap

/**
 * Data sources for an HLS channel whose playlist address runs out.
 *
 * ### The bug this exists to fix
 *
 * A panel answers the channel's address with a redirect to a streaming server,
 * and the address there carries a token that is good for some time. Media3
 * reads the playlist again every few seconds, from the address it was
 * redirected to, for as long as the channel is on. When the token ran out the
 * answer was 403, which this app took for a line that is not allowed to watch,
 * and the channel stopped for good, hours in, with a message about the
 * subscription.
 *
 * Here a playlist that is refused at the address it was redirected to is asked
 * for once more at the panel, which hands out a new address. Later reads go to
 * the new one. See [PlaylistAddresses] for the bookkeeping.
 */
@UnstableApi
class HlsRenewingSources(private val upstream: DataSource.Factory) : HlsDataSourceFactory {

    private val addresses = PlaylistAddresses()

    override fun createDataSource(dataType: Int): DataSource =
        if (dataType == C.DATA_TYPE_MANIFEST) PlaylistSource(upstream.createDataSource()) else upstream.createDataSource()

    private inner class PlaylistSource(private val source: DataSource) : DataSource {

        override fun open(dataSpec: DataSpec): Long {
            val asked = dataSpec.uri.toString()
            val address = addresses.currentFor(asked)
            return try {
                openAt(dataSpec, asked, address)
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                val panel = addresses.renewalFor(asked)
                if (panel == null || panel == address || e.responseCode !in RUN_OUT) throw e
                runCatching { source.close() }
                openAt(dataSpec, asked, panel)
            }
        }

        private fun openAt(dataSpec: DataSpec, asked: String, address: String): Long {
            val length = source.open(if (address == asked) dataSpec else dataSpec.withUri(Uri.parse(address)))
            source.uri?.let { addresses.landed(asked, it.toString()) }
            return length
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = source.read(buffer, offset, length)
        override fun addTransferListener(transferListener: TransferListener) = source.addTransferListener(transferListener)
        override fun getUri(): Uri? = source.uri
        override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders
        override fun close() = source.close()
    }

    private companion object {
        /** How a streaming server says that an address is no longer good. */
        val RUN_OUT = setOf(401, 403, 404, 410, 458)
    }
}

/**
 * Which address a playlist is at now, and which one it was first asked for at.
 *
 * Pure, so the case that takes hours to happen can be tested. Read and written
 * on Media3's loader threads.
 */
class PlaylistAddresses {
    private class Entry(val panel: String, @Volatile var current: String)

    private val byAddress = ConcurrentHashMap<String, Entry>()

    /** Where to read the playlist that the player calls [asked]. */
    fun currentFor(asked: String): String = byAddress[asked]?.current ?: asked

    /** Where to ask for a new address, or null when [asked] was never redirected to. */
    fun renewalFor(asked: String): String? = byAddress[asked]?.panel

    /** A read that the player calls [asked] was answered at [landed]. */
    fun landed(asked: String, landed: String) {
        val known = byAddress[asked]
        if (known != null) {
            known.current = landed
            byAddress[landed] = known
        } else if (landed != asked) {
            if (byAddress.size > MAX_KEPT) byAddress.clear()
            // Under the address it landed at, because that is what the player
            // calls it from now on. The panel's own is always asked afresh.
            byAddress[landed] = Entry(asked, landed)
        }
    }

    private companion object {
        const val MAX_KEPT = 200
    }
}
