package tv.enktel.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import tv.enktel.app.AppGraph
import tv.enktel.app.data.db.Profile
import tv.enktel.app.data.diag.ContainerFacts
import tv.enktel.app.data.diag.DiagnosticLine
import tv.enktel.app.data.diag.DiagnosticsCache
import tv.enktel.app.data.diag.PanelDoctorRunner
import tv.enktel.app.data.diag.PanelReport
import tv.enktel.app.ui.components.FocusButton
import tv.enktel.app.ui.theme.EnktelBlue
import tv.enktel.app.ui.theme.EnktelLive
import tv.enktel.app.ui.theme.EnktelOk
import tv.enktel.app.ui.theme.EnktelSurfaceHigh
import tv.enktel.app.ui.theme.EnktelTextDim

/**
 * Panel Doctor — what the line actually serves, and what to set because of it.
 *
 * The connection test above answers "is the network fast enough". This answers
 * the harder question: given this specific panel, are the app's playback
 * settings the right ones? It probes the containers, the byte-range behaviour
 * that seeking depends on, the Matroska seek index, and the catch-up endpoint,
 * then offers to apply whatever it found and re-measure so the change can be
 * checked rather than believed.
 *
 * State lives in [DiagnosticsCache] rather than here so navigating away and
 * back does not re-probe the line — a full pass costs several round trips
 * against the user's own connection cap.
 */
@Composable
fun PanelDoctorSection(graph: AppGraph, profile: Profile, scope: CoroutineScope) {
    val report by DiagnosticsCache.last.collectAsStateWithLifecycle()
    val previous by DiagnosticsCache.previous.collectAsStateWithLifecycle()
    // Run state lives in PanelDoctorRunner, not here: leaving the screen
    // mid-run must neither lose track of the run nor let a second one start.
    val running by PanelDoctorRunner.running.collectAsStateWithLifecycle()
    val status by PanelDoctorRunner.status.collectAsStateWithLifecycle()
    val notice by PanelDoctorRunner.notice.collectAsStateWithLifecycle()
    val playing by tv.enktel.app.data.net.LineLimits.playbackHoldsLine.collectAsStateWithLifecycle()
    val otherDiagnostic by DiagnosticLine.busy.collectAsStateWithLifecycle()
    var applying by remember { mutableStateOf(false) }
    // The spec's explicit consent step: nothing is written to settings until
    // the user says so, and the prompt lists exactly what will change.
    var confirmApply by remember { mutableStateOf(false) }

    fun run(force: Boolean, stopPlaybackFirst: Boolean = false) {
        PanelDoctorRunner.start(graph, profile, force, stopPlaybackFirst)
    }

    fun applyAndRerun() {
        val r = report ?: return
        if (applying || running) return
        applying = true
        scope.launch {
            try {
                r.suggestedChanges.forEach { c ->
                    when (c.key) {
                        "streamFormat" -> graph.settings.setStreamFormat(c.suggested)
                        "bufferProfile" -> graph.settings.setBufferProfile(c.suggested)
                        "decoderMode" -> graph.settings.setDecoderMode(c.suggested)
                        "vodForceMp4" -> graph.settings.setVodForceMp4(c.suggested == "on")
                        "liveShiftEnabled" -> graph.settings.setLiveShiftEnabled(c.suggested == "on")
                        "customUserAgent" -> graph.settings.setCustomUserAgent(c.suggested)
                        "vodMinBufferMs" -> c.suggested.filter(Char::isDigit).toIntOrNull()
                            ?.let { graph.settings.setVodMinBufferMs(it * 1000) }
                        "liveMinBufferMs" -> c.suggested.filter(Char::isDigit).toIntOrNull()
                            ?.let { graph.settings.setLiveMinBufferMs(it * 1000) }
                        "allocatorSizeKb" -> c.suggested.filter(Char::isDigit).toIntOrNull()
                            ?.let { graph.settings.setAllocatorSizeKb(it) }
                    }
                }
            } catch (_: Exception) {
                // Falling through to the re-run is right: the comparison will
                // show which settings actually took.
            } finally {
                applying = false
            }
            run(force = true)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GroupHeaderPublic("PANEL DOCTOR")
            Spacer(Modifier.weight(1f))
            FocusButton(
                when {
                    running -> "Running…"
                    report == null -> "▶ Diagnose panel"
                    else -> "↻ Re-run"
                },
                accent = report == null,
                onClick = { run(force = report != null) },
            )
        }
        Text(
            "Reads what this line actually serves — containers, byte-range support, " +
                "the Matroska seek index and catch-up — then recommends settings to match it.",
            color = EnktelTextDim, fontSize = 12.sp,
        )
        Text(
            "Uses one connection at a time, and none while something plays or downloads here.",
            color = EnktelTextDim, fontSize = 11.sp,
        )
        if (running && status.isNotBlank()) {
            Text(status, color = EnktelBlue, fontSize = 12.sp)
        }
        notice?.let { Text(it, color = EnktelLive, fontSize = 12.sp) }
        if (!running && otherDiagnostic != null && otherDiagnostic != "Panel Doctor") {
            Text(
                "$otherDiagnostic is using the line. Panel Doctor waits until it finishes.",
                color = EnktelTextDim, fontSize = 12.sp,
            )
        }
        // Playing here holds the line's connection. Offering to stop it is the
        // honest choice: checking alongside it would need a second one.
        if (!running && playing) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "Something is playing on this device, so the stream checks would need a second connection.",
                    color = EnktelTextDim, fontSize = 12.sp,
                )
                FocusButton(
                    "■ Stop playback and diagnose",
                    onClick = { run(force = true, stopPlaybackFirst = true) },
                )
            }
        }

        val r = report
        if (r != null) {
            r.error?.let {
                Text("Diagnostics failed: $it", color = EnktelLive, fontSize = 12.sp)
            }
            if (r.account.queried) AccountCard(r)
            LineUseCard(r)
            if (r.structure.queried) StructureCard(r)
            if (r.epg.measured) EpgCard(r)
            r.live?.let { ContainerCard("LIVE", it) }
            r.vod?.let { ContainerCard("VOD", it) }
            CatchupCard(r)

            if (r.notes.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    r.notes.forEach { n ->
                        Text("• $n", color = EnktelTextDim, fontSize = 11.sp)
                    }
                }
            }

            SettingsComparison(r)

            if (r.suggestedChanges.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FocusButton(
                        if (applying) "Applying…" else
                            "✓ Apply ${r.suggestedChanges.size} suggested & re-test",
                        accent = true,
                        onClick = { confirmApply = true },
                    )
                }
            } else if (r.error == null) {
                Text(
                    "Settings already match what this panel serves — nothing to change.",
                    color = EnktelOk, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                )
            }

            previous?.let { prev -> ComparisonCard(prev, r) }
        }
    }

    if (confirmApply && r_of(report) != null) {
        val rr = r_of(report)!!
        tv.enktel.app.ui.components.ConfirmDialog(
            title = "Apply suggested compatibility settings now and re-run diagnostics?",
            message = buildString {
                appendLine("These will change:")
                rr.suggestedChanges.forEach { c ->
                    appendLine("  • ${c.label}: ${c.current} → ${c.suggested}")
                }
                append("\nThe diagnostics will then re-run so you can compare before and after.")
            },
            confirmLabel = "Apply & re-test",
            onConfirm = { confirmApply = false; applyAndRerun() },
            onDismiss = { confirmApply = false },
        )
    }
}

/** Local helper so the dialog can read the collected state without recomposing scope games. */
private fun r_of(r: PanelReport?): PanelReport? = r

@Composable
private fun ContainerCard(label: String, f: ContainerFacts) {
    Card {
        Text("$label — ${f.detected}", color = Color_White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        if (f.sampleName.isNotBlank()) Text("Sample: ${f.sampleName}", color = EnktelTextDim, fontSize = 11.sp)
        f.error?.let { Text(it, color = EnktelLive, fontSize = 11.sp) }
        if (f.declaredContentType.isNotBlank()) {
            Row2(
                "Content-Type",
                if (f.mimeCorrect) f.declaredContentType
                else "${f.declaredContentType}  (expected ${f.mimeExpected})",
                if (f.mimeCorrect) Color_White else EnktelLive,
            )
        }
        if (f.chunked) Row2("Transfer", "chunked — no length advertised", EnktelLive)
        if (f.mismatch) {
            Row2("Extension", "disagrees with the bytes on the wire", EnktelLive)
        }
        val rg = f.range
        if (rg.tested) {
            Row2(
                "Accept-Ranges",
                if (rg.acceptRangesHeader) "bytes" else "not advertised (the ranged request is the real test)",
                if (rg.acceptRangesHeader) EnktelOk else EnktelTextDim,
            )
            Row2(
                "Byte ranges",
                when {
                    !rg.partialContent -> "not supported (HTTP ${rg.httpCode})"
                    rg.totalBytes <= 0 -> "supported, length unknown"
                    rg.midFileSeekOk -> "supported, mid-file verified"
                    else -> "start only — mid-file range refused"
                },
                if (rg.usable) EnktelOk else EnktelLive,
            )
            if (rg.totalBytes > 0) {
                Row2("Size", "%.1f MB".format(rg.totalBytes / 1_048_576.0))
            }
        }
        f.hls?.let { pl ->
            Row2("Playlist", pl.kind.name.lowercase() + (if (pl.isLive) " (live)" else ""))
            if (pl.variants.isNotEmpty()) Row2("Variants", pl.variants.size.toString())
            if (pl.targetDurationSec > 0) Row2("Target duration", "${pl.targetDurationSec}s")
            if (pl.discontinuities > 0) {
                Row2("Discontinuities", pl.discontinuities.toString(), EnktelLive)
            }
            if (pl.danglingAudioGroups.isNotEmpty()) {
                Row2("Missing audio groups", pl.danglingAudioGroups.joinToString(), EnktelLive)
            }
        }
        if (f.ttfbMs > 0) Row2("Time to first byte", "${f.ttfbMs} ms")
        f.matroska?.let { m ->
            Row2("Matroska DocType", m.docType.ifBlank { "unknown" })
            Row2(
                "Seek index (Cues)",
                when (m.seekable) {
                    true -> "present — seeking supported"
                    false -> "absent — seeking unsupported for this file"
                    null -> "not determinable from the file head"
                },
                when (m.seekable) {
                    true -> EnktelOk
                    false -> EnktelLive
                    null -> EnktelTextDim
                },
            )
            if (m.indexed.isNotEmpty()) Row2("Indexed elements", m.indexed.joinToString(", "))
        }
    }
}

@Composable
private fun AccountCard(r: PanelReport) {
    val a = r.account
    Card {
        Text("ACCOUNT", color = Color_White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        a.error?.let { Text(it, color = EnktelLive, fontSize = 11.sp) }
        if (a.status.isNotBlank()) {
            Row2("Status", a.status + if (a.isTrial) " (trial)" else "", if (a.isActive) EnktelOk else EnktelLive)
        }
        if (a.error == null) {
            val days = a.daysLeft()
            Row2(
                "Expires",
                when {
                    days == null -> "no expiry set"
                    days < 0 -> "${formatDate(a.expiresAtMs)} — expired"
                    else -> "${formatDate(a.expiresAtMs)} ($days days left)"
                },
                when {
                    days == null -> Color_White
                    days < 0 -> EnktelLive
                    days <= 7 -> EnktelLive
                    else -> EnktelOk
                },
            )
            Row2(
                "Connections in use",
                when {
                    a.maxConnections <= 0 && a.activeConnections < 0 -> "not reported"
                    a.maxConnections <= 0 -> "${a.activeConnections} (no limit published)"
                    else -> "${a.activeConnections.coerceAtLeast(0)} of ${a.maxConnections}"
                },
                if (a.lineFull) EnktelLive else Color_White,
            )
            if (a.allowedFormats.isNotEmpty()) {
                Row2("Allowed formats", a.allowedFormats.joinToString(", "))
            }
            if (a.serverTimezone.isNotBlank()) Row2("Panel timezone", a.serverTimezone)
        }
    }
}

/**
 * How the run used the line, so "one connection at a time" can be checked
 * rather than believed.
 */
@Composable
private fun LineUseCard(r: PanelReport) {
    val u = r.lineUse
    Card {
        Text("LINE USE", color = Color_White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Row2(
            "Stream checks",
            when (u.streamOpens) {
                0 -> "none run"
                1 -> "1 connection"
                else -> "${u.streamOpens} connections, one after another"
            },
        )
        Row2(
            "Open at once",
            if (u.streamOpens == 0) "0" else "at most ${u.peakConcurrent}",
            if (u.peakConcurrent <= 1) EnktelOk else EnktelLive,
        )
        u.skippedReason?.let { Text(it, color = EnktelLive, fontSize = 11.sp) }
        if (u.limitHit) {
            Text(
                "The panel refused a check for the connection limit, so the rest were stopped.",
                color = EnktelLive, fontSize = 11.sp,
            )
        }
    }
}

private fun formatDate(ms: Long): String =
    java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(ms))

@Composable
private fun StructureCard(r: PanelReport) {
    val st = r.structure
    Card {
        Text("LINE STRUCTURE (Xtream API)", color = Color_White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        st.error?.let { Text(it, color = EnktelLive, fontSize = 11.sp) }
        Row2("Live streams", st.liveCount.toString())
        Row2("VOD titles", st.vodCount.toString())
        // Two cards used to show a row called "Channels with archive" holding
        // different numbers — this one read the panel live, the catch-up card
        // counted the synced database. Same label, two sources, and no way for
        // a reader to tell which to believe. They are named for their source
        // now, and a real gap between them is called out: it means the local
        // catalogue has drifted from the panel and wants a re-sync.
        Row2("Archive channels (panel, live)", st.archiveCount.toString())
        val synced = r.catchup.channelsWithArchive
        if (st.queried && st.error == null && st.archiveCount > 0 && synced > 0) {
            val drift = kotlin.math.abs(st.archiveCount - synced)
            if (drift > (st.archiveCount / 10).coerceAtLeast(5)) {
                Row2(
                    "Synced copy says",
                    "$synced — re-sync the playlist",
                    EnktelLive,
                )
            }
        }
        if (st.vodContainers.isNotEmpty()) {
            Row2(
                "Declared containers",
                st.vodContainers.entries.sortedByDescending { it.value }
                    .joinToString(", ") { "${it.key} ×${it.value}" },
            )
        }
        // The panel's own declaration next to what we actually pulled. When
        // these disagree it explains a whole class of playback failure.
        val declared = st.dominantVodContainer
        val actual = r.vod?.detected
        if (declared != null && actual != null && actual != "UNKNOWN") {
            val agrees = actual.equals(declared, true) ||
                (declared == "mkv" && actual == "MATROSKA") ||
                (declared == "mp4" && actual == "MP4")
            Row2(
                "Declared vs actual",
                if (agrees) "$declared matches the wire" else "says $declared, serves $actual",
                if (agrees) EnktelOk else EnktelLive,
            )
        }
    }
}

@Composable
private fun EpgCard(r: PanelReport) {
    val a = r.epg
    Card {
        Text("GUIDE ALIGNMENT", color = Color_White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Row2("Programmes sampled", a.programmesChecked.toString())
        Row2(
            "Panel clock",
            if (a.serverSkewMs == 0L) "matches device" else "${a.serverSkewMs / 1000}s vs device",
            if (a.serverNotable) EnktelLive else EnktelOk,
        )
        Row2(
            "EPG data",
            if (a.guideSkewMs == 0L) "aligned" else "${a.guideSkewMs / 60_000}m vs now",
            if (a.guideNotable) EnktelLive else EnktelOk,
        )
        a.verdict?.let { Text(it, color = EnktelLive, fontSize = 11.sp) }
    }
}

@Composable
private fun CatchupCard(r: PanelReport) {
    val c = r.catchup
    Card {
        Text("CATCH-UP / TIME-SHIFT", color = Color_White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Row2("Archive channels (synced catalogue)", c.channelsWithArchive.toString())
        if (c.channelName.isNotBlank()) Row2("Sample channel", c.channelName)
        if (c.tested) Row2("Scheme", c.scheme.name.lowercase().replace('_', ' '))
        if (!c.tested) {
            Row2("Endpoint", c.error ?: "not tested", EnktelTextDim)
        } else {
            Row2(
                "Endpoint",
                if (c.available) "answers (HTTP ${c.httpCode})"
                else c.error ?: "no (HTTP ${c.httpCode})",
                if (c.available) EnktelOk else EnktelLive,
            )
            if (c.shapesTried > 0) {
                Row2(
                    "URL shapes",
                    when {
                        c.available && c.workingShape == 1 -> "the player's first shape works"
                        c.available -> "shape ${c.workingShape} of ${c.shapesTried} works — the player tries the others first"
                        c.conclusive -> "${c.shapesTried} tried, none answered"
                        else -> "${c.shapesTried} tried before the check stopped"
                    },
                    when {
                        c.available && c.workingShape == 1 -> EnktelOk
                        c.available -> EnktelTextDim
                        else -> EnktelLive
                    },
                )
            }
        }
    }
}

@Composable
private fun SettingsComparison(r: PanelReport) {
    Card {
        Text("CURRENT vs SUGGESTED", color = Color_White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        if (r.changes.isEmpty()) {
            Text("No setting is implicated by these results.", color = EnktelTextDim, fontSize = 11.sp)
            return@Card
        }
        r.changes.forEach { c ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Text(c.label, color = EnktelTextDim, fontSize = 11.sp, modifier = Modifier.width(120.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (c.differs) "${c.current}  →  ${c.suggested}" else "${c.current}  (already correct)",
                        color = if (c.differs) EnktelBlue else EnktelOk,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(c.reason, color = EnktelTextDim, fontSize = 10.sp)
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

/**
 * Before vs after, side by side.
 *
 * The point of re-testing is to make the change checkable rather than
 * believed, so each measured signal is shown for both passes with the
 * direction of travel — not just an overall verdict.
 */
@Composable
private fun ComparisonCard(prev: PanelReport, now: PanelReport) {
    val delta = now.score - prev.score
    Card {
        Text("BEFORE  vs  AFTER", color = Color_White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth()) {
            Text("", color = EnktelTextDim, fontSize = 10.sp, modifier = Modifier.width(150.dp))
            Text("before", color = EnktelTextDim, fontSize = 10.sp, modifier = Modifier.weight(1f))
            Text("after", color = EnktelTextDim, fontSize = 10.sp, modifier = Modifier.weight(1f))
        }
        Compare("Live container", prev.live?.detected, now.live?.detected)
        Compare("VOD container", prev.vod?.detected, now.vod?.detected)
        Compare(
            "Byte ranges",
            prev.vod?.range?.let { if (it.usable) "usable" else "limited" },
            now.vod?.range?.let { if (it.usable) "usable" else "limited" },
        )
        Compare(
            "MKV seek index",
            prev.vod?.matroska?.seekable?.let { if (it) "present" else "absent" },
            now.vod?.matroska?.seekable?.let { if (it) "present" else "absent" },
        )
        Compare(
            "Catch-up",
            prev.catchup.takeIf { it.tested }?.let { if (it.available) "ok" else "no" },
            now.catchup.takeIf { it.tested }?.let { if (it.available) "ok" else "no" },
        )
        Compare(
            "Outstanding changes",
            prev.suggestedChanges.size.toString(),
            now.suggestedChanges.size.toString(),
        )
        Spacer(Modifier.height(4.dp))
        Row2(
            "Verdict",
            when {
                delta > 0 -> "improved"
                delta < 0 -> "worse — consider reverting"
                else -> "no measurable change"
            },
            when {
                delta > 0 -> EnktelOk
                delta < 0 -> EnktelLive
                else -> EnktelTextDim
            },
        )
    }
}

@Composable
private fun Compare(label: String, before: String?, after: String?) {
    val changed = before != after
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = EnktelTextDim, fontSize = 11.sp, modifier = Modifier.width(150.dp))
        Text(before ?: "—", color = EnktelTextDim, fontSize = 11.sp, modifier = Modifier.weight(1f))
        Text(
            after ?: "—",
            color = if (changed) EnktelBlue else Color_White,
            fontSize = 11.sp,
            fontWeight = if (changed) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun Card(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(EnktelSurfaceHigh.copy(alpha = 0.5f))
            .border(1.dp, EnktelBlue.copy(alpha = 0.15f), RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
        content = content,
    )
}

@Composable
private fun Row2(label: String, value: String, color: androidx.compose.ui.graphics.Color = Color_White) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = EnktelTextDim, fontSize = 11.sp, modifier = Modifier.width(150.dp))
        Text(value, color = color, fontSize = 11.sp, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun GroupHeaderPublic(text: String) {
    Text(text, color = EnktelBlue, fontSize = 11.sp, fontWeight = FontWeight.Black, letterSpacing = 1.5.sp)
}

private val Color_White = androidx.compose.ui.graphics.Color.White
