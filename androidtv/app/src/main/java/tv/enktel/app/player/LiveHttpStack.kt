package tv.enktel.app.player

import android.content.Context
import android.net.http.HttpEngine
import android.os.Build
import android.os.ext.SdkExtensions
import androidx.annotation.RequiresExtension
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.HttpEngineDataSource
import java.util.concurrent.Executors

/**
 * Which HTTP stack a live stream is read with.
 *
 * OkHttp, always, unless [PlaybackFeatureFlags.httpEngineForLive] is on *and*
 * the device has Android's built-in `HttpEngine` — Cronet shipped as part of
 * the OS, API 34+ or the S extension at version 7, with HTTP/2 and HTTP/3
 * over QUIC. On a CDN that speaks HTTP/3, QUIC recovers from packet loss
 * without the head-of-line stall a TCP connection takes, which is the case
 * for trying it on a lossy Wi-Fi link.
 *
 * It is experimental because of what it gives up, all of which lives in the
 * OkHttp stack:
 *  - [PlaybackCalls] session cancellation on a channel change, so on a
 *    one-connection line the old socket may overlap the new one;
 *  - the stream-health failover to backup gateways, the relay and the proxy;
 *  - DNS-over-HTTPS, the user-agent interceptor's per-provider agent, and
 *    [PlaybackNetTelemetry].
 *
 * So it is for testing against a known HTTP/3 source, not for a line capped
 * at one connection, and [allowedOn] holds it to that: the switch used to be
 * honoured on any line, with only the text beside it saying not to. VOD never
 * uses it: the multi-connection range reader and the disk cache are built on
 * OkHttp.
 */
@UnstableApi
object LiveHttpStack {

    /**
     * Whether the experimental stack may carry a channel on this line.
     *
     * Not on a line that allows one connection: without
     * [PlaybackCalls] nothing makes sure the old channel has let go before the
     * next one asks, and the panel answers the overlap by dropping one of them.
     *
     * @param maxConnections the line's published cap, 0 when it publishes none
     */
    fun allowedOn(maxConnections: Int): Boolean = maxConnections != 1

    fun factory(
        context: Context,
        okHttp: DataSource.Factory,
        useHttpEngine: Boolean,
        maxConnections: Int,
        userAgent: () -> String,
    ): DataSource.Factory {
        if (!useHttpEngine || !allowedOn(maxConnections)) return okHttp
        // The check is written out here, not behind a helper, so lint can see
        // it guards the call below.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 7
        ) {
            try {
                return httpEngineFactory(context, userAgent())
            } catch (t: Throwable) {
                android.util.Log.w("LiveHttpStack", "HttpEngine unavailable, staying on OkHttp", t)
            }
        }
        return okHttp
    }

    @RequiresExtension(extension = Build.VERSION_CODES.S, version = 7)
    private fun httpEngineFactory(context: Context, userAgent: String): DataSource.Factory {
        val engine = HttpEngine.Builder(context.applicationContext)
            .setEnableHttp2(true)
            .setEnableQuic(true)
            .build()
        return HttpEngineDataSource.Factory(engine, Executors.newSingleThreadExecutor())
            .setUserAgent(userAgent)
            // Media3's own default is 8 s of silence, shorter than the ten
            // seconds of video a panel sends at a time. See LIVE_READ_TIMEOUT_S.
            .setConnectionTimeoutMs((PlaybackPipeline.LIVE_CONNECT_TIMEOUT_S * 1_000).toInt())
            .setReadTimeoutMs((PlaybackPipeline.LIVE_READ_TIMEOUT_S * 1_000).toInt())
    }
}
