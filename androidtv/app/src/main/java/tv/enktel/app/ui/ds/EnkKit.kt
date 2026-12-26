package tv.enktel.app.ui.ds

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import tv.enktel.app.ui.components.RowFocus
import tv.enktel.app.ui.components.tapClick
import tv.enktel.app.ui.theme.EnktelBlue
import tv.enktel.app.ui.theme.EnktelBorder
import tv.enktel.app.ui.theme.EnktelLive
import tv.enktel.app.ui.theme.EnktelOnPrimary
import tv.enktel.app.ui.theme.EnktelRadius
import tv.enktel.app.ui.theme.EnktelSurface
import tv.enktel.app.ui.theme.EnktelSurfaceHigh
import tv.enktel.app.ui.theme.EnktelText
import tv.enktel.app.ui.theme.EnktelTextDim
import tv.enktel.app.ui.theme.EnktelTextFaint
import tv.enktel.app.ui.theme.EnktelType

/*
 * EnkTel 2 design kit.
 *
 * The pieces every redesigned screen is built from, so a page title, a
 * settings row or a round icon button looks the same wherever it appears.
 * Older shared components (FocusButton, GlassChip, PosterCard) were restyled
 * in place and are still used alongside these.
 */

/** Gutter between the screen edge and content on a phone. */
val EnkGutterPhone: Dp = 18.dp

/** Gutter on a television, inside the title-safe area. */
val EnkGutterTv: Dp = 40.dp

/**
 * The top of a main screen: a large title, an optional line under it, and
 * round actions on the right (search, settings, filters).
 *
 * Every main destination uses this, so the title sits at the same height and
 * the same left edge on Home, Live, On demand, Sports and Library.
 */
@Composable
fun EnkTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String = "",
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = EnktelType.headline.copy(fontSize = 28.sp, lineHeight = 34.sp),
                color = EnktelText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    style = EnktelType.caption,
                    color = EnktelTextFaint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (actions != null) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
    }
}

/**
 * A round icon button: search, settings, favourite, close.
 *
 * Charcoal at rest, the accent when focused, and never larger than the
 * buttons beside it so a row of them stays on one line.
 */
@Composable
fun EnkIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    tint: Color = EnktelText,
    container: Color = EnktelSurfaceHigh,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.size(size).tapClick(onClick),
        shape = ClickableSurfaceDefaults.shape(CircleShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = container,
            contentColor = tint,
            focusedContainerColor = EnktelBlue,
            focusedContentColor = EnktelOnPrimary,
            pressedContainerColor = EnktelBlue,
            pressedContentColor = EnktelOnPrimary,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
    ) {
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = contentDescription, modifier = Modifier.size(size * 0.48f))
        }
    }
}

/** A small rounded status pill: LIVE, NEW, 4K, a score. */
@Composable
fun EnkPill(
    text: String,
    modifier: Modifier = Modifier,
    container: Color = EnktelSurfaceHigh,
    content: Color = EnktelText,
    dot: Color? = null,
) {
    Row(
        modifier
            .clip(EnktelRadius.shapePill)
            .background(container)
            .padding(horizontal = 9.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot != null) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(5.dp))
        }
        Text(text, color = content, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** The red LIVE marker, one form everywhere. */
@Composable
fun LivePill(modifier: Modifier = Modifier, text: String = "LIVE") {
    EnkPill(
        text = text,
        modifier = modifier,
        container = EnktelLive,
        content = tv.enktel.app.ui.theme.EnktelOnLive,
    )
}

/**
 * A thin progress bar, for how far through a programme or a film you are.
 * Draws nothing below 1 %, so an unwatched item does not show a dot.
 */
@Composable
fun EnkProgress(
    fraction: Float,
    modifier: Modifier = Modifier,
    color: Color = EnktelBlue,
    track: Color = Color.White.copy(alpha = 0.14f),
    height: Dp = 3.dp,
) {
    val f = fraction.coerceIn(0f, 1f)
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(EnktelRadius.shapePill)
            .background(track),
    ) {
        if (f > 0.01f) {
            Box(
                Modifier
                    .fillMaxWidth(f)
                    .height(height)
                    .clip(EnktelRadius.shapePill)
                    .background(color),
            )
        }
    }
}

/** An empty or error state: an icon, one line that says what happened, and what to do. */
@Composable
fun EnkEmptyState(
    title: String,
    modifier: Modifier = Modifier,
    message: String = "",
    icon: ImageVector? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (icon != null) {
            Box(
                Modifier.size(64.dp).clip(CircleShape).background(EnktelSurfaceHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = EnktelTextDim, modifier = Modifier.size(30.dp))
            }
        }
        Text(title, style = EnktelType.title, color = EnktelText)
        if (message.isNotBlank()) {
            Text(
                message,
                style = EnktelType.body,
                color = EnktelTextDim,
                modifier = Modifier.widthIn(max = 420.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        if (action != null) {
            Spacer(Modifier.height(4.dp))
            action()
        }
    }
}

// ---------------------------------------------------------------------------
// Settings rows
//
// Settings used to be rows of pill buttons that read "Freeze watchdog: ON",
// with a paragraph under each. A switch says on or off without words, a value
// on the right says what is chosen without a row of chips, and a one-line
// description is enough for everything but the power-user settings. These are
// the rows every settings page is now made of.
// ---------------------------------------------------------------------------

/** A titled card holding settings rows, with hairlines between them. */
@Composable
fun SettingsGroup(
    title: String = "",
    modifier: Modifier = Modifier,
    footer: String = "",
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        if (title.isNotBlank()) {
            Text(
                title.uppercase(),
                style = EnktelType.overline,
                color = EnktelTextFaint,
                modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(EnktelRadius.shapeLg)
                .background(EnktelSurface),
            content = content,
        )
        if (footer.isNotBlank()) {
            Text(
                footer,
                style = EnktelType.caption,
                color = EnktelTextFaint,
                modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 8.dp),
            )
        }
    }
}

/** The hairline between two rows in a [SettingsGroup]. */
@Composable
fun SettingsDivider(inset: Dp = 16.dp) {
    Box(
        Modifier
            .padding(start = inset)
            .fillMaxWidth()
            .height(1.dp)
            .background(EnktelBorder.copy(alpha = 0.6f)),
    )
}

/** The shared frame of every settings row: a focusable surface with a ring, no fill. */
@Composable
private fun SettingsRowFrame(
    onClick: () -> Unit,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = EnktelRadius.shapeMd
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().tapClick { if (enabled) onClick() },
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = RowFocus.colors(container = Color.Transparent),
        border = RowFocus.border(shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

@Composable
private fun RowLeading(icon: ImageVector?, iconTint: Color) {
    if (icon == null) return
    Box(
        Modifier.size(34.dp).clip(RoundedCornerShape(12.dp)).background(iconTint.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(19.dp))
    }
    Spacer(Modifier.width(14.dp))
}

@Composable
private fun RowScope.RowText(title: String, subtitle: String, titleColor: Color = EnktelText) {
    Column(Modifier.weight(1f)) {
        Text(title, style = EnktelType.subtitle, color = titleColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(subtitle, style = EnktelType.caption, color = EnktelTextDim, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A row that opens something: another page, a screen, an action. */
@Composable
fun SettingsRow(
    title: String,
    onClick: () -> Unit,
    subtitle: String = "",
    value: String = "",
    icon: ImageVector? = null,
    iconTint: Color = EnktelBlue,
    danger: Boolean = false,
    chevron: Boolean = true,
) {
    SettingsRowFrame(onClick) {
        RowLeading(icon, if (danger) EnktelLive else iconTint)
        RowText(title, subtitle, titleColor = if (danger) EnktelLive else EnktelText)
        if (value.isNotBlank()) {
            Spacer(Modifier.width(10.dp))
            Text(
                value,
                style = EnktelType.caption,
                color = EnktelTextDim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 180.dp),
            )
        }
        if (chevron) {
            Spacer(Modifier.width(6.dp))
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = EnktelTextFaint,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/** A row showing a fact, with nothing to press: expiry date, version, server. */
@Composable
fun SettingsInfoRow(title: String, value: String, valueColor: Color = EnktelTextDim) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = EnktelType.subtitle, color = EnktelText, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Text(
            value,
            style = EnktelType.body,
            color = valueColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
            modifier = Modifier.weight(1f, fill = false).widthIn(max = 260.dp),
        )
    }
}

/** The switch itself. Drawn rather than taken from Material, so it follows the palette. */
@Composable
fun EnkSwitch(checked: Boolean, modifier: Modifier = Modifier) {
    val knob by animateDpAsState(if (checked) 20.dp else 0.dp, label = "switch-knob")
    val fill by animateFloatAsState(if (checked) 1f else 0f, label = "switch-fill")
    Box(
        modifier
            .width(46.dp)
            .height(26.dp)
            .clip(EnktelRadius.shapePill)
            .background(EnktelSurfaceHigh)
            .padding(3.dp),
    ) {
        Box(
            Modifier
                .matchParentSizeCompat()
                .clip(EnktelRadius.shapePill)
                .background(EnktelBlue.copy(alpha = fill)),
        )
        Box(
            Modifier
                .offset(x = knob)
                .size(20.dp)
                .clip(CircleShape)
                .background(if (checked) EnktelOnPrimary else EnktelTextDim),
        )
    }
}

/** fillMaxSize within the parent Box without needing BoxScope. */
private fun Modifier.matchParentSizeCompat(): Modifier =
    this.then(Modifier.fillMaxWidth().height(20.dp))

/** An on/off setting. The whole row toggles. */
@Composable
fun SettingsSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String = "",
    icon: ImageVector? = null,
    iconTint: Color = EnktelBlue,
    enabled: Boolean = true,
) {
    SettingsRowFrame({ onCheckedChange(!checked) }, enabled = enabled) {
        RowLeading(icon, iconTint)
        RowText(title, subtitle)
        Spacer(Modifier.width(12.dp))
        EnkSwitch(checked)
    }
}

/** One choice in a [SettingsChoiceRow]. */
data class Choice<T>(val value: T, val label: String, val detail: String = "")

/**
 * A setting with a few named values: shows the chosen one on the right, and
 * opens the options in place when pressed. Replaces the rows of chips that
 * used to sit under every multiple-choice setting.
 */
@Composable
fun <T> SettingsChoiceRow(
    title: String,
    choices: List<Choice<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    subtitle: String = "",
    icon: ImageVector? = null,
    iconTint: Color = EnktelBlue,
) {
    var open by remember { mutableStateOf(false) }
    val current = choices.firstOrNull { it.value == selected }
    SettingsRowFrame({ open = !open }) {
        RowLeading(icon, iconTint)
        RowText(title, subtitle)
        Spacer(Modifier.width(10.dp))
        Text(
            current?.label.orEmpty(),
            style = EnktelType.label,
            color = EnktelBlue,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 170.dp),
        )
        Spacer(Modifier.width(4.dp))
        Icon(
            if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            contentDescription = null,
            tint = EnktelTextFaint,
            modifier = Modifier.size(22.dp),
        )
    }
    AnimatedVisibility(visible = open) {
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp)) {
            choices.forEach { c ->
                val isOn = c.value == selected
                val shape = EnktelRadius.shapeMd
                Surface(
                    onClick = { onSelect(c.value); open = false },
                    modifier = Modifier.fillMaxWidth().tapClick { onSelect(c.value); open = false },
                    shape = ClickableSurfaceDefaults.shape(shape),
                    colors = RowFocus.colors(
                        container = if (isOn) EnktelBlue.copy(alpha = 0.12f) else Color.Transparent,
                    ),
                    border = RowFocus.border(shape),
                    scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
                ) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                c.label,
                                style = EnktelType.body,
                                fontWeight = if (isOn) FontWeight.Bold else FontWeight.Medium,
                                color = EnktelText,
                            )
                            if (c.detail.isNotBlank()) {
                                Text(c.detail, style = EnktelType.caption, color = EnktelTextDim)
                            }
                        }
                        if (isOn) {
                            Icon(Icons.Rounded.Check, contentDescription = null, tint = EnktelBlue, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
    }
}

/** Free text under a group of settings: the one place a longer explanation still belongs. */
@Composable
fun SettingsNote(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = EnktelType.caption,
        color = EnktelTextFaint,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/** A bordered panel for things that are not settings rows but live among them: a text field and its Save. */
@Composable
fun SettingsPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

/**
 * A titled action on a details page: a round button with its name under it.
 *
 * Film and series pages had a wrap of six pill buttons ("Favorite",
 * "Watchlist", "Download", "Share", "IMDb ↗", "🎬 Trailer") that took two or
 * three lines on a phone and looked the same as Play. Now Play is the one
 * large button and these sit in a single row under it, the way the
 * streaming apps people know lay out a title.
 */
@Composable
fun EnkActionTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
) {
    Column(
        modifier.widthIn(min = 56.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        EnkIconButton(
            icon,
            contentDescription = label,
            onClick = onClick,
            size = 48.dp,
            tint = if (active) EnktelBlue else EnktelText,
            container = if (active) EnktelBlue.copy(alpha = 0.18f) else EnktelSurfaceHigh,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            label,
            style = EnktelType.caption,
            color = if (active) EnktelBlue else EnktelTextDim,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
