plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    // On the classpath, but not applied unless the generation workflow asks.
    //
    // `apply false` still resolves the artifact, so an ordinary build proves
    // the version is real without the plugin ever running. That matters
    // because applying it adds build types and expects a producer module, and
    // none of that should exist while simply building an APK. It is applied,
    // and its producer wired up, in the block at the bottom of this file.
    alias(libs.plugins.baselineprofile) apply false
}

android {
    namespace = "tv.enktel.app"
    // core-ktx 1.19 and lifecycle 2.11 both refuse to be consumed below API
    // 37, so the compile target moves with them. This only widens the set of
    // APIs available at compile time — what the app opts into at runtime is
    // targetSdk, which is deliberately a step behind.
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        applicationId = "tv.enktel.app"
        minSdk = 23
        targetSdk = 36
        versionCode = 251
        versionName = "1.113.2"
        vectorDrawables { useSupportLibrary = true }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // These must be the host *this* Next.js app deploys to, which is
        // enktel.tv. watch.enktel.tv is a different property — the browser
        // player — and this repo's own copy says as much ("apps at enktel.tv,
        // or the new browser player at watch.enktel.tv"). Pointing the app
        // there gave 404 HTML to an M3U parser and to an XMLTV parser, and is
        // why the trial button could never have worked: /api/trial is in this
        // repo, and this repo is not what answers on watch.enktel.tv.
        //

        // The line a fresh install starts on. See
        // tv.enktel.app.data.repo.DefaultLine for why only the server has a
        // default: an APK is a zip, so a credential compiled into a public
        // build is a published credential, and an Xtream line capped at a few
        // connections does not survive being shared. A private build can bake
        // them in with -PenkDefaultUser / -PenkDefaultPass (or
        // ENK_DEFAULT_USER / ENK_DEFAULT_PASS); neither touches a committed
        // file.
        // This has to be the host the reseller actually issues lines on. It
        // was line.enktel.online once, which is a different machine: a
        // subscriber typing correct credentials into the prefilled form was
        // pointing them at a host that does not hold their line, and got the
        // origin's HTTP 512 rather than a login failure. So the value below is
        // checked against the panel rather than taken on trust — a
        // `player_api.php` login on this host has to answer `auth: 1` for the
        // current line before it ships.
        //
        // x-api.cc is the reseller's stated Xtream default, and the watch
        // apps in enkinuri666/enki already preset it, so the two agree.
        //
        // It is NOT verified from here, and that is worth writing down rather
        // than implying otherwise: from this build environment x-api.cc
        // answers "Hello world" at the root and 404 at /player_api.php, while
        // api.elg-26.com — which authenticated this same line yesterday — now
        // answers 513, and both enktel.online backups answer 512. Four hosts
        // failing at once from one datacenter IP looks more like that IP being
        // filtered than like four outages, which is a thing panels do; a
        // subscriber's residential connection is the test that settles it.
        val defaultServer = (project.findProperty("enkDefaultServer") as? String)
            ?: System.getenv("ENK_DEFAULT_SERVER")
            ?: "https://x-api.cc"
        val defaultUser = (project.findProperty("enkDefaultUser") as? String)
            ?: System.getenv("ENK_DEFAULT_USER")
            ?: ""
        val defaultPass = (project.findProperty("enkDefaultPass") as? String)
            ?: System.getenv("ENK_DEFAULT_PASS")
            ?: ""
        buildConfigField("String", "DEFAULT_SERVER", "\"$defaultServer\"")
        buildConfigField("String", "DEFAULT_USERNAME", "\"$defaultUser\"")
        buildConfigField("String", "DEFAULT_PASSWORD", "\"$defaultPass\"")

        // Short commit hash the APK was built from. Written to BuildConfig so
        // the About screen can tell a user which build they are running —
        // useful when a bug report says "1.85.0 is broken" and the fix was
        // yesterday's commit that has not been released.
        //
        // Read from GIT_COMMIT first (what CI sets), then from `git` on the
        // host, then an explicit "unknown" if neither works — a missing SHA
        // must not fail the build.
        val gitSha = (System.getenv("GIT_COMMIT")?.take(7))
            ?: runCatching {
                val proc = ProcessBuilder("git", "rev-parse", "--short", "HEAD")
                    .directory(rootDir).redirectErrorStream(true).start()
                if (proc.waitFor() == 0) proc.inputStream.bufferedReader().readText().trim() else null
            }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: "unknown"
        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")

        // The free-to-air fallback used to be configured here — three build
        // properties, three BuildConfig fields and the gradle plumbing to read
        // them. Nothing has consumed any of it since the sign-in screen
        // replaced the seeded playlist: a fresh install asks for the line the
        // subscriber just bought rather than opening on somebody else's
        // channels. Removed rather than left because an unread build flag is
        // a configuration surface that still has to be understood by whoever
        // reads this file next. The playlists it named are still published and
        // still valid; `git log` has the block if one is ever wanted again.
    }

    // Room writes the resolved schema for every version under
    // app/schemas. Those files are committed, so an entity change that has no
    // matching Migration shows up as an unreviewed schema diff instead of
    // silently tripping fallbackToDestructiveMigration() on a user's device
    // and taking their profiles, favourites and watch progress with it.
    ksp { arg("room.schemaLocation", "$projectDir/schemas") }

    // Two product flavors so users can install the mobile and TV builds side-by-side.
    // Shared code lives in src/main; each flavor supplies its own manifest + branding.
    testOptions {
        unitTests.all {
            // ScreenshotCapture writes PNGs instead of asserting, and costs
            // real time doing it. It is a tool, not a check, so the ordinary
            // task skips it and `-Penktel.shots=1` opts in.
            // A failing test's own message in the CI log, not only its class
            // and line: the log is often the only thing that can be read.
            it.testLogging {
                events("failed")
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                showStackTraces = false
            }
            if (project.findProperty("enktel.shots") != "1") {
                it.exclude("**/ScreenshotCaptureTest*")
                it.exclude("**/SportsHubScreenshotTest*")
            }
            project.findProperty("enktel.shots.settle")?.let { steps ->
                it.systemProperty("enktel.shots.settle", steps.toString())
            }
            it.systemProperty(
                "enktel.shots.dir",
                project.findProperty("enktel.shots.dir")?.toString()
                    ?: layout.buildDirectory.dir("shots").get().asFile.absolutePath,
            )
        }
        unitTests {
            // Robolectric builds an Android environment out of the merged
            // manifest and resources; without this it starts with neither and
            // every test that touches a framework class fails at construction.
            isIncludeAndroidResources = true
        }
    }

    flavorDimensions += "form"
    productFlavors {
        create("tv") {
            dimension = "form"
            // No applicationIdSuffix: TV keeps the original package for OTA continuity.
            resValue("string", "app_name_flavor", "EnkTel IPTV")
        }
        create("mobile") {
            dimension = "form"
            applicationIdSuffix = ".mobile"
            versionNameSuffix = "-mobile"
            resValue("string", "app_name_flavor", "EnkTel IPTV Mobile")
        }
    }

    // Release signing comes from the environment so no credentials live in the repo:
    //   ENKTEL_KEYSTORE (path), ENKTEL_KEYSTORE_PASS, ENKTEL_KEY_PASS, optional ENKTEL_KEY_ALIAS (default "enktel")
    // Release builds FAIL FAST if these are not set, rather than silently producing an
    // unsigned/non-store-ready APK. Debug/other build types are unaffected.
    val envKeystore = System.getenv("ENKTEL_KEYSTORE")
    val envKeystorePass = System.getenv("ENKTEL_KEYSTORE_PASS")
    val envKeyPass = System.getenv("ENKTEL_KEY_PASS")
    val envKeyAlias = System.getenv("ENKTEL_KEY_ALIAS") ?: "enktel"
    val canSignRelease = !envKeystore.isNullOrBlank() &&
        !envKeystorePass.isNullOrBlank() &&
        !envKeyPass.isNullOrBlank()

    if (canSignRelease) {
        signingConfigs {
            create("release") {
                storeFile = file(envKeystore!!)
                storePassword = envKeystorePass
                keyAlias = envKeyAlias
                keyPassword = envKeyPass
                // minSdk 23 (Android 6.0) can only verify APK Signature Scheme v1
                // (JAR signing) — v2 verification requires API 24+. v1 MUST stay
                // enabled or the APK is uninstallable on Marshmallow.
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // The FFmpeg decoder AAR carries all four ABIs, and x86/x86_64 are
            // 3.2 MB of the 6.2 MB it adds. No Fire TV, Android TV or phone
            // ships an x86 CPU — those slices exist for emulators, which run
            // debug builds. Dropping them from release halves the cost of the
            // decoder for every real device.
            ndk {
                abiFilters += listOf("armeabi-v7a", "arm64-v8a")
            }
            signingConfig = if (canSignRelease) {
                signingConfigs.getByName("release")
            } else if (gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = false) }) {
                throw GradleException(
                    "Release build requires ENKTEL_KEYSTORE, ENKTEL_KEYSTORE_PASS and ENKTEL_KEY_PASS " +
                        "environment variables to be set (see GitHub Secrets). Refusing to produce an " +
                        "unsigned release artifact."
                )
            } else {
                signingConfig
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // kotlinOptions is deprecated in the Kotlin 2.2 Gradle plugin; the
    // compilerOptions DSL is the replacement and takes a typed JvmTarget.
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    buildFeatures {
        compose = true
        buildConfig = true // used to switch TV vs mobile navigation shells at runtime
        // AGP 9 turns resValue off by default. Both flavors declare
        // app_name_flavor through it, so it has to be opted back in.
        resValues = true
    }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }

    lint {
        // The EnkTel mark is a full-bleed emblem by design — it is meant to be
        // read as a badge, not as a glyph floating on a plate. On API 26+ the
        // adaptive icon in src/tv/res does the right thing (brand background,
        // art inset into the safe zone); the legacy PNGs this fires on are the
        // pre-26 fallback, where a full-bleed icon is the convention anyway.
        disable += "IconLauncherShape"

        // NullSafeMutableLiveData used to be disabled here: lifecycle 2.10's
        // lint checks were compiled against a newer Kotlin analysis API than
        // AGP's bundled lint, and the detector took the whole run down with
        // an IncompatibleClassChangeError. AGP 9.3 and lifecycle 2.11 agree,
        // and lint passes with the check enabled, so the suppression is gone.
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material.icons)
    implementation(libs.tv.material)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.navigation.compose)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.exoplayer.smoothstreaming)
    implementation(libs.media3.exoplayer.rtsp)
    implementation(libs.media3.ui)
    // System media integration: transport controls on the Fire TV overlay and
    // the lock screen, "what's playing" for Alexa and Assistant, and hardware
    // media keys. The app published none of this — see PlaybackSession.
    implementation(libs.media3.session)
    implementation(libs.media3.ui.compose)
    implementation(libs.media3.datasource.okhttp)
    // SimpleCache (VodCache) needs both; named rather than relied on transitively.
    implementation(libs.media3.datasource)
    implementation(libs.media3.database)
    // No media3-datasource-rtmp, deliberately.
    //
    // Its librtmp-jni.so ships from Google's AAR with 4 KB ELF segment
    // alignment (p_align 0x1000). Android 15+ devices with 16 KB memory pages
    // refuse to load such a library, and because it is a prebuilt binary in a
    // published artifact there is no local fix — the alignment is baked in.
    // It was the only 64-bit library in the APK that was not 16 KB-clean, so
    // dropping it makes the arm64 build load correctly on 16 KB hardware.
    //
    // The cost is rtmp:// playback, which this deployment does not use. If it
    // is ever needed again, take the dependency back and check
    // `readelf -lW lib/arm64-v8a/librtmp-jni.so` for a 0x4000 LOAD alignment
    // first. PlayerEngine names the scheme in its error path so a stray
    // rtmp:// URL says what is wrong rather than failing as a generic
    // container error.
    // Software AC-3 / E-AC-3 / DTS / TrueHD audio, for the Fire TV hardware
    // that decodes none of them and plays those streams silently. Built by
    // build-ffmpeg-extension.yml from androidx/media 1.11.2 — Google ships
    // this decoder as source, not to Maven (#121), so it is a checked-in
    // binary rather than a coordinate. Its version must track the media3
    // version above; a mismatch fails at runtime, not at build time.
    //
    // LGPL only. Licence path, for anyone wondering whether a prebuilt
    // GPL-3.0 bundle (nextlib-media3ext and the like) would be simpler: this
    // app is closed source, so it cannot take GPL code. The decoder is built
    // from Google's own decoder_ffmpeg sources against an FFmpeg configured
    // --disable-everything plus a decoder whitelist, with no --enable-gpl and
    // no --enable-nonfree. build-ffmpeg-extension.yml checks both, and
    // FfmpegLicenceTest checks the whitelist.
    implementation(files("libs/media3-decoder-ffmpeg-1.11.2.aar"))
    // LibVLC — automatic fallback engine. Media3 stays primary for everything;
    // VlcFallback takes over only when ExoPlayer has exhausted its own recovery
    // on a stream (malformed PAT/PMT on raw root-path MPEG-TS, DVB/Teletext
    // bitmap subtitles it will not render). 3.7.x native libraries are 16 KB
    // page aligned, so this does not regress the arm64 16 KB work above.
    implementation(libs.libvlc.all)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.datastore.preferences)
    implementation(libs.okhttp)
    implementation(libs.okhttp.dnsoverhttps)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    // Coil 3 ships no network fetcher by default — without this every
    // remote poster and channel logo silently resolves to nothing.
    implementation(libs.coil.network.okhttp)
    implementation(libs.palette.ktx)
    implementation(libs.work.runtime.ktx)
    // Storage Access Framework helpers — used by the download manager so
    // the user can pick a target folder (USB, external SD, NAS via
    // DocumentsUI) and have it treated as a plain folder for writes.
    implementation(libs.documentfile)

    // Sign-in by phone. The TV draws a QR code; the phone flavour reads one
    // with its camera. zxing does both and needs no Play Services, which Fire
    // TV does not have.
    implementation(libs.zxing.core)
    // Camera frames for the scanner. Mobile only — the TV flavour has no
    // camera and never asks for one.
    "mobileImplementation"(libs.camera.core)
    "mobileImplementation"(libs.camera.camera2)
    "mobileImplementation"(libs.camera.lifecycle)
    "mobileImplementation"(libs.camera.view)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    // Renders real Compose screens to a bitmap under Robolectric's native
    // graphics mode, which is the only way to photograph this UI without a
    // device — see ScreenshotCapture.
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.androidx.test.ext.junit)
    debugImplementation(libs.compose.ui.test.manifest)

    // Live playback against a local, Xtream-shaped panel, on an emulator. See
    // .github/workflows/live-playback.yml; the APK build never runs these.
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

// Room's KSP tasks must not run at the same time as each other.
//
// The schemaLocation set above is one directory shared by every variant, and
// each product flavour has its own KSP task. Build tv and mobile in a single
// Gradle invocation — which both the lint step and the APK step do — and the
// two tasks read and write the same `<version>.json` concurrently. The failure
// surfaces as a corrupt schema rather than as anything resembling a race:
//
//   e: [ksp] JsonDecodingException: Unexpected JSON token at offset 41586:
//   Expected colon ':', but had 'EOF' instead at path: $.database.entities[16]
//
// which is one task parsing a file the other is half way through writing.
//
// `all` rather than a snapshot of `tasks.names` inside `afterEvaluate`. The
// first attempt at this did the latter and silently did nothing: KSP registers
// its tasks from AGP's variant callbacks, which run after `afterEvaluate`, so
// the filter matched an empty set and no ordering was applied. The build that
// followed went green anyway — the race is intermittent, and one green build
// is not evidence. `all` fires for tasks registered later too, which is the
// property this needs.
//
// mustRunAfter only orders tasks that are already scheduled — it never causes
// one to run — so this costs nothing when a build touches a single variant.
run {
    val ordered = mutableListOf<Task>()
    tasks.matching { it.name.startsWith("ksp") && it.name.endsWith("Kotlin") }.all {
        ordered.forEach { earlier -> this.mustRunAfter(earlier) }
        ordered += this
    }
}

// Baseline profile generation, off unless explicitly requested.
//
// Everything here is inert in a normal build: the plugin is on the classpath
// but unapplied, :baselineprofile is not in settings.gradle.kts, and this block
// does not run. It is switched on only by .github/workflows/baseline-profile.yml.
//
// `add("baselineProfile", …)` rather than the generated `baselineProfile(…)`
// accessor: that accessor only exists when the plugin is applied in the plugins
// block, and applying it there is exactly what this avoids.
if (System.getenv("ENKTEL_BASELINE_PROFILE") == "true") {
    apply(plugin = "androidx.baselineprofile")
    dependencies { add("baselineProfile", project(":baselineprofile")) }
}
