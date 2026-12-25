package tv.enktel.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.test.ext.junit.runners.AndroidJUnit4
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import tv.enktel.app.player.ParallelRangeDataSource
import tv.enktel.app.player.ResolvedUrls
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * How a film is fetched, against a local server shaped like an Xtream panel:
 * `/movie/…` answers with a redirect to `/cdn/…?token=N`, which serves ranges.
 *
 * On 1.112.3 a phone downloaded a film at 1.8–4.3 Mbps and ran out of buffer
 * 16 times in five minutes. On a one-connection line the film was fetched as
 * 4 MB ranges, one after another, each through the panel's slow redirect.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ParallelRangeFetchTest {

    private val file = ByteArray(1024 * 1024) { (it * 31 + 7).toByte() }
    private val small = ByteArray(200 * 1024) { (it * 17 + 3).toByte() }

    /** Every request the server saw: "path Range". */
    private val seen = Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var validToken = 1
    private lateinit var server: ServerSocket
    private var base = ""
    private val client = OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).build()

    @Before fun start() {
        ResolvedUrls.clear()
        server = ServerSocket(0)
        base = "http://127.0.0.1:${server.localPort}"
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { serve(s) }
            }
        }
    }

    @After fun stop() {
        runCatching { server.close() }
        ResolvedUrls.clear()
    }

    private fun serve(socket: Socket) = socket.use { s ->
        val input = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val out = s.getOutputStream()
        while (true) {
            val requestLine = input.readLine() ?: return
            if (requestLine.isBlank()) continue
            var range: String? = null
            while (true) {
                val h = input.readLine() ?: return
                if (h.isEmpty()) break
                if (h.startsWith("Range:", ignoreCase = true)) range = h.substringAfter(':').trim()
            }
            val target = requestLine.split(' ')[1]
            val path = target.substringBefore('?')
            seen += "$path $range"
            when {
                path.startsWith("/movie/") -> {
                    val name = path.removePrefix("/movie/")
                    out.write(
                        ("HTTP/1.1 302 Found\r\nLocation: $base/cdn/$name?token=$validToken\r\n" +
                            "Content-Length: 0\r\nConnection: keep-alive\r\n\r\n").toByteArray(),
                    )
                    out.flush()
                }
                path.startsWith("/cdn/") -> {
                    val token = target.substringAfter("token=", "").toIntOrNull()
                    if (token != validToken) {
                        out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: keep-alive\r\n\r\n".toByteArray())
                        out.flush()
                    } else {
                        val body = if (path.endsWith("small.mkv")) small else file
                        sendRange(out, body, range, cutShort = path.endsWith("short.mkv"))
                        if (path.endsWith("short.mkv")) return
                    }
                }
                else -> {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    out.flush()
                }
            }
        }
    }

    private fun sendRange(out: java.io.OutputStream, body: ByteArray, range: String?, cutShort: Boolean) {
        val spec = range?.removePrefix("bytes=") ?: "0-"
        val start = spec.substringBefore('-').toInt()
        val end = spec.substringAfter('-').toIntOrNull()?.coerceAtMost(body.size - 1) ?: (body.size - 1)
        val headers = buildString {
            append("HTTP/1.1 206 Partial Content\r\n")
            append("Content-Range: bytes $start-$end/${body.size}\r\n")
            if (cutShort) {
                // No length, closed half way: the shape of a server dropping an
                // idle connection.
                append("Connection: close\r\n")
            } else {
                append("Content-Length: ${end - start + 1}\r\n")
                append("Connection: keep-alive\r\n")
            }
            append("\r\n")
        }
        out.write(headers.toByteArray())
        val stop = if (cutShort) start + (end - start + 1) / 2 else end + 1
        out.write(body, start, stop - start)
        out.flush()
    }

    private fun source(connections: Int): DataSource =
        ParallelRangeDataSource.Factory(
            client,
            userAgent = { "test" },
            connections = connections,
            chunkBytes = 64 * 1024,
            minParallelBytes = 256 * 1024,
        ).createDataSource()

    private fun readAll(ds: DataSource, url: String, position: Long = 0): ByteArray {
        ds.open(DataSpec.Builder().setUri(Uri.parse(url)).setPosition(position).build())
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        try {
            while (true) {
                val n = ds.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
                out.write(buf, 0, n)
            }
        } finally {
            ds.close()
        }
        return out.toByteArray()
    }

    private fun hits(prefix: String) = seen.count { it.startsWith(prefix) }

    @Test fun `one connection fetches the film as one stream`() {
        val got = readAll(source(connections = 1), "$base/movie/film.mkv")
        assertArrayEquals(file, got)
        // One trip through the panel, one open-ended request to the file.
        assertEquals(1, hits("/movie/"))
        assertEquals(listOf("/cdn/film.mkv bytes=0-"), seen.filter { it.startsWith("/cdn/") })
    }

    @Test fun `a seek goes straight to where the panel redirected`() {
        readAll(source(connections = 1), "$base/movie/film.mkv")
        val got = readAll(source(connections = 1), "$base/movie/film.mkv", position = 1000)
        assertArrayEquals(file.copyOfRange(1000, file.size), got)
        assertEquals("the panel was asked once, not once per open", 1, hits("/movie/"))
        assertTrue(seen.contains("/cdn/film.mkv bytes=1000-"))
    }

    @Test fun `ranges in parallel skip the panel after the first`() {
        val got = readAll(source(connections = 3), "$base/movie/film.mkv")
        assertArrayEquals(file, got)
        assertEquals(1, hits("/movie/"))
        assertEquals(file.size / (64 * 1024), hits("/cdn/film.mkv"))
        assertTrue(ParallelRangeDataSource.lastFetch.parallel)
        assertTrue(ParallelRangeDataSource.lastFetch.redirectReused)
    }

    @Test fun `an expired redirect falls back to the panel`() {
        readAll(source(connections = 1), "$base/movie/film.mkv")
        validToken = 2 // the token the panel handed out has expired
        val got = readAll(source(connections = 1), "$base/movie/film.mkv", position = 500)
        assertArrayEquals(file.copyOfRange(500, file.size), got)
        assertEquals(2, hits("/movie/"))
        assertFalse(ResolvedUrls.isReusable("$base/movie/film.mkv"))
    }

    @Test fun `a file between one chunk and the parallel threshold is read whole`() {
        // Up to 1.112.3 this stopped where the first chunk ended.
        val got = readAll(source(connections = 3), "$base/movie/small.mkv")
        assertArrayEquals(small, got)
    }

    @Test fun `a stream the server cuts short is an error, not the end of the film`() {
        try {
            readAll(source(connections = 1), "$base/movie/short.mkv")
            fail("a short stream read as the end of the film")
        } catch (e: IOException) {
            // Media3 retries an IOException from where it got to.
        }
    }
}
