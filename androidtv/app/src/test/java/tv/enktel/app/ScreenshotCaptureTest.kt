package tv.enktel.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import coil3.request.allowHardware
import kotlinx.coroutines.runBlocking
import tv.enktel.app.data.db.Channel
import tv.enktel.app.data.db.DownloadEntry
import tv.enktel.app.data.db.EpgProgram
import tv.enktel.app.data.db.Profile
import tv.enktel.app.i18n.Lang
import tv.enktel.app.ui.theme.EnktelTheme
import tv.enktel.app.ui.theme.EnktelBg
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File

/**
 * Photographs the app, without a device.
 *
 * There is no emulator here — no KVM — so the usual answer to "we need
 * screenshots of the Android apps" is a mock-up drawn by hand, and a mock-up
 * in a user guide is a promise the app has not agreed to. Robolectric's native
 * graphics mode rasterises for real, so these are the shipped composables, the
 * shipped theme and the shipped strings, drawn by the same Skia the phone uses.
 *
 * It writes files rather than asserting anything, so `build.gradle.kts`
 * excludes it from the ordinary test task and `-Penktel.shots=1` opts in:
 *
 *     ./gradlew :app:testMobileDebugUnitTest -Penktel.shots=1 \
 *         -Penktel.shots.dir=/somewhere --tests '*ScreenshotCaptureTest'
 *
 * Run it once per flavour; see docs/SCREENSHOTS.md.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ScreenshotCaptureTest {

    @get:Rule val rule = createComposeRule()

    private companion object {
        /**
         * A mid-range phone in portrait, and a 1080p television.
         *
         * Robolectric sizes the screen from these, and the screen size is what
         * the layouts branch on — capturing everything at the default 320x480
         * would photograph a phone layout and label it a TV.
         */
        const val PHONE = "w411dp-h891dp-xhdpi"
        const val TV = "w960dp-h540dp-land-television-xhdpi-notouch"

        /**
         * A phone on its side. 891x411 is the PHONE qualifier rotated.
         *
         * The shape that exposed the Settings bug: wide enough that
         * `shape.narrow` said "roomy", short enough that the fixed header ate
         * the whole window and the settings under it were measured into
         * nothing.
         */
        const val PHONE_LAND = "w891dp-h411dp-land-xhdpi"

        /**
         * How long a shot with artwork waits for it.
         *
         * Posters are decoded on Coil's own threads in real time, and under
         * Robolectric each one takes the better part of a second. 40 steps is
         * enough to lay the screen out and is what an iterating run wants;
         * `-Penktel.shots.settle=200` waits for every poster, for the pass
         * whose pictures are going to be looked at.
         */
        val ART_STEPS: Int = System.getProperty("enktel.shots.settle")?.toIntOrNull() ?: 40
    }

    private val outDir: File by lazy {
        File(System.getProperty("enktel.shots.dir") ?: "build/shots").apply { mkdirs() }
    }

    /**
     * Written with the flavour in the name, so running the harness against
     * `mobile` and against `tv` fills the same directory with both sets
     * rather than one quietly overwriting the other.
     */
    private fun capture(name: String) {
        val img = rule.onRoot().captureToImage()
        val f = File(outDir, "$name-${BuildConfig.FLAVOR}.png")
        f.outputStream().use {
            img.asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        println("SHOT $name ${img.width}x${img.height} -> ${f.absolutePath}")
    }

    /**
     * Let a debounced screen finish before photographing it.
     *
     * Search waits 300 ms before it touches the guide, so a capture on the
     * first frame photographs the channel rail alone and reports "Sport (0)" —
     * a picture of the feature not working. One big `advanceTimeBy` is not
     * enough on its own: whether the effect's coroutine has been scheduled by
     * the time the clock jumps is a race, and it lost about half the time.
     * Stepping the clock and idling between steps gives it somewhere to be
     * resumed.
     */
    private fun settle(steps: Int = 20, stepMs: Long = 100, pauseMs: Long = 5) {
        repeat(steps) {
            rule.mainClock.advanceTimeBy(stepMs)
            rule.waitForIdle()
            // waitForIdle only waits for the composition. A screen that loads
            // its content with a suspending query hands that work to the IO
            // dispatcher, on a real thread the test clock knows nothing
            // about, so without a real pause the capture races it: the live
            // grid photographed its channels with no guide on them about half
            // the time, which looks exactly like a bug in the card.
            Thread.sleep(pauseMs)
        }
    }

    private fun themed(content: @Composable () -> Unit) = themed(Lang.EN, content)

    /**
     * The same screen, drawn in a chosen language, on the app's own surface.
     *
     * The background matters more than it sounds. Both shells paint EnktelBg
     * behind whatever screen is showing — MobileShell at its root, the TV
     * host at its — and most screens therefore do not paint one themselves.
     * Captured bare they came out on the harness's default light surface,
     * which turned near-white body text into near-white-on-pale and made
     * every render a photograph of a contrast problem the app does not have.
     * Two of the shots taken this way were nearly unreadable, and they were
     * the ones I was about to draw conclusions from.
     */
    private fun themed(lang: String, content: @Composable () -> Unit) {
        // Software bitmaps, for the camera's sake.
        //
        // Coil decodes to Bitmap.Config.HARDWARE by default, and a hardware
        // bitmap lives on the GPU: the capture here rasterises on the CPU and
        // draws nothing where one should be. Every poster came out as its
        // empty plate — except, confusingly, whichever one the Ambilight had
        // already decoded in software to read its colours, which then turned
        // up from the memory cache looking like proof that loading worked.
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        coil3.SingletonImageLoader.setUnsafe(
            coil3.ImageLoader.Builder(ctx).allowHardware(false).build(),
        )
        warmNativeGraphics()
        rule.setContent {
            // The look a new viewer gets. Left unset, EnktelTheme falls back
            // to Aurora, and the 1.107.0 before/after renders showed Aurora on
            // both sides instead of Frost and Broadcast.
            EnktelTheme(themeId = "night", lang = lang) {
                Box(Modifier.fillMaxSize().background(EnktelBg)) { content() }
            }
        }
    }

    // ── artwork ────────────────────────────────────────────────────────

    /**
     * A poster, painted here and loaded from disk.
     *
     * There is no network in this harness, so every title used to draw its
     * two-letter placeholder — and a streaming app photographed without a
     * single poster is a photograph of its empty state. It hid the hero banner
     * completely (Home only shows one for a title that has artwork), and it
     * made every judgement about how text sits over an image a guess.
     *
     * These are not real artwork and are not trying to be. They are the right
     * shape, they are different from each other, and they are bright in the
     * places a real poster is bright, which is what the layout needs to be
     * tested against.
     */
    private fun art(seed: Int, wide: Boolean = false): String {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir = File(ctx.cacheDir, "shot-art").apply { mkdirs() }
        val f = File(dir, "a$seed${if (wide) "w" else "p"}.png")
        if (!f.exists()) {
            val w = if (wide) 640 else 400
            val h = if (wide) 360 else 600
            val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(bmp)
            val hue = (seed * 47 % 360).toFloat()
            fun hsv(hh: Float, sat: Float, v: Float) =
                android.graphics.Color.HSVToColor(floatArrayOf((hh + 360f) % 360f, sat, v))
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            paint.shader = android.graphics.LinearGradient(
                0f, 0f, w.toFloat(), h.toFloat(),
                hsv(hue, 0.55f, 0.85f), hsv(hue + 50f, 0.85f, 0.22f),
                android.graphics.Shader.TileMode.CLAMP,
            )
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            // A light source and a dark mass, so there is a highlight for
            // captions to fight and a shadow for them to disappear into.
            paint.shader = android.graphics.RadialGradient(
                w * 0.7f, h * 0.28f, w * 0.55f,
                hsv(hue - 25f, 0.25f, 1f), android.graphics.Color.TRANSPARENT,
                android.graphics.Shader.TileMode.CLAMP,
            )
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            paint.shader = null
            paint.color = hsv(hue + 180f, 0.6f, 0.12f)
            paint.alpha = 150
            c.drawCircle(w * 0.25f, h * 0.8f, w * 0.5f, paint)
            f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        return f.absolutePath
    }

    // ── the graph, with just enough in it to draw ──────────────────────

    /**
     * Touch the native graphics runtime from this thread before anything else can.
     *
     * Robolectric's native graphics looks up a table of Java classes over JNI
     * the first time something needs them, and if that first something is an
     * image decoder on a background thread the lookup fails and the runtime
     * does not throw — it aborts:
     *
     *     JniConstants F  Class not found: java/nio/IntBuffer
     *     Process 'Gradle Test Executor' finished with non-zero exit value 134
     *
     * Which thread gets there first depends on which test the run starts
     * with. A capture of a screen with artwork, run first, loses the race
     * about half the time; the same capture after any other test never does.
     * It took the whole JVM with it and reported no failing test, so it read
     * as the build machine misbehaving.
     *
     * A bitmap made, read back through an NIO buffer and decoded here, on the
     * test thread, settles the table before a decoder thread exists.
     */
    private fun warmNativeGraphics() {
        val bitmap = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsToBuffer(java.nio.IntBuffer.allocate(4))
        bitmap.copyPixelsToBuffer(java.nio.ByteBuffer.allocate(16))
        val png = java.io.ByteArrayOutputStream()
        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, png)
        android.graphics.BitmapFactory.decodeByteArray(png.toByteArray(), 0, png.size())
    }

    private fun graph(): AppGraph =
        AppGraph(ApplicationProvider.getApplicationContext())

    /**
     * [synced] marks the catalogue as already fetched. Left false, Home draws
     * its first-run "Downloading your playlist…" card over everything — which
     * is correct for a new line and useless for photographing Home.
     */
    private fun seedProfile(g: AppGraph, synced: Boolean = false): Long = runBlocking {
        g.db.profileDao().insert(
            Profile(
                name = "My EnkTel line",
                kind = "xtream",
                server = "https://x-api.cc",
                username = "enktel_demo",
                password = "demo",
                expiresAt = System.currentTimeMillis() + 30L * 86_400_000,
                maxConnections = 3,
                lastSync = if (synced) System.currentTimeMillis() - 3_600_000 else 0L,
            ),
        )
    }

    private fun seedChannels(g: AppGraph, profileId: Long): Unit = runBlocking {
        val names = listOf(
            "AU | Channel 7 HD", "AU | Channel 9 HD", "AU | Channel 10 HD", "AU | ABC TV HD",
            "AU | SBS HD", "AU | Fox Sports 501", "AU | Fox Sports 502", "AU | Fox League HD",
            "AU | Fox Footy HD", "AU | Fox Cricket HD", "AU | beIN Sports 1", "AU | ESPN HD",
            "AU | Discovery HD", "AU | National Geographic", "AU | Nickelodeon",
            "UK | Sky Sports Main Event", "UK | BBC One HD", "US | HBO HD",
        )
        g.db.contentDao().upsertChannels(
            names.mapIndexed { i, n ->
                Channel(
                    key = "$profileId:${1000 + i}",
                    profileId = profileId,
                    streamId = (1000 + i).toLong(),
                    name = n,
                    num = i + 1,
                    categoryId = "1",
                    categoryName = "Australia",
                    epgId = "ch.$i",
                    sortIdx = i,
                )
            },
        )
        // A guide on every channel, at a different point in each — otherwise
        // the grid renders with no progress bars at all and the capture
        // proves nothing about them. The last entry is a day-long block, the
        // shape a line with no real EPG publishes: its card should show the
        // title and no countdown.
        val now = System.currentTimeMillis()
        val minute = 60_000L
        val titles = listOf(
            "Seven News at Six", "A Current Affair", "The Project", "7.30",
            "Insight", "NRL: Panthers v Storm", "AFL: Carlton v Collingwood",
            "League Live", "Footy Classified", "Test Cricket: Day 3",
            "LaLiga: Real Betis v Sevilla", "SportsCenter",
            "Gold Rush", "Air Crash Investigation", "SpongeBob SquarePants",
            "Premier League: Arsenal v Chelsea", "BBC News at Ten", "Succession",
        )
        g.db.epgDao().insertAll(
            titles.mapIndexed { i, title ->
                // On air now in every case, at a different point in each.
                val startedMinutesAgo = (7L + i * 11L) % 95L + 3L
                val leftMinutes = if (i == titles.lastIndex) 13 * 60L else 5L + (i * 17L) % 80L
                EpgProgram(
                    profileId = profileId,
                    epgId = "ch.$i",
                    startMs = now - startedMinutesAgo * minute,
                    endMs = now + leftMinutes * minute,
                    title = title,
                )
            },
        )
    }

    /**
     * Sports channels with a fixture on each, so the Sport rail has something
     * to draw. The channel names matter: the classifier reads them, so
     * "Sky Sports Football HD" is what makes "Ajax - PSV" land under Football
     * with no league named in the title.
     */
    private fun seedSport(g: AppGraph, profileId: Long): Unit = runBlocking {
        val now = System.currentTimeMillis()
        val hour = 3_600_000L
        val channels = listOf(
            Triple("UK | Sky Sports Main Event", "sky.main", "UK | SPORTS"),
            Triple("UK | Sky Sports Premier League", "sky.pl", "UK | SPORTS"),
            Triple("UK | TNT Sports 1 HD", "tnt.1", "UK | SPORTS"),
            Triple("US | ESPN HD", "espn", "US | SPORTS"),
        )
        g.db.contentDao().upsertChannels(
            channels.mapIndexed { i, (name, epgId, cat) ->
                Channel(
                    key = "$profileId:${2000 + i}", profileId = profileId,
                    streamId = (2000 + i).toLong(), name = name, num = 500 + i,
                    categoryId = "9", categoryName = cat, epgId = epgId, sortIdx = 100 + i,
                )
            },
        )
        g.db.epgDao().insertAll(
            listOf(
                // The same fixture on two feeds — the rail folds them into one
                // row and says so, which is the behaviour worth photographing.
                EpgProgram(
                    profileId = profileId, epgId = "sky.main",
                    startMs = now - hour, endMs = now + hour,
                    title = "Premier League: Arsenal v Chelsea",
                ),
                EpgProgram(
                    profileId = profileId, epgId = "sky.pl",
                    startMs = now - hour, endMs = now + hour,
                    title = "Premier League: Arsenal v Chelsea",
                ),
                EpgProgram(
                    profileId = profileId, epgId = "tnt.1",
                    startMs = now + 2 * hour, endMs = now + 4 * hour,
                    title = "Premier League: Liverpool v Everton",
                ),
                EpgProgram(
                    profileId = profileId, epgId = "espn",
                    startMs = now + 5 * hour, endMs = now + 8 * hour,
                    title = "Premier League Review",
                ),
            ),
        )
    }

    /** A film library, so Movies has posters and categories to lay out. */
    private fun seedMovies(g: AppGraph, profileId: Long, withArt: Boolean = false): Unit = runBlocking {
        g.db.contentDao().upsertCategories(
            listOf("Action", "Drama", "Comedy", "Documentary").mapIndexed { i, name ->
                tv.enktel.app.data.db.Category(
                    key = "$profileId:vod:v$i", profileId = profileId, kind = "vod",
                    categoryId = "v$i", name = name, sortIdx = i,
                )
            },
        )
        val titles = listOf(
            "The Northern Line" to 2021, "Ridgeline" to 2019, "Harbourlight" to 2023,
            "Ashgrove" to 2018, "The Long Weekend" to 2022, "Saltmarsh" to 2020,
            "Winterfold" to 2024, "Quarry Road" to 2017, "The Cold Coast" to 2016,
            "Brightwater" to 2025, "Ninepin" to 2015, "Low Country" to 2014,
        )
        g.db.contentDao().upsertMovies(
            titles.mapIndexed { i, (name, year) ->
                tv.enktel.app.data.db.Movie(
                    key = "$profileId:m$i", profileId = profileId, streamId = (3000 + i).toLong(),
                    name = name, year = year, categoryId = "v${i % 4}",
                    genre = listOf("Action", "Drama", "Comedy", "Documentary")[i % 4],
                    addedAt = System.currentTimeMillis() - i * 86_400_000L,
                    poster = if (withArt) art(i) else "",
                    // A real 16:9 backdrop on the first few, so the Home hero
                    // capture exercises the wide-art path rather than a
                    // top-cropped poster.
                    backdrop = if (withArt && i < 5) art(i, wide = true) else "",
                    rating = if (withArt) 6.1 + (i * 7 % 30) / 10.0 else 0.0,
                    plot = if (withArt) {
                        "A signalman on the last night train north finds a passenger who was " +
                            "not on the manifest, and a timetable that no longer matches the line."
                    } else {
                        ""
                    },
                )
            },
        )
    }

    /** Enough of a box set to photograph the page it opens on. */
    private fun seedSeries(g: AppGraph, profileId: Long, withArt: Boolean = false): Unit = runBlocking {
        g.db.contentDao().upsertSeries(
            listOf("Harbourlight" to 2023, "Quarry Road" to 2017, "Ninepin" to 2015)
                .mapIndexed { i, (name, year) ->
                    tv.enktel.app.data.db.Series(
                        key = "$profileId:s$i", profileId = profileId,
                        seriesId = (4000 + i).toLong(), name = name, year = year,
                        genre = listOf("Drama", "Crime", "Comedy")[i % 3],
                        plot = "Three seasons of it, and the third is the one people talk about.",
                        rating = 7.4 + i * 0.3,
                        poster = if (withArt) art(40 + i) else "",
                    )
                },
        )
    }

    private fun seedDownloads(g: AppGraph, profileId: Long): Unit = runBlocking {
        val rows = listOf(
            DownloadEntry(
                id = "d1", profileId = profileId, kind = "movie", refId = 1,
                title = "The Northern Line", sourceUrl = "https://example.invalid/1",
                status = "RUNNING", progressPct = 62,
                sizeBytes = 4_100_000_000, downloadedBytes = 2_542_000_000,
            ),
            DownloadEntry(
                id = "d2", profileId = profileId, kind = "episode", refId = 2,
                seriesKey = "$profileId:9", seriesName = "Ridgeline", season = 2, episode = 4,
                title = "The Long Weekend", sourceUrl = "https://example.invalid/2",
                status = "RUNNING", progressPct = 18,
                sizeBytes = 1_800_000_000, downloadedBytes = 324_000_000,
            ),
            DownloadEntry(
                id = "d3", profileId = profileId, kind = "episode", refId = 3,
                seriesKey = "$profileId:9", seriesName = "Ridgeline", season = 2, episode = 5,
                title = "Ashgrove", sourceUrl = "https://example.invalid/3",
                status = "PAUSED", progressPct = 45,
                sizeBytes = 1_600_000_000, downloadedBytes = 720_000_000,
            ),
            DownloadEntry(
                id = "d4", profileId = profileId, kind = "movie", refId = 4,
                title = "Harbourlight", sourceUrl = "https://example.invalid/4",
                status = "DONE", progressPct = 100,
                filePath = "/storage/emulated/0/Movies/Harbourlight.mkv",
                sizeBytes = 3_872_000_000, downloadedBytes = 3_872_000_000,
            ),
        )
        rows.forEach { g.db.downloadDao().upsert(it) }
        // Without this the header reads "0 B on device" beside three
        // downloads, which is real app behaviour before the first tick and a
        // lie in a still photograph of it.
        g.downloads.refreshTotals()
    }

    // ── the screens ────────────────────────────────────────────────────

    @Test
    @Config(qualifiers = PHONE)
    fun onboarding() {
        val g = graph()
        themed { tv.enktel.app.ui.screens.OnboardingScreen(g) {} }
        capture("onboarding")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun downloads() {
        val g = graph()
        val p = seedProfile(g)
        seedDownloads(g, p)
        themed {
            // A real controller with no graph attached: the screen only holds
            // it to navigate on a tap, and a still capture never taps.
            val nav = androidx.navigation.compose.rememberNavController()
            tv.enktel.app.ui.downloads.DownloadsScreen(g, nav)
        }
        capture("downloads")
    }

    /** The branded category row that opens Home. See CategoryTiles. */
    @Test
    @Config(qualifiers = PHONE)
    fun categoryTiles() {
        themed {
            androidx.compose.foundation.layout.Box(
                androidx.compose.ui.Modifier
                    .fillMaxWidth()
                    .background(tv.enktel.app.ui.theme.EnktelBg)
                    .padding(vertical = 20.dp),
            ) {
                tv.enktel.app.ui.screens.CategoryTiles(
                    padHoriz = 16.dp, compact = true,
                    expiry = "This line expires in 12 days.", onSelect = {},
                )
            }
        }
        capture("category-tiles")
    }

    @Test
    @Config(qualifiers = TV)
    fun categoryTilesOnTelevision() {
        themed {
            androidx.compose.foundation.layout.Box(
                androidx.compose.ui.Modifier
                    .fillMaxWidth()
                    .background(tv.enktel.app.ui.theme.EnktelBg)
                    .padding(vertical = 28.dp),
            ) {
                tv.enktel.app.ui.screens.CategoryTiles(
                    padHoriz = 48.dp, compact = false,
                    expiry = "This line expires in 12 days.", onSelect = {},
                )
            }
        }
        capture("category-tiles-bigscreen")
    }

    /** The other half of the short menu. See MoreScreen. */
    @Test
    @Config(qualifiers = PHONE)
    fun search() {
        val g = graph()
        val p = seedProfile(g)
        seedChannels(g, p)
        seedSport(g, p)
        themed {
            tv.enktel.app.ui.screens.SearchScreen(
                g,
                androidx.navigation.compose.rememberNavController(),
                initialQuery = "premier league",
            )
        }
        settle()
        capture("search")
    }

    @Test
    @Config(qualifiers = TV)
    fun searchOnTelevision() {
        val g = graph()
        val p = seedProfile(g)
        seedChannels(g, p)
        seedSport(g, p)
        themed {
            tv.enktel.app.ui.screens.SearchScreen(
                g,
                androidx.navigation.compose.rememberNavController(),
                initialQuery = "premier league",
            )
        }
        settle()
        capture("search-bigscreen")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun signInSerboCroatian() {
        val g = graph()
        themed(tv.enktel.app.i18n.Lang.SH) {
            tv.enktel.app.ui.screens.OnboardingScreen(g) {}
        }
        capture("onboarding-sh")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun moreSerboCroatian() {
        themed(tv.enktel.app.i18n.Lang.SH) {
            tv.enktel.app.ui.screens.MoreScreen(onSelect = {})
        }
        capture("more-sh")
    }

    @Test
    @Config(qualifiers = TV)
    fun moreSerboCroatianOnTelevision() {
        themed(tv.enktel.app.i18n.Lang.SH) {
            tv.enktel.app.ui.screens.MoreScreen(onSelect = {})
        }
        capture("more-sh-bigscreen")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun searchSerboCroatian() {
        val g = graph()
        val p = seedProfile(g)
        seedChannels(g, p)
        seedSport(g, p)
        themed(tv.enktel.app.i18n.Lang.SH) {
            tv.enktel.app.ui.screens.SearchScreen(
                g,
                androidx.navigation.compose.rememberNavController(),
                initialQuery = "premier league",
            )
        }
        settle()
        capture("search-sh")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun settingsLanguage() {
        val g = graph()
        seedProfile(g)
        themed {
            tv.enktel.app.ui.screens.SettingsScreen(
                g,
                androidx.navigation.compose.rememberNavController(),
            )
        }
        settle()
        capture("settings-language")
    }

    @Test
    @Config(qualifiers = PHONE_LAND)
    fun settingsLandscapePhone() {
        val g = graph()
        seedProfile(g)
        themed {
            tv.enktel.app.ui.screens.SettingsScreen(
                g,
                androidx.navigation.compose.rememberNavController(),
            )
        }
        settle()
        capture("settings-landscape")
    }

    @Test
    @Config(qualifiers = TV)
    fun settingsOnTelevision() {
        val g = graph()
        seedProfile(g)
        themed {
            tv.enktel.app.ui.screens.SettingsScreen(
                g,
                androidx.navigation.compose.rememberNavController(),
            )
        }
        settle()
        capture("settings-bigscreen")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun liveBrowser() {
        val g = graph()
        val p = seedProfile(g)
        seedChannels(g, p)
        seedSport(g, p)
        themed {
            tv.enktel.app.ui.live.ChannelBrowserScreen(
                g,
                androidx.navigation.compose.rememberNavController(),
            )
        }
        settle()
        capture("live-browser")
    }

    @Test
    @Config(qualifiers = TV)
    fun liveBrowserOnTelevision() {
        val g = graph()
        val p = seedProfile(g)
        seedChannels(g, p)
        seedSport(g, p)
        themed {
            tv.enktel.app.ui.live.ChannelBrowserScreen(
                g,
                androidx.navigation.compose.rememberNavController(),
            )
        }
        settle()
        capture("live-browser-bigscreen")
    }

    /**
     * The page a viewer lands on from the grid — and the way back off it.
     *
     * Photographed because the back arrow is a corner control over a poster
     * layout, which is exactly the kind of thing that reads fine in code and
     * sits on top of the artwork on a real screen.
     */
    @Test
    @Config(qualifiers = PHONE)
    fun movieDetails() {
        // The catalogue with artwork. This used to seed bare rows, so the
        // poster — the largest thing on the page — was a grey box in the one
        // capture meant for judging how the page looks on a phone.
        val g = graph()
        val p = everything(g)
        themed {
            tv.enktel.app.ui.vod.MovieDetailsScreen(
                g,
                androidx.navigation.compose.rememberNavController(),
                key = "$p:m0",
            )
        }
        settle(steps = ART_STEPS, pauseMs = 40)
        capture("movie-details")
    }

    /** The box-set page, whose poster sits where the back arrow would fall. */
    @Test
    @Config(qualifiers = PHONE)
    fun seriesDetails() {
        val g = graph()
        val p = everything(g)
        themed {
            tv.enktel.app.ui.vod.SeriesDetailsScreen(
                g,
                androidx.navigation.compose.rememberNavController(),
                key = "$p:s0",
            )
        }
        settle(steps = ART_STEPS, pauseMs = 40)
        capture("series-details")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun movies() {
        val g = graph()
        val p = seedProfile(g)
        seedMovies(g, p)
        themed {
            tv.enktel.app.ui.vod.MoviesScreen(
                g,
                androidx.navigation.compose.rememberNavController(),
            )
        }
        settle()
        capture("movies")
    }

    @Test
    @Config(qualifiers = TV)
    fun moviesOnTelevision() {
        val g = graph()
        val p = seedProfile(g)
        seedMovies(g, p)
        themed {
            tv.enktel.app.ui.vod.MoviesScreen(
                g,
                androidx.navigation.compose.rememberNavController(),
            )
        }
        settle()
        capture("movies-bigscreen")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun more() {
        themed { tv.enktel.app.ui.screens.MoreScreen(onSelect = {}) }
        capture("more")
    }

    @Test
    @Config(qualifiers = TV)
    fun moreOnTelevision() {
        themed { tv.enktel.app.ui.screens.MoreScreen(onSelect = {}) }
        capture("more-bigscreen")
    }

    @Test
    @Config(qualifiers = TV)
    fun onboardingOnTelevision() {
        val g = graph()
        themed { tv.enktel.app.ui.screens.OnboardingScreen(g) {} }
        capture("onboarding-bigscreen")
    }

    @Test
    @Config(qualifiers = TV)
    fun downloadsOnTelevision() {
        val g = graph()
        val p = seedProfile(g)
        seedDownloads(g, p)
        themed {
            val nav = androidx.navigation.compose.rememberNavController()
            tv.enktel.app.ui.downloads.DownloadsScreen(g, nav)
        }
        capture("downloads-bigscreen")
    }

    // ── the rest of the app ────────────────────────────────────────────
    //
    // Added for the redesign. A design pass that is checked against six
    // screens is a design pass on six screens: everything not photographed
    // was being restyled blind, through shared components, on the strength
    // of "it compiles".

    private fun everything(g: AppGraph): Long {
        val p = seedProfile(g, synced = true)
        seedChannels(g, p)
        seedSport(g, p)
        seedMovies(g, p, withArt = true)
        seedSeries(g, p, withArt = true)
        return p
    }

    private fun shot(name: String, body: @Composable (AppGraph, androidx.navigation.NavHostController) -> Unit) {
        val g = graph()
        everything(g)
        themed { body(g, androidx.navigation.compose.rememberNavController()) }
        // Longer than the default, and with a real pause: posters are decoded
        // on Coil's own threads, which the test clock cannot hurry.
        settle(steps = ART_STEPS, pauseMs = 40)
        capture(name)
    }

    @Test @Config(qualifiers = PHONE)
    fun home() = homeShot("home")

    @Test @Config(qualifiers = TV)
    fun homeOnTelevision() = homeShot("home-bigscreen")

    /**
     * The whole of Home in one picture, on a screen tall enough to lay out
     * every rail. A normal capture shows the banner and the top of one rail,
     * which says nothing about the order of the page under it.
     */
    @Test @Config(qualifiers = "w411dp-h2600dp-xhdpi")
    fun homeFull() = homeShot("home-full")

    @Test @Config(qualifiers = "w960dp-h2000dp-television-xhdpi-notouch")
    fun homeFullOnTelevision() = homeShot("home-full-bigscreen")

    /**
     * Home with what a real line has and the generic seed does not: films new
     * since the last sync, films with 16:9 art, a played film, and an ex-Yu
     * film and series category, the way Balkan panels label them.
     */
    private fun homeShot(name: String) {
        val g = graph()
        val p = everything(g)
        seedHomeExtras(g, p)
        themed { tv.enktel.app.ui.screens.HomeScreen(g, androidx.navigation.compose.rememberNavController()) }
        settle(steps = ART_STEPS, pauseMs = 40)
        capture(name)
    }

    private fun seedHomeExtras(g: AppGraph, profileId: Long): Unit = runBlocking {
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        g.db.contentDao().upsertCategories(
            listOf(
                tv.enktel.app.data.db.Category(
                    key = "$profileId:vod:y0", profileId = profileId, kind = "vod",
                    categoryId = "y0", name = "EX-YU | FILMOVI", sortIdx = 10,
                ),
                tv.enktel.app.data.db.Category(
                    key = "$profileId:series:ys0", profileId = profileId, kind = "series",
                    categoryId = "ys0", name = "EX-YU | SERIJE", sortIdx = 10,
                ),
            ),
        )
        val films = listOf(
            "Ljeto na Visu", "Kad svane dan", "Zagorje", "Posljednji vlak",
            "Plavi most", "Sjena Neretve", "Dalmatinska noć", "Dunavski put",
        )
        g.db.contentDao().upsertMovies(
            films.mapIndexed { i, name ->
                tv.enktel.app.data.db.Movie(
                    key = "$profileId:y$i", profileId = profileId, streamId = (5000 + i).toLong(),
                    name = name, year = year - (i % 4), categoryId = "y0",
                    genre = listOf("Drama", "Comedy", "Thriller", "Romance")[i % 4],
                    addedAt = (now - i * day) / 1000L,
                    // Half of them new since the last sync, for Just Added.
                    firstSeenAt = if (i % 2 == 0) now - i * day else 0L,
                    rating = 7.0 + (i % 5) / 2.0,
                    poster = art(60 + i),
                    backdrop = art(60 + i, wide = true),
                    plot = "Jedno ljeto na otoku, i obitelj koja se nakon dvadeset godina vraća kući.",
                )
            },
        )
        g.db.contentDao().upsertSeries(
            listOf("Mali grad", "Kumovi", "Novine", "Na granici").mapIndexed { i, name ->
                tv.enktel.app.data.db.Series(
                    key = "$profileId:ys$i", profileId = profileId,
                    seriesId = (6000 + i).toLong(), name = name, year = year - i,
                    categoryId = "ys0", genre = "Drama", rating = 7.8 - i * 0.2,
                    poster = art(80 + i),
                )
            },
        )
        // Two films part-watched, so Jump back in has something to show.
        listOf(1 to 0.35, 6 to 0.7).forEach { (i, frac) ->
            g.content.saveProgress(
                tv.enktel.app.data.db.WatchProgress(
                    key = "$profileId:vod:${3000 + i}", profileId = profileId, kind = "vod",
                    refId = (3000 + i).toLong(), name = listOf(
                        "The Northern Line", "Ridgeline", "Harbourlight", "Ashgrove",
                        "The Long Weekend", "Saltmarsh", "Winterfold",
                    )[i],
                    poster = art(i, wide = true), url = "http://x/$i.mp4",
                    positionMs = (frac * 6_000_000).toLong(), durationMs = 6_000_000,
                    updatedAt = now - i * 60_000L,
                ),
            )
        }
    }

    @Test @Config(qualifiers = PHONE)
    fun discover() = discoverShot("discover")

    @Test @Config(qualifiers = TV)
    fun discoverOnTelevision() = discoverShot("discover-bigscreen")

    /**
     * Discover is defined by how it stacks a catalogue into rows per
     * streaming service, so a screenshot that exercises it has to seed
     * categories whose names the badge registry recognises — the generic
     * Movies seed uses plain "Action/Drama/Comedy" labels and would leave
     * the brand rails empty on the capture.
     */
    private fun discoverShot(name: String) {
        val g = graph()
        val p = seedProfile(g, synced = true)
        seedDiscoverCatalogue(g, p)
        themed { tv.enktel.app.ui.discover.DiscoverScreen(g, androidx.navigation.compose.rememberNavController()) }
        settle(steps = ART_STEPS, pauseMs = 40)
        capture(name)
    }

    private fun seedDiscoverCatalogue(g: AppGraph, profileId: Long): Unit = runBlocking {
        val now = System.currentTimeMillis()
        // Platform-flavoured categories, in the panel-labelling style that
        // real Xtream lines use — StreamingBadges picks the platform out of
        // these names by case-insensitive substring.
        val cats = listOf(
            "VOD | NETFLIX", "VOD | DISNEY+", "VOD | HULU", "VOD | PRIME VIDEO",
            "VOD | PARAMOUNT+", "VOD | HBO MAX", "VOD | APPLE TV+",
        )
        g.db.contentDao().upsertCategories(
            cats.mapIndexed { i, name ->
                tv.enktel.app.data.db.Category(
                    key = "$profileId:vod:d$i", profileId = profileId, kind = "vod",
                    categoryId = "d$i", name = name, sortIdx = i,
                )
            },
        )
        val titles = listOf(
            "The Northern Line", "Ridgeline", "Harbourlight", "Ashgrove", "The Long Weekend",
            "Saltmarsh", "Winterfold", "Quarry Road", "The Cold Coast", "Brightwater",
            "Ninepin", "Low Country", "Signal Hill", "Tideline", "Hollowmere",
            "Riverstone", "Blue Hour", "Headland", "Last Ferry", "Mapleford",
            "Driftwood", "Starboard", "Polar Night", "Keeper's Light", "Watchtower",
            "Fjordlight", "Coldstream", "Hawthorne", "Wayfarer",
        )
        val genres = listOf("Action", "Drama", "Comedy", "Documentary", "Sci-Fi", "Thriller")
        g.db.contentDao().upsertMovies(
            titles.mapIndexed { i, name ->
                tv.enktel.app.data.db.Movie(
                    key = "$profileId:m$i", profileId = profileId, streamId = (3000 + i).toLong(),
                    name = name, year = 2016 + (i % 10),
                    categoryId = "d${i % cats.size}",
                    genre = genres[i % genres.size],
                    addedAt = (now - i * 86_400_000L) / 1000L,
                    firstSeenAt = now - i * 86_400_000L,
                    rating = 6.3 + (i * 7 % 30) / 10.0,
                    poster = art(i),
                )
            },
        )
    }

    /** Home inside the rail it is actually shown in. */
    @Test @Config(qualifiers = TV)
    fun shellOnTelevision() = shot("shell-bigscreen") { g, nav ->
        tv.enktel.app.ui.components.TvNavShell(currentRoute = "home", onSelect = {}) { pad ->
            Box(Modifier.padding(pad)) { tv.enktel.app.ui.screens.HomeScreen(g, nav) }
        }
    }

    /** Home inside the bottom bar it is actually shown in. */
    @Test @Config(qualifiers = PHONE)
    fun shell() = shot("shell") { g, nav ->
        tv.enktel.app.ui.mobile.MobileScaffold(nav = nav, currentRoute = "home") { pad ->
            Box(Modifier.padding(pad)) { tv.enktel.app.ui.screens.HomeScreen(g, nav) }
        }
    }

    /** Home with a channel docked: the phone's player bar above the tabs. */
    @Test @Config(qualifiers = PHONE)
    fun shellWithDockedPlayer() = shot("shell-docked") { g, nav ->
        tv.enktel.app.ui.mobile.MobileScaffold(
            nav = nav, currentRoute = "home",
            miniBar = {
                tv.enktel.app.ui.player.MiniBarContent(
                    title = "AU | Channel 9 HD", subtitle = "A Current Affair",
                    live = true, playing = true, progress = 0f,
                    onToggle = {}, onExpand = {}, onClose = {},
                ) {
                    Box(
                        Modifier.fillMaxSize().background(
                            androidx.compose.ui.graphics.Brush.linearGradient(
                                listOf(androidx.compose.ui.graphics.Color(0xFF2B3A4A), androidx.compose.ui.graphics.Color(0xFF6B4E3A)),
                            ),
                        ),
                    )
                }
            },
        ) { pad ->
            Box(Modifier.padding(pad)) { tv.enktel.app.ui.screens.HomeScreen(g, nav) }
        }
    }

    @Test @Config(qualifiers = TV)
    fun guideOnTelevision() = shot("guide-bigscreen") { g, nav -> tv.enktel.app.ui.guide.GuideScreen(g, nav) }

    @Test @Config(qualifiers = PHONE)
    fun guide() = shot("guide") { g, nav -> tv.enktel.app.ui.guide.GuideScreen(g, nav) }

    @Test @Config(qualifiers = TV)
    fun seriesOnTelevision() = shot("series-bigscreen") { g, nav -> tv.enktel.app.ui.vod.SeriesScreen(g, nav) }

    @Test @Config(qualifiers = PHONE)
    fun series() = shot("series") { g, nav -> tv.enktel.app.ui.vod.SeriesScreen(g, nav) }

    @Test @Config(qualifiers = TV)
    fun movieDetailsOnTelevision() {
        val g = graph()
        val p = everything(g)
        themed {
            tv.enktel.app.ui.vod.MovieDetailsScreen(
                g, androidx.navigation.compose.rememberNavController(), key = "$p:m0",
            )
        }
        settle(steps = ART_STEPS, pauseMs = 40)
        capture("movie-details-bigscreen")
    }

    @Test @Config(qualifiers = TV)
    fun seriesDetailsOnTelevision() {
        val g = graph()
        val p = everything(g)
        themed {
            tv.enktel.app.ui.vod.SeriesDetailsScreen(
                g, androidx.navigation.compose.rememberNavController(), key = "$p:s0",
            )
        }
        settle(steps = ART_STEPS, pauseMs = 40)
        capture("series-details-bigscreen")
    }

    @Test @Config(qualifiers = PHONE)
    fun recordings() = shot("recordings") { g, nav -> tv.enktel.app.ui.screens.RecordingsScreen(g, nav) }

    @Test @Config(qualifiers = TV)
    fun recordingsOnTelevision() = shot("recordings-bigscreen") { g, nav -> tv.enktel.app.ui.screens.RecordingsScreen(g, nav) }

    /**
     * Recordings with something in it, on a device that has not allowed exact
     * alarms — the state in which the permission card appears. The screen had
     * only ever been photographed empty, which is the one state where none of
     * its rows, sections or actions exist to be looked at.
     */
    private fun recordingsInUse(name: String) {
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val g = graph()
        everything(g)
        val now = System.currentTimeMillis()
        fun row(title: String, channel: String, status: String, startMs: Long, endMs: Long, bytes: Long = 0) =
            tv.enktel.app.data.db.Recording(
                profileId = 1, title = title, channelName = channel,
                streamUrl = "http://example.invalid/1.ts", status = status,
                startMs = startMs, endMs = endMs, sizeBytes = bytes,
            )
        runBlocking {
            // The graph's start-up sweep closes any row marked RECORDING, on
            // the reasoning that a new process cannot be recording yet. Let it
            // finish before handing it one, or the "Recording Now" section
            // this capture exists to show is sometimes empty.
            g.staleRecordingsClosed.join()
            val dao = g.db.recordingDao()
            dao.insert(row("Arsenal v Chelsea", "Sky Sports Main Event", "RECORDING", now - 40 * 60_000, now + 65 * 60_000, 1_300L shl 20))
            dao.insert(row("Bathurst 1000 — Qualifying", "Fox Sports 501", "SCHEDULED", now + 135 * 60_000, now + 255 * 60_000))
            dao.insert(row("Seven News at Six", "Channel 7 HD", "SCHEDULED", now + 26 * 3_600_000L, now + 27 * 3_600_000L))
            dao.insert(row("The Project", "Channel 10 HD", "DONE", now - 26 * 3_600_000L, now - 25 * 3_600_000L, 2_100L shl 20))
            dao.insert(row("Gold Rush", "Discovery HD", "FAILED", now - 50 * 3_600_000L, now - 49 * 3_600_000L))
        }
        themed {
            tv.enktel.app.ui.screens.RecordingsScreen(g, androidx.navigation.compose.rememberNavController())
        }
        settle(steps = ART_STEPS, pauseMs = 40)
        capture(name)
    }

    @Test @Config(qualifiers = PHONE)
    fun recordingsInUse() = recordingsInUse("recordings-in-use")

    @Test @Config(qualifiers = TV)
    fun recordingsInUseOnTelevision() = recordingsInUse("recordings-in-use-bigscreen")

    @Test @Config(qualifiers = PHONE)
    fun catchup() = shot("catchup") { g, nav -> tv.enktel.app.ui.screens.CatchupBrowseScreen(g, nav) }

    @Test @Config(qualifiers = TV)
    fun catchupOnTelevision() = shot("catchup-bigscreen") { g, nav -> tv.enktel.app.ui.screens.CatchupBrowseScreen(g, nav) }

    @Test @Config(qualifiers = PHONE)
    fun watchlist() = shot("watchlist") { g, nav -> tv.enktel.app.ui.watchlist.WatchlistScreen(g, nav) }

    @Test @Config(qualifiers = TV)
    fun watchlistOnTelevision() = shot("watchlist-bigscreen") { g, nav -> tv.enktel.app.ui.watchlist.WatchlistScreen(g, nav) }

    @Test @Config(qualifiers = PHONE)
    fun lists() = shot("lists") { g, nav -> tv.enktel.app.ui.lists.UserListsScreen(g, nav) }

    @Test @Config(qualifiers = TV)
    fun listsOnTelevision() = shot("lists-bigscreen") { g, nav -> tv.enktel.app.ui.lists.UserListsScreen(g, nav) }

    @Test @Config(qualifiers = PHONE)
    fun comingSoon() = shot("coming-soon") { g, nav -> tv.enktel.app.ui.screens.ComingSoonScreen(g, nav) }

    @Test @Config(qualifiers = TV)
    fun comingSoonOnTelevision() = shot("coming-soon-bigscreen") { g, nav -> tv.enktel.app.ui.screens.ComingSoonScreen(g, nav) }

    @Test @Config(qualifiers = PHONE)
    fun speedTest() = shot("speed-test") { g, nav -> tv.enktel.app.ui.screens.SpeedTestScreen(g, nav) }

    @Test @Config(qualifiers = TV)
    fun speedTestOnTelevision() = shot("speed-test-bigscreen") { g, nav -> tv.enktel.app.ui.screens.SpeedTestScreen(g, nav) }

    @Test @Config(qualifiers = PHONE)
    fun systemMonitor() = shot("system-monitor") { g, nav -> tv.enktel.app.ui.screens.SystemMonitorScreen(g, nav) }

    @Test @Config(qualifiers = TV)
    fun systemMonitorOnTelevision() = shot("system-monitor-bigscreen") { g, nav -> tv.enktel.app.ui.screens.SystemMonitorScreen(g, nav) }

    // ── EnkTel 2 ─────────────────────────────────────────────────────

    @Test @Config(qualifiers = PHONE)
    fun library() = shot("library") { g, nav -> tv.enktel.app.ui.library.LibraryScreen(g, nav) }

    @Test @Config(qualifiers = TV)
    fun libraryOnTelevision() = shot("library-bigscreen") { g, nav -> tv.enktel.app.ui.library.LibraryScreen(g, nav) }

    @Test @Config(qualifiers = PHONE)
    fun shellLive() = shot("shell-live") { g, nav ->
        tv.enktel.app.ui.mobile.MobileScaffold(nav = nav, currentRoute = "channels") { pad ->
            Box(Modifier.padding(pad)) { tv.enktel.app.ui.live.ChannelBrowserScreen(g, nav) }
        }
    }

    @Test @Config(qualifiers = PHONE)
    fun settingsList() = shot("settings-list") { g, nav -> tv.enktel.app.ui.screens.SettingsScreen(g, nav) }

    @Test @Config(qualifiers = "w411dp-h1600dp-xhdpi")
    fun settingsAccount() = shot("settings-account") { g, nav ->
        tv.enktel.app.ui.screens.SettingsScreen(g, nav, initialPage = "Account")
    }

    @Test @Config(qualifiers = "w411dp-h1600dp-xhdpi")
    fun settingsPlayback() = shot("settings-playback") { g, nav ->
        tv.enktel.app.ui.screens.SettingsScreen(g, nav, initialPage = "Playback")
    }

    @Test @Config(qualifiers = "w411dp-h1600dp-xhdpi")
    fun settingsAppearance() = shot("settings-appearance") { g, nav ->
        tv.enktel.app.ui.screens.SettingsScreen(g, nav, initialPage = "Appearance")
    }

    @Test @Config(qualifiers = "w411dp-h1600dp-xhdpi")
    fun settingsAdvanced() = shot("settings-advanced") { g, nav ->
        tv.enktel.app.ui.screens.SettingsScreen(g, nav, initialPage = "Advanced")
    }

    @Test @Config(qualifiers = PHONE)
    fun mediaHub() = shot("media-hub") { g, nav -> tv.enktel.app.ui.hub.MediaHubScreen(g, nav) }

}
