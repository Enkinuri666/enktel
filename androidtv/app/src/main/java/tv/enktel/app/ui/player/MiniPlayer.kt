package tv.enktel.app.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import kotlinx.coroutines.delay
import tv.enktel.app.player.PlaybackSession
import tv.enktel.app.ui.theme.EnktelBlue
import tv.enktel.app.ui.theme.EnktelLive
import tv.enktel.app.ui.theme.EnktelSurfaceHigh
import tv.enktel.app.ui.theme.EnktelTextDim

/** Where the dock sits. Persisted so it stays put across sessions. */
enum class DockCorner { TOP_START, TOP_END, BOTTOM_START, BOTTOM_END }

/**
 * Which side and end of the screen a [DockCorner] means, and how wide the
 * window is — the arithmetic the host needs to reserve the dock's column.
 *
 * Pure, and separate from the composable, because the host in `MainNav` has
 * to lay out the same window the composable draws. Two places computing a
 * width from a size step is exactly how they drift apart.
 */
object DockPlacement {

    fun atStart(corner: DockCorner): Boolean =
        corner == DockCorner.TOP_START || corner == DockCorner.BOTTOM_START

    fun atBottom(corner: DockCorner): Boolean =
        corner == DockCorner.BOTTOM_START || corner == DockCorner.BOTTOM_END

    /**
     * Sized against the shortest edge so the window is a consistent fraction
     * of the display rather than a fixed dp that swamps a phone in portrait
     * and vanishes on a 55" panel.
     *
     * Clamped at both ends: below 150 dp the transport row cannot be read,
     * and above 420 dp the window starts eating the screen it is meant to sit
     * beside — which matters more now that it takes real space rather than
     * floating over it.
     */
    fun widthDp(sizeStep: Int, shortestDp: Float): Float = when (sizeStep) {
        0 -> shortestDp * 0.34f
        2 -> shortestDp * 0.62f
        else -> shortestDp * 0.46f
    }.coerceIn(150f, 420f)
}

/**
 * The docked mini window: playback that keeps going while the user browses
 * downloads, the guide, Movies, the Sports Hub — anything.
 *
 * Hosted in `MainNav`, beside the shell rather than inside any screen. It has
 * to survive the NavHost swapping destinations, which is the entire point of
 * the feature, and a composable that lives inside a destination cannot do
 * that.
 *
 * ### Beside the screen, not on top of it
 *
 * > Make the player be embedded into the screen instead of displaying over it
 *
 * It used to be an overlay: `Modifier.align(corner)` inside a Box stacked on
 * the shell, floating above whatever was underneath. On a television that put
 * a video window over live content — on Discover it covered the end of the
 * mood chips, so the last genre could not be read or reached, and it crowded
 * the Surprise me button. Nothing below it could know it was there, so no
 * screen could lay itself out around it, and every screen would have had to.
 *
 * It now takes a column of real width in `MainNav`, and the shell is measured
 * against what is left. Nothing is covered because nothing overlaps, and no
 * screen needs to know the dock exists. [corner] still chooses the side and
 * whether the window sits at the top or the bottom of that column; the host
 * places it, so this composable no longer positions itself.
 *
 * ### Touch vs. D-pad
 *
 * On phones the window is a direct-manipulation object: tap the video to go
 * fullscreen, drag it to whichever corner is least in the way, and use the
 * inline transport row. On TV there is no pointer, and a floating overlay that
 * competes for D-pad focus with the grid behind it makes both harder to use —
 * so the TV build renders the window as a non-focusable picture and drives it
 * from the nav rail's "Now playing" entry and the remote's media keys, which
 * `MainActivity.dispatchKeyEvent` already routes to the active player.
 */
@UnstableApi
@Composable
fun MiniPlayer(
    session: PlaybackSession,
    now: PlaybackSession.NowPlaying,
    /** True on phone/tablet builds — enables touch affordances. */
    interactive: Boolean,
    /** 0..2 — small / medium / large. */
    sizeStep: Int,
    corner: DockCorner,
    onCornerChange: (DockCorner) -> Unit,
    onExpand: () -> Unit,
    onClose: () -> Unit,
) {
    val engine = session.engineOrNull() ?: return
    // Sized against the shortest edge so the window is a consistent fraction of
    // the display rather than a fixed dp that swamps a phone in portrait and
    // vanishes on a 55" panel.
    //
    // The shortest edge of the *window*, which in split-screen is not the
    // shortest edge of the display: Configuration reported the whole screen,
    // so a docked player in a half-height pane was sized for the full one and
    // hung off the bottom of it. See ScreenShape.
    val shape = tv.enktel.app.ui.components.rememberScreenShape()
    // ScreenShape measures in whole dp, so this is an Int; DockPlacement takes
    // the fraction of it and returns a Float.
    val shortestDp = minOf(shape.widthDp, shape.heightDp).toFloat()
    val widthDp = DockPlacement.widthDp(sizeStep, shortestDp).dp

    var playing by remember { mutableStateOf(true) }
    var progress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(engine) {
        while (true) {
            playing = engine.player.isPlaying
            val dur = engine.player.duration
            progress = if (dur > 0) {
                (engine.player.currentPosition.toFloat() / dur).coerceIn(0f, 1f)
            } else 0f
            delay(500)
        }
    }

    // Controls fade out so the window settles into being a picture, and come
    // back on touch. On TV they never show — there's nothing to touch them with.
    var controlsVisible by remember { mutableStateOf(interactive) }
    LaunchedEffect(controlsVisible) {
        if (controlsVisible && interactive) {
            delay(4000)
            controlsVisible = false
        }
    }
    val controlsAlpha by animateFloatAsState(
        targetValue = if (controlsVisible) 1f else 0f,
        animationSpec = tween(180),
        label = "mini-controls",
    )

    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }

    val atBottom = DockPlacement.atBottom(corner)

    Column(
        Modifier
            .width(widthDp)
            .clip(RoundedCornerShape(12.dp))
            .background(EnktelSurfaceHigh)
            .border(1.dp, Color.White.copy(0.14f), RoundedCornerShape(12.dp))
            .then(
                if (!interactive) Modifier else Modifier.pointerInput(corner) {
                    detectDragGestures(
                        onDragEnd = {
                            // Snap to whichever corner the gesture pushed toward
                            // rather than leaving the window mid-air: a free
                            // position would need clamping against every screen
                            // size and inset, and corners are what people
                            // actually want anyway.
                            val horizontal = when {
                                dragX > 60f -> true
                                dragX < -60f -> false
                                else -> corner == DockCorner.TOP_END || corner == DockCorner.BOTTOM_END
                            }
                            val vertical = when {
                                dragY > 60f -> true
                                dragY < -60f -> false
                                else -> atBottom
                            }
                            onCornerChange(
                                when {
                                    vertical && horizontal -> DockCorner.BOTTOM_END
                                    vertical -> DockCorner.BOTTOM_START
                                    horizontal -> DockCorner.TOP_END
                                    else -> DockCorner.TOP_START
                                }
                            )
                            dragX = 0f; dragY = 0f
                        },
                    ) { change, drag ->
                        change.consume()
                        dragX += drag.x
                        dragY += drag.y
                    }
                }
            ),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .background(Color.Black)
                .then(
                    if (!interactive) Modifier else Modifier.pointerInput(Unit) {
                        detectTapGestures(
                            onTap = {
                                if (controlsVisible) onExpand() else controlsVisible = true
                            },
                            onDoubleTap = { onExpand() },
                        )
                    }
                ),
        ) {
            // The mini window is the one host that genuinely moves: it snaps
            // between the four corners, the whole card is clipped to a 12 dp
            // rounded rectangle, and it draws over whatever screen is
            // underneath. A SurfaceView is a separate window layer punched
            // through the view hierarchy — it ignores the parent's clip and
            // z-order, so it would show square corners and could surface above
            // the controls row. TEXTURE_VIEW is the only correct choice here,
            // and the window is small, so the texture round-trip is cheap.
            //
            // keepContentOnReset mirrors setKeepContentOnPlayerReset(true) on
            // the PlayerView this replaces: docking happens across a screen
            // change, and without it the window flashes black each time the
            // engine re-prepares.
            ContentFrame(
                player = engine.player,
                surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
                contentScale = ContentScale.Fit,
                keepContentOnReset = true,
                modifier = Modifier.fillMaxSize(),
            )

            if (now.kind == PlaybackSession.Kind.LIVE) {
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(EnktelLive)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        "● LIVE", color = Color.White, fontSize = 8.sp, fontWeight = FontWeight.Black,
                    )
                }
            } else if (progress > 0f) {
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(Color.White.copy(0.18f)),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(progress)
                            .height(2.dp)
                            .background(EnktelBlue),
                    )
                }
            }

            if (interactive && controlsAlpha > 0.01f) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .alpha(controlsAlpha)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(0.5f), Color.Transparent, Color.Black.copy(0.35f)),
                            ),
                        ),
                ) {
                    MiniIconButton("✕", Modifier.align(Alignment.TopEnd).padding(4.dp), onClose)
                    MiniIconButton(
                        if (playing) "❚❚" else "▶",
                        Modifier.align(Alignment.Center),
                    ) {
                        if (engine.player.isPlaying) engine.player.pause() else engine.player.play()
                        playing = !playing
                        controlsVisible = true
                    }
                    MiniIconButton("⛶", Modifier.align(Alignment.BottomEnd).padding(4.dp), onExpand)
                }
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    now.title,
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (now.subtitle.isNotBlank()) {
                    Text(
                        now.subtitle,
                        color = EnktelTextDim,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!interactive) {
                // TV has no tap target here, so say where the controls are
                // instead of drawing buttons the remote can't reach.
                tv.enktel.app.ui.components.GlyphText(
                    "▶ in menu",
                    color = EnktelBlue,
                    style = tv.enktel.app.ui.theme.EnktelType.overline.copy(letterSpacing = 0.2.sp),
                )
            }
        }
    }
}

@Composable
private fun MiniIconButton(glyph: String, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .size(30.dp)
            .clip(RoundedCornerShape(percent = 50))
            .background(Color.Black.copy(0.55f))
            .pointerInput(glyph) { detectTapGestures { onClick() } },
        contentAlignment = Alignment.Center,
    ) {
        tv.enktel.app.ui.components.GlyphIcon(glyph, tint = Color.White, size = 16.dp)
    }
}

/**
 * Space the phone's mini bar takes at the foot of the content, gap included.
 *
 * The bar is part of the layout, not laid over it (the same rule as the
 * column above), so the scaffold adds this to the content's bottom padding
 * and the last row of every screen scrolls clear of it.
 */
val MiniBarReserve = 76.dp

/**
 * The docked player on a phone held upright: a bar across the bottom, above
 * the tabs.
 *
 * > Fix pip docked player, it looks terrible and designed extremely poorly
 *
 * On a phone in portrait the side column [MiniPlayer] uses on a television
 * is the wrong shape. A screen 400 dp wide gave half its width to a 16:9
 * window, so every screen was squeezed into the other half and the column
 * under the window was an empty strip of black the full height of the phone.
 * A column suits a wide screen, where there is width to spare; a portrait
 * phone has height to spare, so the player takes a short strip of height
 * instead, the way music and video apps do it: picture on the left, what is
 * playing beside it, play/pause and close on the right, and a tap anywhere
 * else to go full screen.
 */
@UnstableApi
@Composable
fun MiniPlayerBar(
    session: PlaybackSession,
    now: PlaybackSession.NowPlaying,
    onExpand: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val engine = session.engineOrNull() ?: return
    var playing by remember { mutableStateOf(true) }
    var progress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(engine) {
        while (true) {
            playing = engine.player.isPlaying
            val dur = engine.player.duration
            progress = if (dur > 0) {
                (engine.player.currentPosition.toFloat() / dur).coerceIn(0f, 1f)
            } else 0f
            delay(500)
        }
    }
    MiniBarContent(
        title = now.title,
        subtitle = now.subtitle,
        live = now.kind == PlaybackSession.Kind.LIVE,
        playing = playing,
        progress = progress,
        onToggle = {
            if (engine.player.isPlaying) engine.player.pause() else engine.player.play()
            playing = !playing
        },
        onExpand = onExpand,
        onClose = onClose,
        modifier = modifier,
    ) {
        // TEXTURE_VIEW for the same reason as the window above: the picture
        // sits inside a rounded clip, which a SurfaceView ignores.
        ContentFrame(
            player = engine.player,
            surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
            contentScale = ContentScale.Fit,
            keepContentOnReset = true,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * The bar itself, with the picture passed in, so the screenshot harness can
 * draw it without a player.
 */
@Composable
fun MiniBarContent(
    title: String,
    subtitle: String,
    live: Boolean,
    playing: Boolean,
    progress: Float,
    onToggle: () -> Unit,
    onExpand: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    picture: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)
            .height(64.dp)
            .clip(shape)
            .background(EnktelSurfaceHigh)
            .border(1.dp, Color.White.copy(0.10f), shape)
            .pointerInput(Unit) {
                // A swipe down puts it away, as it does in every app that has
                // one of these; a tap anywhere not on a button opens it.
                var dy = 0f
                detectDragGestures(
                    onDragStart = { dy = 0f },
                    onDragEnd = { if (dy > 90f) onClose() },
                ) { change, drag -> change.consume(); dy += drag.y }
            }
            .pointerInput(Unit) { detectTapGestures { onExpand() } },
    ) {
        Row(
            Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .aspectRatio(16f / 9f)
                    .background(Color.Black),
            ) {
                picture()
                if (live) {
                    Box(
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(5.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(EnktelLive)
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    ) {
                        Text("LIVE", color = Color.White, fontSize = 8.sp, fontWeight = FontWeight.Black)
                    }
                }
            }
            Column(
                Modifier
                    .weight(1f)
                    .padding(start = 12.dp, end = 4.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    title,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle.ifBlank { if (live) "Live TV" else "Now playing" },
                    color = EnktelTextDim,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BarButton(if (playing) "❚❚" else "▶", if (playing) "Pause" else "Play", onToggle)
            BarButton("✕", "Close player", onClose)
            Spacer(Modifier.width(4.dp))
        }
        if (!live && progress > 0f) {
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(Color.White.copy(0.12f)),
            ) {
                Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(EnktelBlue))
            }
        }
    }
}

@Composable
private fun BarButton(glyph: String, label: String, onClick: () -> Unit) {
    // 48 dp: the smallest target a thumb hits reliably. The old window's
    // 30 dp circles over the picture were easy to miss and hid what was
    // playing.
    Box(
        Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(percent = 50))
            .semantics { contentDescription = label; role = Role.Button }
            .pointerInput(glyph) { detectTapGestures { onClick() } },
        contentAlignment = Alignment.Center,
    ) {
        tv.enktel.app.ui.components.GlyphIcon(glyph, tint = Color.White, size = 20.dp)
    }
}
