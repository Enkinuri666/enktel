package tv.enktel.app.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import kotlinx.coroutines.flow.StateFlow
import tv.enktel.app.player.PlaybackDiagnostics
import tv.enktel.app.player.PlaybackWatchdog
import tv.enktel.app.player.StallLog
import tv.enktel.app.player.StatsFormat
import tv.enktel.app.ui.theme.EnktelBlue
import tv.enktel.app.ui.theme.EnktelLive
import tv.enktel.app.ui.theme.EnktelOk
import tv.enktel.app.ui.theme.EnktelTextDim

/**
 * The frame every stream stats overlay sits in: the live player's dark
 * rounded card with its blue heading, so films, series and channels read as
 * the same tool.
 */
@Composable
fun StatsPanel(
    modifier: Modifier = Modifier,
    title: String = "STREAM STATS",
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .background(Color.Black.copy(0.75f), RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(title, color = EnktelBlue, fontSize = 11.sp, fontWeight = FontWeight.Black)
        content()
    }
}

/** One line of a stats panel: a dim label, then the value. */
@Composable
fun StatLine(label: String, value: String, valueColor: Color = Color.White) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = EnktelTextDim, fontSize = 12.sp)
        Text(value, color = valueColor, fontSize = 12.sp)
    }
}

/**
 * Stream stats for films and series.
 *
 * Reads [PlaybackDiagnostics], which the engine refreshes once a second from
 * its watchdog tick whatever screen is on top, so this costs nothing until it
 * is drawn. Laid out for the question someone asks when a film keeps
 * freezing: is the buffer running dry (network or panel), is the picture
 * stalling with a full buffer (decoder), or is it only the wait after a seek.
 */
@Composable
fun VodStatsOverlay(
    diagnostics: StateFlow<PlaybackDiagnostics>,
    /** Which of the title's sources is playing, when there is more than one. */
    sourceLabel: String,
    modifier: Modifier = Modifier,
) {
    val d by diagnostics.collectAsStateWithLifecycle()
    val stalls = d.stalls
    StatsPanel(
        modifier
            .widthIn(max = 380.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        // ---- What is playing ----
        val hdr = if (d.hdr.isNotBlank()) "  ·  ${d.hdr}" else ""
        StatLine("Video", StatsFormat.video(d.width, d.height, d.frameRate) + hdr)
        val audioLayout = buildString {
            if (d.audioChannels > 0) append("  ·  ${d.audioChannels}ch")
            if (d.audioSampleRate > 0) append(" ${d.audioSampleRate / 1000}kHz")
        }
        StatLine(
            "Codecs",
            "${StatsFormat.codec(d.videoMime)} / ${StatsFormat.codec(d.audioMime)}$audioLayout  ·  " +
                d.container.ifBlank { StatsFormat.UNKNOWN }.uppercase(),
        )
        StatLine("Video decoder", d.videoDecoder.ifBlank { StatsFormat.UNKNOWN })
        StatLine(
            "Audio decoder",
            d.audioDecoder.ifBlank { StatsFormat.UNKNOWN } + if (d.softwareAudio) "  (software)" else "",
        )
        if (sourceLabel.isNotBlank()) StatLine("Source", sourceLabel)

        // ---- Is the network keeping up ----
        StatLine(
            "Stream bitrate",
            when {
                d.videoBitrate > 0 -> StatsFormat.bitrate(d.videoBitrate.toLong())
                // An MKV rarely declares one: the file's average instead.
                d.fileBitrate > 0 -> "${StatsFormat.bitrate(d.fileBitrate)} average"
                else -> StatsFormat.UNKNOWN
            },
        )
        StatLine(
            "Download",
            "${StatsFormat.bitrate(d.downloadBps)} now  ·  ${StatsFormat.bitrate(d.bitrateEstimate)} est.",
        )
        val bufferMax = if (d.bufferMaxMs > 0) " of ${StatsFormat.seconds(d.bufferMaxMs.toLong())} max" else ""
        StatLine("Buffer", "${StatsFormat.seconds(d.bufferedMs)} ahead$bufferMax")
        BufferBar(StatsFormat.bufferFill(d.bufferedMs, d.bufferMaxMs), low = d.bufferedMs < d.bufferMinMs)

        // ---- Has it been stalling ----
        val waiting = stalls.waiting
        if (waiting != null) {
            val what = when (waiting) {
                StallLog.Cause.STARTUP -> "Starting"
                StallLog.Cause.SEEK -> "Loading after seek"
                StallLog.Cause.REBUFFER -> "Buffer ran out"
            }
            StatLine(
                "Waiting",
                "$what  ·  ${StatsFormat.seconds(stalls.waitingForMs)}",
                valueColor = if (waiting == StallLog.Cause.REBUFFER) EnktelLive else EnktelBlue,
            )
        }
        StatLine("Start-up", if (stalls.startupMs >= 0) StatsFormat.seconds(stalls.startupMs) else StatsFormat.UNKNOWN)
        val stallText = if (stalls.rebuffers == 0) {
            "none"
        } else {
            "${stalls.rebuffers}× (${stalls.recentRebuffers} in last 5 min)  ·  " +
                "${StatsFormat.seconds(stalls.rebufferTotalMs)} total  ·  " +
                "longest ${StatsFormat.seconds(stalls.longestRebufferMs)}"
        }
        StatLine(
            "Rebuffers",
            stallText,
            valueColor = if (stalls.recentRebuffers > 0) EnktelLive else Color.White,
        )
        if (stalls.seekWaits > 0) {
            StatLine(
                "Seek waits",
                "${stalls.seekWaits}×  ·  ${StatsFormat.seconds(stalls.seekWaitTotalMs)} total",
            )
        }
        StatLine(
            "Dropped frames",
            "${d.droppedTotal}" + if (d.droppedInWindow > 0) "  (${d.droppedInWindow} just now)" else "",
            valueColor = if (d.droppedInWindow > 0) EnktelLive else Color.White,
        )

        // ---- Where the bytes came from ----
        val hit = StatsFormat.cacheHitPercent(d.cacheBytesRead, d.cacheMissBytes)
        StatLine(
            "Disk cache",
            "${StatsFormat.bytes(d.cacheMissBytes)} downloaded  ·  " +
                (if (hit != null) "$hit% from cache" else StatsFormat.UNKNOWN),
        )
        val n = d.net
        if (n.protocol.isNotBlank() || n.ttfbMs >= 0 || n.httpCode > 0) {
            val parts = buildList {
                if (n.protocol.isNotBlank()) add(n.protocol)
                if (n.httpCode > 0) add("HTTP ${n.httpCode}")
                if (n.ttfbMs >= 0) add("first byte ${n.ttfbMs} ms")
                if (n.redirects > 0) add("${n.redirects} redirect" + if (n.redirects == 1) "" else "s")
            }
            StatLine("Connection", parts.joinToString("  ·  "), valueColor = if (n.failed) EnktelLive else Color.White)
        }
        if (d.fetch.isNotBlank()) StatLine("Fetching", d.fetch)
        val health by tv.enktel.app.data.net.StreamHealth.state.collectAsStateWithLifecycle()
        StatLine(
            "HTTP latency",
            (if (health.meanLatencyMs > 0) "${health.meanLatencyMs} ms" else StatsFormat.UNKNOWN) + " (last 60s)",
        )
        if (health.blocked403 > 0 || health.timeouts > 0) {
            StatLine(
                "HTTP errors",
                "${health.blocked403}× 403  ·  ${health.timeouts}× timeout",
                valueColor = EnktelLive,
            )
        }

        // ---- What the player did about it ----
        WatchdogLine(d.watchdog)
        if (d.blacklistedDecoders.isNotEmpty()) {
            StatLine("Skipped decoders", d.blacklistedDecoders.joinToString(", "))
        }
    }
}

/** What [PlaybackWatchdog] is doing, and what it last saw. Shared with the live overlay. */
@Composable
fun WatchdogLine(w: PlaybackWatchdog.Snapshot) {
    val text = buildString {
        append(phaseLabel(w.phase))
        if (w.recoveries > 0) append("  ·  ${w.recoveries} recover" + if (w.recoveries == 1) "y" else "ies")
        w.lastSignal?.let { append("  ·  last: ${signalLabel(it)}") }
    }
    StatLine(
        "Watchdog",
        text,
        valueColor = when (w.phase) {
            PlaybackWatchdog.Phase.DEGRADED, PlaybackWatchdog.Phase.RECOVERING -> EnktelBlue
            PlaybackWatchdog.Phase.FAILED -> EnktelLive
            else -> Color.White
        },
    )
}

@Composable
private fun BufferBar(fill: Float, low: Boolean) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .height(4.dp)
            .clip(RoundedCornerShape(percent = 50))
            .background(Color.White.copy(alpha = 0.15f)),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fill)
                .height(4.dp)
                .background(if (low) EnktelLive else EnktelOk),
        )
    }
}

private fun phaseLabel(p: PlaybackWatchdog.Phase): String = when (p) {
    PlaybackWatchdog.Phase.IDLE -> "idle"
    PlaybackWatchdog.Phase.WATCHING -> "watching"
    PlaybackWatchdog.Phase.DEGRADED -> "struggling"
    PlaybackWatchdog.Phase.RECOVERING -> "recovering"
    PlaybackWatchdog.Phase.FAILED -> "gave up"
}

private fun signalLabel(s: PlaybackWatchdog.Signal): String = when (s) {
    PlaybackWatchdog.Signal.VIDEO_FREEZE -> "picture froze"
    PlaybackWatchdog.Signal.AUDIO_STALL -> "sound stopped"
    PlaybackWatchdog.Signal.POSITION_STALL -> "position stuck"
    PlaybackWatchdog.Signal.BUFFERING_TIMEOUT -> "buffering too long"
    PlaybackWatchdog.Signal.DROP_STORM -> "many dropped frames"
}
