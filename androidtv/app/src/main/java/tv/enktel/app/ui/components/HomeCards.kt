package tv.enktel.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.enktel.app.data.TimeFormat
import tv.enktel.app.data.repo.SportsRepository
import tv.enktel.app.ui.theme.EnktelBlue
import tv.enktel.app.ui.theme.EnktelBorder
import tv.enktel.app.ui.theme.EnktelDisplayFamily
import tv.enktel.app.ui.theme.EnktelLive
import tv.enktel.app.ui.theme.EnktelRadius
import tv.enktel.app.ui.theme.EnktelText
import tv.enktel.app.ui.theme.EnktelTextDim
import tv.enktel.app.ui.theme.EnktelTextFaint
import tv.enktel.app.ui.theme.EnktelType

/**
 * One place in the Top 10: a tall outlined numeral with the poster beside it.
 *
 * The ranked rails used to write a small numeral in the poster's top corner,
 * which is a footnote on the artwork. A chart reads as a chart when the number
 * is as big as the poster and sits outside it, the way every streaming service
 * draws its own Top 10, so the position is the first thing seen from a sofa.
 * The poster overlaps the numeral slightly so the two read as one item, and
 * the numeral is not focusable: focus, and the ring, stay on the poster.
 */
@Composable
fun Top10Card(
    rank: Int,
    title: String,
    imageUrl: String,
    onClick: () -> Unit,
    subtitle: String = "",
    platformHint: String = "",
) {
    val narrow = rememberScreenShape().narrow
    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy((-14).dp),
    ) {
        Text(
            "$rank",
            style = TextStyle(
                fontFamily = EnktelDisplayFamily,
                fontSize = if (narrow) 132.sp else 168.sp,
                lineHeight = if (narrow) 132.sp else 168.sp,
                fontWeight = FontWeight.Bold,
                color = EnktelTextDim,
                drawStyle = Stroke(width = if (narrow) 5f else 6f),
            ),
            maxLines = 1,
            modifier = Modifier.wrapContentWidth(),
        )
        PosterCard(
            title = title,
            imageUrl = imageUrl,
            subtitle = subtitle,
            onClick = onClick,
            platformHint = platformHint,
        )
    }
}

/**
 * One fixture on Home's "Sport today" rail.
 *
 * Text-first rather than artwork: a fixture has no poster, and a channel logo
 * says where it is rather than what it is. So the card leads with the match,
 * in the display face the scoreboards use, with when it is (LIVE, or the
 * kick-off time) above it and where it is below. A live fixture carries the
 * same red progress bar as the "On now" channels beside it.
 */
@Composable
fun SportTodayCard(
    fixture: SportsRepository.SportsFixture,
    nowMs: Long,
    onClick: () -> Unit,
) {
    val ev = fixture.event
    val live = fixture.phaseAt(nowMs) == "LIVE"
    FrostCard(onClick = onClick, width = PosterWideW + 40.dp, height = PosterWideH + 15.dp) { _ ->
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (live) {
                        LiveDotLabel()
                    } else {
                        Text(
                            kickOff(ev.startMs, nowMs),
                            style = EnktelType.label,
                            color = EnktelBlue,
                            maxLines = 1,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        ev.sport.uppercase(),
                        style = EnktelType.overline,
                        color = EnktelTextFaint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    ev.title,
                    style = TextStyle(
                        fontFamily = EnktelDisplayFamily,
                        fontSize = 20.sp,
                        lineHeight = 23.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = EnktelText,
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    buildString {
                        append(ev.channel.name)
                        if (fixture.alsoOn > 0) append("  ·  +${fixture.alsoOn} more")
                    },
                    style = EnktelType.caption,
                    color = EnktelTextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (live) {
                val span = (ev.endMs - ev.startMs).coerceAtLeast(1L)
                val frac = ((nowMs - ev.startMs).toFloat() / span).coerceIn(0f, 1f)
                Box(
                    Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp)
                        .background(EnktelBorder),
                ) {
                    Box(Modifier.fillMaxWidth(frac).height(3.dp).background(EnktelLive))
                }
            }
        }
    }
}

/** "20:45", or "Tomorrow 01:30" for a kick-off after midnight. */
private fun kickOff(startMs: Long, nowMs: Long): String {
    val time = TimeFormat.format("HH:mm", startMs)
    val day = java.util.Calendar.getInstance()
    day.timeInMillis = nowMs
    val today = day.get(java.util.Calendar.DAY_OF_YEAR)
    day.timeInMillis = startMs
    return if (day.get(java.util.Calendar.DAY_OF_YEAR) != today) "Tomorrow $time" else time
}

/**
 * Small preview of the other Featured titles, under the banner on a TV.
 *
 * The dots said "there are five of these" and nothing else. A row of their
 * artwork says what is coming next, so a viewer can wait for the one they
 * want. Not focusable: it is a picture of the carousel, and the D-pad stays on
 * the banner's buttons.
 */
@Composable
fun FeaturedStrip(
    images: List<String>,
    current: Int,
    modifier: Modifier = Modifier,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        images.forEachIndexed { i, url ->
            val on = i == current
            Column(Modifier.width(72.dp)) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .clip(EnktelRadius.shapeSm)
                        .background(EnktelBorder),
                ) {
                    coil3.compose.AsyncImage(
                        model = url,
                        contentDescription = null,
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        alpha = if (on) 1f else 0.55f,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Spacer(Modifier.height(5.dp))
                Box(
                    Modifier.fillMaxWidth().height(3.dp).clip(EnktelRadius.shapeXs)
                        .background(if (on) EnktelBlue else EnktelBorder),
                )
            }
        }
    }
}
