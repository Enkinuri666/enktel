package tv.enktel.app.player

/**
 * Switches for the parts of playback that are known to misbehave on some
 * devices, so they can be turned off without shipping a build.
 *
 * Everything here defaults to the behaviour the app had before these existed,
 * or to off for anything new. Each is read once, when an engine is built —
 * the same rule as the rest of the engine's settings, because ExoPlayer takes
 * them in its builder.
 *
 * ### Media3's own flag registry
 *
 * Media3 1.12 adds `androidx.media3.common.Flags`: a process-wide registry of
 * experimental behaviours with `Flags.enableFlag` / `Flags.disableFlag` and a
 * canary mode that turns on everything Google is trialling. It is the right
 * kill switch for Media3's *own* experiments, and it is not in 1.11.2 — the
 * class first ships in 1.12.0-alpha01, so it cannot be wired here yet.
 *
 * When the catalogue moves to 1.12, [media3Overrides] is where the wiring goes:
 * apply each entry with `Flags.enableFlag` / `Flags.disableFlag` (and
 * `Flags.setCanaryModeEnabled` for [canary]) once, in `EnktelApp.onCreate`,
 * before the first player is built — the registry is read at construction.
 * Until then the field is carried but has no effect, so a debug build can
 * already record which flags a tester asked for.
 *
 * ### Upgrading to 1.12.0-rc02, for whoever does it
 *
 * Worth having for this app, from the 1.12 release notes:
 *  - DTS-HD passthrough: the `AudioTrack` is initialised again when its buffer
 *    is smaller than the first access unit (#3487) — the Fire TV Cube + AVR
 *    report.
 *  - Audio offload: `getCurrentPosition()` no longer freezes (#3546), and
 *    consecutive offloaded tracks no longer jump by the 10 s timestamp poll
 *    (also in 1.11.2, which this build already has).
 *  - Asynchronous `MediaCodec` errors wake the playback loop at once instead
 *    of on the next tick.
 *  - `Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS`, which trims CPU
 *    wake-ups for metadata — relevant to ID3-heavy live TS.
 *  - API 37: codec provenance via `AudioTrack.Builder.setCodecProvenance`.
 *  - `FrameExtractor` moves to `media3-inspector-frame`; this app does not use
 *    it.
 *
 * The FFmpeg decoder AAR has to be rebuilt for whatever version is chosen —
 * build-apk.yml refuses a mismatch — by dispatching
 * build-ffmpeg-extension.yml with that tag.
 */
data class PlaybackFeatureFlags(
    /**
     * `ExoPlayer.Builder.experimentalSetDynamicSchedulingEnabled`: the playback
     * loop sleeps until a renderer actually has work instead of waking on a
     * fixed tick. Saves CPU and heat on a stick; experimental in Media3, so
     * off until it has been A/B'd on real hardware.
     */
    val dynamicScheduling: Boolean = false,
    /**
     * Audio offload to the DSP. Off by default and never on a live stream:
     * offloaded playback buffers seconds of audio in hardware, and on Fire OS
     * that has been seen to drift against the live pacer's speed changes.
     */
    val audioOffload: Boolean = false,
    /**
     * `DefaultTrackSelector.Parameters.setAllowInvalidateSelectionsOnRendererCapabilitiesChange`.
     *
     * When true, Media3 re-runs track selection whenever the HDMI sink's
     * capabilities change. Some TVs re-advertise "stereo PCM only" for a
     * moment during a refresh-rate switch, and a player that believes them
     * drops a 5.1 track to stereo for the rest of the programme. Media3's
     * default is false, which keeps surround through the switch, and so is
     * this; the toggle exists for the opposite case, an AVR switched on after
     * playback started whose passthrough should then be picked up.
     */
    val reselectOnSinkChange: Boolean = false,
    /** The stall watchdog. On by default; the toggle is a kill switch. */
    val watchdog: Boolean = true,
    /**
     * Start a live MPEG-TS stream (raw or inside HLS) from a non-IDR frame
     * instead of waiting for the next keyframe. On by default: a channel
     * change shows picture a GOP sooner. The toggle is for a panel whose
     * encoder makes that start visibly macroblocked for a second.
     */
    val nonIdrOnLive: Boolean = true,
    /**
     * Live only: play through Android's built-in `HttpEngine` (Cronet, with
     * HTTP/2 and HTTP/3 over QUIC) instead of OkHttp, on API 34+ devices with
     * the S extension at 7 or higher. Experimental, off by default: it gives
     * up OkHttp's session cancellation, failover, DNS-over-HTTPS and telemetry.
     */
    val httpEngineForLive: Boolean = false,
    /** Media3 1.12 flag overrides; see the class note. Unused on 1.11.x. */
    val media3Overrides: Map<Int, Boolean> = emptyMap(),
    /** Media3 1.12 canary mode; see the class note. Unused on 1.11.x. */
    val canary: Boolean = false,
) {
    /** Offload, if asked for, only where it is safe. */
    fun offloadFor(live: Boolean): Boolean = audioOffload && !live
}
