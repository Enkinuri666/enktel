package tv.enktel.app.data.net

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * The app's DNS, switchable between the system resolver and DNS-over-HTTPS
 * without rebuilding a single OkHttp client.
 *
 * ### Why it exists
 *
 * Some ISPs answer the names of IPTV panels with a block page or nothing at
 * all, and some throttle whatever resolves through their own resolver. The
 * usual advice is a system VPN, which a Fire TV makes awkward and which slows
 * everything else on the box. Resolving the panel's name over HTTPS, at a
 * public resolver, gets past the DNS half of that with no VPN.
 *
 * ### Why it switches rather than being swapped
 *
 * Every client in the app derives from one, and the stream client's keep-alive
 * pool is what makes a channel change fast. Replacing the client to change a
 * setting would throw that pool away, so the client is built with this
 * resolver once, and the resolver reads [mode] on every lookup.
 *
 * ### Failing safe
 *
 * If the DoH resolver itself fails — the resolver is blocked too, or the box
 * has no route to it — the lookup falls back to the system resolver rather
 * than taking playback down. A viewer who turned DoH on to get *past* a block
 * should never end up with no DNS at all.
 *
 * The DoH client is a plain one with no interceptors and system DNS, built on
 * first use: it cannot use this resolver to find its own resolver.
 */
object SwitchableDns : Dns {

    const val OFF = "off"
    const val CLOUDFLARE = "cloudflare"
    const val QUAD9 = "quad9"
    val MODES = listOf(OFF, CLOUDFLARE, QUAD9)

    @Volatile
    var mode: String = OFF

    private val bootstrap: OkHttpClient by lazy { OkHttpClient.Builder().build() }

    private val cloudflare: Dns by lazy {
        DnsOverHttps.Builder()
            .client(bootstrap)
            .url("https://cloudflare-dns.com/dns-query".toHttpUrl())
            .bootstrapDnsHosts(
                InetAddress.getByName("1.1.1.1"),
                InetAddress.getByName("1.0.0.1"),
            )
            .build()
    }

    private val quad9: Dns by lazy {
        DnsOverHttps.Builder()
            .client(bootstrap)
            .url("https://dns.quad9.net/dns-query".toHttpUrl())
            .bootstrapDnsHosts(
                InetAddress.getByName("9.9.9.9"),
                InetAddress.getByName("149.112.112.112"),
            )
            .build()
    }

    /** The resolver for [mode]; null is the system one. */
    internal fun resolverFor(mode: String): Dns? = when (mode) {
        CLOUDFLARE -> cloudflare
        QUAD9 -> quad9
        else -> null
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val doh = resolverFor(mode) ?: return Dns.SYSTEM.lookup(hostname)
        return try {
            doh.lookup(hostname).ifEmpty { Dns.SYSTEM.lookup(hostname) }
        } catch (_: UnknownHostException) {
            Dns.SYSTEM.lookup(hostname)
        } catch (_: java.io.IOException) {
            Dns.SYSTEM.lookup(hostname)
        }
    }
}
