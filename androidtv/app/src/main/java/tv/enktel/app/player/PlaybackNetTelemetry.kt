package tv.enktel.app.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.Protocol
import okhttp3.Response
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy

/**
 * How long each step of a playback request took, for the stats overlay.
 *
 * "The channel takes ages to start" has four different causes — DNS, the TCP
 * connect, the TLS handshake, and the panel thinking before it answers — and
 * each has a different fix. Media3 sees none of them; it sees bytes arriving
 * or not. OkHttp sees all four, so this listens to OkHttp and keeps the most
 * recent reading for a playback call.
 *
 * Only calls tagged by [PlaybackCalls] are measured. Artwork, the guide and
 * panel API calls share the stack but are not what the overlay is about.
 *
 * Installed on the streaming client with `eventListenerFactory`. Nothing else
 * in the app sets a listener on that client, so this does not need to be
 * combined with another one.
 */
object PlaybackNetTelemetry {

    data class Reading(
        val channelId: String = "",
        val streamType: String = "",
        val attempt: Int = 0,
        val dnsMs: Long = -1,
        val connectMs: Long = -1,
        val tlsMs: Long = -1,
        /** Call start to the first response header: what a viewer waits for. */
        val ttfbMs: Long = -1,
        val redirects: Int = 0,
        val remoteIp: String = "",
        /** "http/1.1", "h2", "h3" — what the connection negotiated. */
        val protocol: String = "",
        val httpCode: Int = 0,
        val failed: Boolean = false,
    )

    private val _latest = MutableStateFlow(Reading())
    val latest: StateFlow<Reading> = _latest.asStateFlow()

    /** Monotonic clock in ms; replaceable so the listener can be tested. */
    @Volatile
    internal var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    val factory: EventListener.Factory = EventListener.Factory { call ->
        val tag = call.request().tag(PlaybackCalls.Tag::class.java)
        if (tag == null) EventListener.NONE else Listener(tag)
    }

    private class Listener(private val tag: PlaybackCalls.Tag) : EventListener() {
        private var callStart = 0L
        private var dnsStart = 0L
        private var connectStart = 0L
        private var tlsStart = 0L
        private var r = Reading(channelId = tag.channelId, streamType = tag.streamType, attempt = tag.attempt)

        private fun now() = clock()

        override fun callStart(call: Call) { callStart = now() }

        override fun dnsStart(call: Call, domainName: String) { dnsStart = now() }

        override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
            r = r.copy(dnsMs = now() - dnsStart)
        }

        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
            connectStart = now()
        }

        override fun secureConnectStart(call: Call) { tlsStart = now() }

        override fun secureConnectEnd(call: Call, handshake: Handshake?) {
            r = r.copy(tlsMs = now() - tlsStart)
        }

        override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
            r = r.copy(connectMs = now() - connectStart)
        }

        override fun connectionAcquired(call: Call, connection: Connection) {
            r = r.copy(
                remoteIp = connection.route().socketAddress.address?.hostAddress.orEmpty(),
                protocol = connection.protocol().toString(),
            )
        }

        override fun responseHeadersEnd(call: Call, response: Response) {
            val first = r.ttfbMs < 0
            r = r.copy(
                ttfbMs = if (first) now() - callStart else r.ttfbMs,
                redirects = r.redirects + if (response.isRedirect) 1 else 0,
                httpCode = response.code,
            )
            // Publish at the first byte, not at call end: a live TS response
            // never ends, and the overlay should not wait an hour for it.
            _latest.value = r
        }

        override fun callFailed(call: Call, ioe: java.io.IOException) {
            _latest.value = r.copy(failed = true)
        }
    }
}
