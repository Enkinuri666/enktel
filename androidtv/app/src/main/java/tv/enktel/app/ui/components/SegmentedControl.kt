package tv.enktel.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import tv.enktel.app.ui.theme.EnktelBlue
import tv.enktel.app.ui.theme.EnktelTextDim
import tv.enktel.app.ui.theme.inkOn

/**
 * A single top-level mode switch, in the style streaming apps use for
 * "Series | Movies": one enclosed track, the active segment filled.
 *
 * Distinct from [GlassChip], which is a *filter* — many can be on at once and
 * they narrow the same list. A segmented control is a *mode*: exactly one is
 * active and it changes what the list is. Using chips for both is what makes a
 * filter bar read as an undifferentiated wall of pills.
 *
 * [Segment.count] is shown when present, because a mode that would land the
 * user on an empty screen should say so before they select it. The same
 * reasoning runs through the category chips in the channel browser and the
 * guide.
 */
data class Segment(
    val id: String,
    val label: String,
    val count: Int? = null,
)

@Composable
fun SegmentedControl(
    segments: List<Segment>,
    selectedId: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = EnktelBlue,
) {
    if (segments.isEmpty()) return
    val narrow = rememberScreenShape().narrow
    Row(
        modifier
            .height(42.dp)
            .clip(RoundedCornerShape(percent = 50))
            .background(tv.enktel.app.ui.theme.EnktelSurfaceHigh)
            // Scrollable, because the track is as wide as its segments and a
            // phone is not. Search grew a sixth segment and the last two —
            // Series and Guide — ran off a 411 dp screen with no way to reach
            // them: a mode switch you cannot see is worse than one that isn't
            // there. Costs nothing when everything fits, and on a remote the
            // focus search brings the off-screen segment into view itself.
            .horizontalScroll(rememberScrollState())
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        segments.forEach { seg ->
            val selected = seg.id == selectedId
            // Selected weight is animated rather than switched so the fill
            // slides between segments instead of blinking, which is what
            // makes the control read as one track rather than four buttons.
            val alpha by animateFloatAsState(
                targetValue = if (selected) 1f else 0f,
                label = "segment-${seg.id}",
            )
            Surface(
                onClick = { onSelect(seg.id) },
                modifier = Modifier.height(36.dp).tapClick { onSelect(seg.id) },
                shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(percent = 50)),
                colors = ClickableSurfaceDefaults.colors(
                    // EnkTel 2: the active segment is a light pill with dark
                    // ink, the same "chosen" language as a selected chip, so
                    // the accent stays free to mean focus.
                    containerColor = tv.enktel.app.ui.theme.EnktelText.copy(alpha = alpha),
                    focusedContainerColor = accent,
                    contentColor = if (selected) tv.enktel.app.ui.theme.EnktelBg else EnktelTextDim,
                    focusedContentColor = inkOn(accent),
                ),
                scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
                border = ClickableSurfaceDefaults.border(
                    focusedBorder = androidx.tv.material3.Border(
                        androidx.compose.foundation.BorderStroke(2.dp, tv.enktel.app.ui.theme.EnktelText),
                        shape = RoundedCornerShape(percent = 50),
                    ),
                ),
            ) {
                Box(
                    // Tighter on a phone, so four tabs fit across 411 dp
                    // without the last one sliding off the edge.
                    Modifier.padding(horizontal = if (narrow) 13.dp else 18.dp).height(36.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (seg.count != null) "${seg.label} · ${seg.count}" else seg.label,
                        fontSize = 14.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
