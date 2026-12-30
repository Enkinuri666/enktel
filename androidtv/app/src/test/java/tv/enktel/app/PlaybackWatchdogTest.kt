package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.player.PlaybackWatchdog
import tv.enktel.app.player.PlaybackWatchdog.Decision
import tv.enktel.app.player.PlaybackWatchdog.FailReason
import tv.enktel.app.player.PlaybackWatchdog.Rescue
import tv.enktel.app.player.PlaybackWatchdog.Sample
import tv.enktel.app.player.PlaybackWatchdog.Signal
import tv.enktel.app.player.PlaybackWatchdog.State
import tv.enktel.app.player.PlaybackWatchdog.Tier
import kotlin.random.Random

/**
 * Every signal the watchdog watches, and every rung of its ladder.
 *
 * The freezes this exists for take seconds to happen and only on cheap TV
 * hardware, so they are reproduced here as a scripted clock and scripted
 * counters rather than waited for on a stick.
 */
class PlaybackWatchdogTest {

    /** No jitter, so backoff values can be asserted exactly. */
    private fun dog() = PlaybackWatchdog(
        PlaybackWatchdog.Config(jitterFraction = 0.0),
        Random(0),
    ).also { it.beginStream("channel-1") }

    /** A healthy live stream at second [t], with every counter at [t] × rate. */
    private fun healthy(
        t: Long,
        live: Boolean = true,
        video: Long = t * 25,
        audio: Long = t * 50,
        dropped: Long = 0,
        position: Long = t * 1_000,
    ) = Sample(
        nowMs = t * 1_000,
        state = State.READY,
        playWhenReady = true,
        isPlaying = true,
        live = live,
        hasVideo = true,
        hasAudio = true,
        videoRendered = video,
        audioRendered = audio,
        droppedTotal = dropped,
        positionMs = position,
    )

    /** Feed seconds [from]..[to] through [make]; return the first non-None decision. */
    private fun run(d: PlaybackWatchdog, from: Long, to: Long, make: (Long) -> Sample): Pair<Long, Decision>? {
        for (t in from..to) {
            val out = d.onSample(make(t))
            if (out != Decision.None && out !is Decision.Degraded) return t to out
        }
        return null
    }

    // ---- the five signals ---------------------------------------------------

    @Test
    fun healthyPlaybackNeverTriggers() {
        val d = dog()
        assertNull(run(d, 0, 300) { healthy(it) })
    }

    @Test
    fun videoFreezeFiresAfterThreeSeconds() {
        val d = dog()
        // Plays for 10 s, then the picture stops at frame 250 while audio and
        // the clock carry on.
        val hit = run(d, 0, 30) { t -> if (t <= 10) healthy(t) else healthy(t, video = 250) }!!
        assertEquals(13L, hit.first)
        val r = hit.second as Decision.Recover
        assertEquals(Signal.VIDEO_FREEZE, r.signal)
        assertEquals(Tier.TIER_1, r.tier)
    }

    @Test
    fun videoCounterThatNeverMovedIsNotAFreeze() {
        // Tunneled playback: hardware releases frames without the counter.
        val d = dog()
        assertNull(run(d, 0, 60) { healthy(it, video = 0) })
    }

    @Test
    fun unreliableVideoCountersAreIgnored() {
        val d = dog()
        val hit = run(d, 0, 30) { t ->
            (if (t <= 10) healthy(t) else healthy(t, video = 250)).copy(videoReliable = false)
        }
        assertNull(hit)
    }

    @Test
    fun audioStallFiresAfterFourSecondsWhileVideoIsFine() {
        val d = dog()
        val hit = run(d, 0, 30) { t -> if (t <= 10) healthy(t) else healthy(t, audio = 500) }!!
        assertEquals(14L, hit.first)
        assertEquals(Signal.AUDIO_STALL, (hit.second as Decision.Recover).signal)
    }

    @Test
    fun mutedAudioIsNotAStall() {
        val d = dog()
        val hit = run(d, 0, 30) { t ->
            (if (t <= 10) healthy(t) else healthy(t, audio = 500)).copy(audioMuted = t > 10)
        }
        assertNull(hit)
    }

    @Test
    fun offloadedAudioIsNotWatched() {
        val d = dog()
        val hit = run(d, 0, 30) { t ->
            (if (t <= 10) healthy(t) else healthy(t, audio = 500)).copy(audioReliable = false)
        }
        assertNull(hit)
    }

    /** Waiting for video, with [buffered] ms in hand and the line quiet for [silent] ms. */
    private fun waiting(t: Long, buffered: Long = 0, silent: Long = 0) =
        healthy(t).copy(state = State.BUFFERING, isPlaying = false, bufferedMs = buffered, silentMs = silent)

    @Test
    fun aChannelThatIsRefillingIsLeftAlone() {
        // The "High" buffer waits for ten seconds of video after a stall, and a
        // channel arrives no faster than it is broadcast. A timeout of ten
        // seconds from the start of the wait restarted it just before it could
        // play, and the restart began another wait.
        val d = dog()
        val hit = run(d, 0, 29) { t -> if (t <= 10) healthy(t) else waiting(t, buffered = (t - 11) * 950) }
        assertNull(hit)
    }

    @Test
    fun aChannelThatStopsRefillingIsRestarted() {
        val d = dog()
        // Fills for four seconds, then nothing more arrives.
        val hit = run(d, 0, 60) { t ->
            if (t <= 10) healthy(t) else waiting(t, buffered = (minOf(t, 15L) - 11) * 1_000)
        }!!
        assertEquals(25L, hit.first)
        assertEquals(Signal.BUFFERING_TIMEOUT, (hit.second as Decision.Recover).signal)
    }

    @Test
    fun aChannelThatNeverFinishesRefillingIsRestartedInTheEnd() {
        val d = dog()
        val hit = run(d, 0, 90) { t -> if (t <= 10) healthy(t) else waiting(t, buffered = (t - 11) * 600) }!!
        assertEquals(41L, hit.first)
    }

    @Test
    fun aDeadLineIsNotWaitedForOnceThePictureHasRunOut() {
        // Nothing has arrived for fifteen seconds and the buffer has just run
        // dry: this one is dead, and ten more seconds would not change that.
        val d = dog()
        val hit = run(d, 0, 60) { t ->
            if (t <= 25) healthy(t).copy(silentMs = maxOf(0L, t - 10) * 1_000)
            else waiting(t, silent = (t - 10) * 1_000)
        }!!
        assertEquals(28L, hit.first)
        assertEquals(Signal.BUFFERING_TIMEOUT, (hit.second as Decision.Recover).signal)
    }

    @Test
    fun aQuietLineIsLeftAloneWhileThePictureStillPlays() {
        val d = dog()
        assertNull(run(d, 0, 60) { t -> healthy(t).copy(silentMs = t * 1_000) })
    }

    @Test
    fun livePositionStallFiresAfterFourSeconds() {
        val d = dog()
        val hit = run(d, 0, 30) { t -> if (t <= 10) healthy(t) else healthy(t, position = 10_000) }!!
        assertEquals(14L, hit.first)
        assertEquals(Signal.POSITION_STALL, (hit.second as Decision.Recover).signal)
    }

    @Test
    fun vodPositionStallIsNotWatched() {
        val d = dog()
        assertNull(run(d, 0, 30) { t -> if (t <= 10) healthy(t, live = false) else healthy(t, live = false, position = 10_000) })
    }

    @Test
    fun liveBufferingTimesOutAtTenSeconds() {
        val d = dog()
        val hit = run(d, 0, 60) { t ->
            if (t <= 5) healthy(t) else healthy(t).copy(state = State.BUFFERING, isPlaying = false)
        }!!
        assertEquals(16L, hit.first)
        assertEquals(Signal.BUFFERING_TIMEOUT, (hit.second as Decision.Recover).signal)
    }

    @Test
    fun vodBufferingWaitsLonger() {
        val d = dog()
        val hit = run(d, 0, 120) { t ->
            if (t <= 5) healthy(t, live = false) else healthy(t, live = false).copy(state = State.BUFFERING, isPlaying = false)
        }!!
        assertEquals(46L, hit.first)
    }

    @Test
    fun droppedFrameStormIsReportedThenRescued() {
        val d = dog()
        val decisions = mutableListOf<Decision>()
        // 30 dropped frames a second: 90 per 3 s window, over the 60 limit.
        for (t in 0L..12L) decisions += d.onSample(healthy(t, dropped = t * 30))
        assertTrue(decisions.any { it is Decision.Degraded && it.signal == Signal.DROP_STORM })
        val rescue = decisions.filterIsInstance<Decision.Recover>().first()
        assertEquals(Tier.TIER_3, rescue.tier)
        assertEquals(Rescue.SKIP_VIDEO_DECODER, rescue.rescue)
    }

    @Test
    fun aFewDroppedFramesAreNotAStorm() {
        val d = dog()
        val decisions = (0L..30L).map { d.onSample(healthy(it, dropped = it * 5)) }
        assertTrue(decisions.all { it == Decision.None })
    }

    @Test
    fun pausedPlayerIsNeverJudged() {
        val d = dog()
        val hit = run(d, 0, 60) { t ->
            if (t <= 5) healthy(t) else healthy(t, video = 125, audio = 250, position = 5_000)
                .copy(playWhenReady = false, isPlaying = false)
        }
        assertNull(hit)
    }

    // ---- the ladder ---------------------------------------------------------

    /** A stream that freezes [freezeAt] seconds after each (re)start at [start]. */
    private fun freezeAfter(d: PlaybackWatchdog, start: Long, freezeAt: Long = 5): Pair<Long, Decision> {
        val frozen = (start + freezeAt) * 25
        return run(d, start, start + 120) { t ->
            if (t <= start + freezeAt) healthy(t) else healthy(t, video = frozen)
        }!!
    }

    @Test
    fun escalatesTierOneThenTwoThenThree() {
        val d = dog()
        val (t1, first) = freezeAfter(d, 0)
        assertEquals(Tier.TIER_1, (first as Decision.Recover).tier)
        d.onRecoveryApplied(t1 * 1_000)

        val (t2, second) = freezeAfter(d, t1 + 1)
        val r2 = second as Decision.Recover
        assertEquals(Tier.TIER_2, r2.tier)
        assertEquals(1, r2.attempt)
        assertEquals(1_000L, r2.delayMs)
        d.onRecoveryApplied(t2 * 1_000 + r2.delayMs)

        val (_, third) = freezeAfter(d, t2 + 2)
        val r3 = third as Decision.Recover
        assertEquals(Tier.TIER_3, r3.tier)
        assertEquals(Rescue.SKIP_VIDEO_DECODER, r3.rescue)
    }

    @Test
    fun rescueMatchesTheSignal() {
        fun rescueFor(make: (Long, Long) -> Sample): Rescue? {
            val d = dog()
            var start = 0L
            repeat(3) {
                val hit = run(d, start, start + 120) { t -> make(t, start) }!!
                val r = hit.second as Decision.Recover
                if (r.tier == Tier.TIER_3) return r.rescue
                d.onRecoveryApplied(hit.first * 1_000 + r.delayMs)
                start = hit.first + 1 + r.delayMs / 1_000
            }
            return null
        }
        assertEquals(Rescue.SOFTWARE_AUDIO, rescueFor { t, s -> if (t <= s + 5) healthy(t) else healthy(t, audio = (s + 5) * 50) })
        assertEquals(Rescue.ALTERNATE_SOURCE, rescueFor { t, s -> if (t <= s + 5) healthy(t) else healthy(t, position = (s + 5) * 1_000) })
    }

    @Test
    fun tierTwoBacksOffAndGivesUp() {
        val d = dog()
        var start = 0L
        val delays = mutableListOf<Long>()
        var fail: Decision.Fail? = null
        for (i in 0 until 20) {
            val (t, decision) = freezeAfter(d, start)
            if (decision is Decision.Fail) { fail = decision; break }
            val r = decision as Decision.Recover
            if (r.tier == Tier.TIER_2) delays += r.delayMs
            d.onRecoveryApplied(t * 1_000 + r.delayMs)
            start = t + 1 + r.delayMs / 1_000
        }
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 8_000L), delays)
        assertEquals(FailReason.RETRIES_EXHAUSTED, fail!!.reason)
    }

    @Test
    fun jitterStaysWithinTwentyPercent() {
        val d = PlaybackWatchdog(random = Random(42))
        repeat(200) {
            val ms = d.backoffMs(3)
            assertTrue("$ms", ms in 3_200L..4_800L)
        }
    }

    @Test
    fun thirtySecondsOfCleanPlaybackResetsTheLadder() {
        val d = dog()
        val (t1, first) = freezeAfter(d, 0)
        assertEquals(Tier.TIER_1, (first as Decision.Recover).tier)
        d.onRecoveryApplied(t1 * 1_000)
        // Plays cleanly for 40 s, then freezes again: back to tier 1.
        val (_, again) = freezeAfter(d, t1 + 1, freezeAt = 40)
        assertEquals(Tier.TIER_1, (again as Decision.Recover).tier)
    }

    @Test
    fun aNewChannelStartsAtTheBottom() {
        val d = dog()
        val (t1, _) = freezeAfter(d, 0)
        d.onRecoveryApplied(t1 * 1_000)
        d.beginStream("channel-2")
        val (_, next) = freezeAfter(d, t1 + 1)
        assertEquals(Tier.TIER_1, (next as Decision.Recover).tier)
    }

    @Test
    fun theSameChannelRestartingKeepsItsHistory() {
        val d = dog()
        val (t1, _) = freezeAfter(d, 0)
        d.onRecoveryApplied(t1 * 1_000)
        d.beginStream("channel-1")
        val (_, next) = freezeAfter(d, t1 + 1)
        assertEquals(Tier.TIER_2, (next as Decision.Recover).tier)
    }

    @Test
    fun behindLiveWindowIsASilentResyncAndCostsNothing() {
        val d = dog()
        repeat(10) {
            val r = d.onBehindLiveWindow() as Decision.Recover
            assertEquals(Tier.RESYNC, r.tier)
        }
        val (_, first) = freezeAfter(d, 0)
        assertEquals(Tier.TIER_1, (first as Decision.Recover).tier)
    }

    // ---- fail fast ----------------------------------------------------------

    @Test
    fun authAndLineInUseAreTerminalWithZeroRetries() {
        assertEquals(FailReason.AUTH_REJECTED, PlaybackWatchdog.terminalFor(401, hasPlayed = true))
        assertEquals(FailReason.AUTH_REJECTED, PlaybackWatchdog.terminalFor(403, hasPlayed = true))
        assertEquals(FailReason.LINE_IN_USE, PlaybackWatchdog.terminalFor(458, hasPlayed = false))
        assertEquals(FailReason.LINE_IN_USE, PlaybackWatchdog.terminalFor(458, hasPlayed = true))
    }

    @Test
    fun notFoundIsTerminalOnlyBeforeAnythingPlayed() {
        assertEquals(FailReason.NOT_FOUND, PlaybackWatchdog.terminalFor(404, hasPlayed = false))
        // A live segment that rolled off the window. See LiveRecovery.
        assertNull(PlaybackWatchdog.terminalFor(404, hasPlayed = true))
    }

    @Test
    fun ordinaryServerErrorsAreNotTerminal() {
        for (code in listOf(500, 502, 503, 504, 512, 513)) {
            assertNull(PlaybackWatchdog.terminalFor(code, hasPlayed = false))
        }
    }

    @Test
    fun aFailedStreamStopsWatching() {
        val d = dog()
        val fail = d.onTerminalError(FailReason.LINE_IN_USE, 458) as Decision.Fail
        assertEquals(458, fail.httpCode)
        assertEquals(PlaybackWatchdog.Phase.FAILED, d.snapshot.phase)
        assertNull(run(d, 0, 60) { healthy(it, video = 0, position = 0) })
    }

    // ---- a channel that reconnects by itself --------------------------------

    @Test
    fun aChannelThatIsOpeningItsNextConnectionIsNotRestarted() {
        val d = dog()
        assertNull(run(d, 0, 10) { healthy(it) })
        // Forty seconds without a panel. A restart from here would hang up on
        // the connection being opened, and lose the place in the stream.
        assertNull(run(d, 11, 50) { waiting(it, silent = it * 1_000).copy(reconnecting = true) })
        // Once it is connected and still nothing comes, the clock starts then.
        val (t, _) = run(d, 51, 100) { waiting(it) }!!
        assertEquals(61, t)
    }

    @Test
    fun aChannelThatWasPlayingGetsAFreshLadder() {
        val d = dog()
        d.onTerminalError(FailReason.RETRIES_EXHAUSTED)
        assertNull(run(d, 0, 60) { waiting(it) })
        d.startOver()
        val (_, decision) = run(d, 61, 120) { waiting(it) }!!
        assertEquals(Tier.TIER_1, (decision as Decision.Recover).tier)
    }
}
