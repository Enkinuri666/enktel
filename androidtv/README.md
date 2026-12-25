# EnkTel IPTV — Android TV / Fire TV app

Fully branded EnkTel OTT player for Android TV and Amazon Fire TV.

## Features
- **Xtream Codes** (player_api) and **M3U playlist** sources, multi-profile
- **Live TV** player: DPAD/channel-key zapping, number entry, channel side panel with
  now-playing per channel, info bar with now/next + progress, quality badge,
  audio/subtitle track selection, aspect-ratio cycling, real-time stream stats overlay
  (resolution, fps, codecs, bitrate, network estimate, buffer health, dropped frames, decoder)
- **TV Guide**: full-day grid EPG with day navigation, program details, watch live,
  play-from-start (catch-up) and schedule recording straight from the grid
- **EPG**: streaming XMLTV parser (handles gzip + multi-hundred-MB guides), auto-discovers
  `url-tvg` from M3U, Xtream `xmltv.php`
- **Catch-up TV**: Xtream timeshift archive browser per channel
- **DVR**: instant record + scheduled recordings (foreground service + WorkManager),
  local playback of finished recordings
- **VOD**: movies & series with categories, posters, plot/cast/rating details,
  seasons/episodes, resume playback (continue-watching rail), favorites
- **Search** across channels, movies and series
- **Player**: Media3/ExoPlayer with HLS·DASH·SmoothStreaming·RTSP·TS, OkHttp networking,
  tunable buffer profiles (fast zap ↔ max stability), bounded auto-retry on stream errors,
  playback speed, subtitles

## Playback engine
- **Freeze watchdog** (`player/PlaybackWatchdog.kt`): once a second while playing, it checks for
  a frozen picture (3 s), stalled audio (4 s), a stuck live clock (4 s), buffering that never ends
  (10 s live, 40 s VOD) and dropped-frame storms (>60 in 3 s). It recovers in three tiers: a
  re-seek, then a clean restart (1/2/4/8/8 s backoff), then a new decoder, software audio or
  another stream address. 30 s of clean playback resets it.
- **Fails fast** on HTTP 401/403/458, a 404 before anything played, certificate errors and the end
  of the failover chain: no retries, so a one-connection line is never hammered.
- **Clean zaps**: every playback request is tagged with its session (`PlaybackCalls`), and a
  channel change cancels the old session's calls before the new source is prepared.
- **Live vs VOD** (`PlaybackPipeline`): live has no disk cache and short timeouts; VOD uses the
  shared `SimpleCache` and multi-connection range reads. HLS segments get the same MPEG-TS flags as
  raw TS (`HlsAwareMediaSourceFactory`).
- **Settings → Playback → Playback engine / Experimental**: watchdog, keep surround through HDMI
  changes, VOD scrubbing, audio offload (films only), dynamic scheduling, HTTP/3 for live.
  **Settings → Network → DNS-over-HTTPS**: off, Cloudflare or Quad9, with a fallback to normal DNS.
- **Films over one connection** stream as a single request. With more connections allowed they are
  fetched in ranges in parallel. Either way the panel's redirect is followed once and reused
  (`ResolvedUrls`), and a stream the server drops is resumed where it stopped. The film stats panel
  shows the film's average bitrate and how it is being fetched.
- **FFmpeg audio** (`app/libs/media3-decoder-ffmpeg-<media3>.aar`) is LGPL only: AC-3, E-AC-3, DTS,
  TrueHD/MLP, MP3, LATM AAC, FLAC and ALAC, from FFmpeg n6.0.1 pinned by commit, shipped as separate
  shared libraries. Built by `.github/workflows/build-ffmpeg-extension.yml`, which refuses GPL/nonfree
  code and checks 16 KB page alignment. Bumping Media3 means re-running that workflow for the new version.
- **Background audio** keeps playing with the app in the background through
  `BackgroundPlaybackService` (a Media3 `MediaSessionService`), only while that setting is on.

## Build
```bash
cd androidtv
gradle assembleDebug   # or open in Android Studio
```
APK output: `app/build/outputs/apk/debug/app-debug.apk`

Requires Android SDK 36. `minSdk 23` covers Fire TV Stick (3rd gen / 4K and newer) and Android TV 6+.
Leanback launcher + banner included; touchscreen not required (Fire TV compliant).

## Sideload on Fire TV
```bash
adb connect <firetv-ip>
adb install app-debug.apk
```

## The default line

A fresh install opens on the onboarding form. `tv.enktel.app.data.repo.DefaultLine`
prefills the panel address so that form is two fields rather than three, and a
build given credentials signs in during startup and lands straight on the
channel list.

```
./gradlew :app:assembleTvDebug -PenkDefaultUser=... -PenkDefaultPass=...
./gradlew :app:assembleMobileDebug -PenkDefaultUser=... -PenkDefaultPass=...
```

`ENK_DEFAULT_USER` / `ENK_DEFAULT_PASS` in the environment work too, and
`-PenkDefaultServer` points at a different panel.

**Only the server has a default.** An APK is a zip file: anything compiled into
it is readable by anyone who downloads it. A credential baked into a public
build is a published credential, and an Xtream line capped at a few
simultaneous connections does not merely leak — it stops working for its owner.
Builds made with the properties above are for whoever owns the line, not for
distribution.

Seeding runs once, before the start destination is chosen, and re-reads the
database rather than waiting on the profiles flow: the start destination is
read once by the NavHost, so a profile that arrives a frame later would leave
the viewer on the onboarding form with an account already configured. A login
that fails falls through to onboarding rather than to an empty home screen.
