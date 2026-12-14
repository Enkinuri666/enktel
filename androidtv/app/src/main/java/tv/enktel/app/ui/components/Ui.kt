package tv.enktel.app.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Share
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import androidx.tv.material3.ClickableSurfaceDefaults
import coil3.compose.AsyncImage
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import tv.enktel.app.data.uniqueBy
import tv.enktel.app.ui.theme.EnktelBlue
import tv.enktel.app.ui.theme.EnktelBrandGradient
import tv.enktel.app.ui.theme.EnktelBorder
import tv.enktel.app.ui.theme.EnktelFocusGlow
import tv.enktel.app.ui.theme.EnktelFocusGlowRadius
import tv.enktel.app.ui.theme.EnktelFocusRingWidth
import tv.enktel.app.ui.theme.EnktelFocusScale
import tv.enktel.app.ui.theme.EnktelRadius
import tv.enktel.app.ui.theme.EnktelSurface
import tv.enktel.app.ui.theme.EnktelSurfaceHigh
import tv.enktel.app.ui.theme.EnktelText
import tv.enktel.app.ui.theme.EnktelTextDim
import tv.enktel.app.ui.theme.EnktelTextFaint
import tv.enktel.app.ui.theme.EnktelTextOnArt
import tv.enktel.app.ui.theme.EnktelTextOnArtDim
import tv.enktel.app.ui.theme.EnktelType
import tv.enktel.app.ui.theme.inkOn

/**
 * TV-material surfaces only react to DPAD select; on touchscreens (phones, tablets,
 * touch-enabled boxes) taps land nowhere. Attach this alongside Surface(onClick) so
 * both input methods work.
 */
@Composable
fun Modifier.tapClick(onClick: () -> Unit): Modifier {
    // Touch gets a tick, the way the D-pad already gets an earcon.
    //
    // The TV path has NavSounds on every focus move and selection; the touch
    // path had nothing at all — no ripple through this modifier, and no
    // haptic — so on a phone the entire app confirmed a press only by whatever
    // happened next. On a slow panel fetch that is a second of silence after a
    // tap, which reads as a missed press and gets tapped again.
    //
    // ContextClick rather than LongPress: it is the lightest tick in the set,
    // appropriate for a confirmation rather than an alert, and it is the one
    // that stays pleasant when a user is moving quickly through a grid.
    val haptics = LocalHapticFeedback.current
    return pointerInput(Unit) {
        detectTapGestures(
            onTap = {
                runCatching { haptics.performHapticFeedback(HapticFeedbackType.ContextClick) }
                onClick()
            },
        )
    }
}

/**
 * The app's button.
 *
 * A label, optionally led by an icon. If [text] itself begins with a
 * pictograph — `"▶ Play"`, `"⬇ Download"` — it is drawn as the matching vector
 * rather than as a character; see [Glyphs] for why. An explicit [icon] wins.
 *
 * [accent] is the old two-state flag and still works: it selects
 * [ButtonKind.Tonal], which is what "this is on" and "this is the chosen one"
 * should look like. A real call to action should say [ButtonKind.Primary].
 */
@Composable
fun FocusButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    icon: ImageVector? = null,
    kind: ButtonKind = if (accent) ButtonKind.Tonal else ButtonKind.Neutral,
) {
    val parts = remember(text) { Glyphs.split(text) }
    ControlSurface(onClick, kind, modifier) {
        ControlContent(
            icon = icon ?: parts.mark?.icon,
            label = parts.text,
            // Only an icon standing alone needs describing; beside a label it
            // would be read out twice.
            iconDescription = if (parts.text.isEmpty()) parts.mark?.name else null,
            centred = kind == ButtonKind.Primary,
        )
    }
}

/**
 * A [FocusButton] whose face is a drawn icon rather than a character.
 *
 * [label] is optional: with one this is a labelled button, without one it is a
 * square. The icon is never the only thing describing the action —
 * [contentDescription] carries it for a screen reader, and unlabelled buttons
 * are the ones whose meaning is already carried by position.
 */
@Composable
fun FocusIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    accent: Boolean = false,
    kind: ButtonKind = if (accent) ButtonKind.Tonal else ButtonKind.Neutral,
) {
    ControlSurface(onClick, kind, modifier) {
        ControlContent(
            icon = icon,
            label = label.orEmpty(),
            iconDescription = if (label == null) contentDescription else null,
            centred = kind == ButtonKind.Primary,
        )
    }
}

/**
 * Pill chip for filter rows: categories, genres, decades, languages.
 *
 * Sits lower than [FocusButton] — a chip narrows what you are looking at, a
 * button does something. Selected is a tint and an outline; focused is the
 * solid accent, with the label in [inkOn] that accent so it stays readable on
 * every theme.
 *
 * [accent] is for the handful of places colour means something (live, kids,
 * a sport). A filter row that is merely *another* filter row should not pick
 * its own colour: Movies had purple genres above green years above blue
 * categories, three colours saying one thing.
 */
@Composable
fun GlassChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = EnktelBlue,
    icon: ImageVector? = null,
) {
    val parts = remember(text) { Glyphs.split(text) }
    val drawn = icon ?: parts.mark?.icon
    val shape = EnktelRadius.shapePill
    Surface(
        onClick = onClick,
        modifier = modifier.tapClick(onClick),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) accent.copy(alpha = 0.22f) else EnktelText.copy(alpha = 0.06f),
            contentColor = if (selected) EnktelText else EnktelTextDim,
            focusedContainerColor = accent,
            focusedContentColor = inkOn(accent),
            pressedContainerColor = accent,
            pressedContentColor = inkOn(accent),
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = CONTROL_FOCUS_SCALE),
        border = ClickableSurfaceDefaults.border(
            border = androidx.tv.material3.Border(
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    if (selected) accent.copy(alpha = 0.75f) else EnktelText.copy(alpha = 0.10f),
                ),
                shape = shape,
            ),
            // Focused and selected both fill with the accent, so the ring is
            // the only thing left to say "and this one is also the chosen one".
            focusedBorder = if (selected) {
                androidx.tv.material3.Border(
                    border = androidx.compose.foundation.BorderStroke(2.dp, EnktelText),
                    shape = shape,
                )
            } else {
                androidx.tv.material3.Border.None
            },
        ),
    ) {
        Row(
            Modifier.height(34.dp).padding(start = if (drawn != null) 11.dp else 14.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (drawn != null) {
                Icon(
                    drawn,
                    contentDescription = if (parts.text.isEmpty()) parts.mark?.name else null,
                    modifier = Modifier.size(15.dp),
                )
            }
            if (parts.text.isNotEmpty()) {
                Text(
                    parts.text,
                    style = EnktelType.caption,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Small uppercase heading used above chip rows. */
@Composable
fun ChipRowLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        color = EnktelTextDim,
        style = EnktelType.overline,
        modifier = modifier,
    )
}

/**
 * The app's text input.
 *
 * ## What changed, and why
 *
 * This used to be a caption with an empty slab under it. With nothing typed —
 * which is how every search box in the app spends most of its life — the
 * control was a dark rectangle the full width of the screen with no mark on
 * it, and the only clue to what it was sat *outside* it, in dim 12 sp. On the
 * Live TV grid it read as a banner that had failed to load.
 *
 * The prompt now lives inside the field, where the text will go, behind an
 * icon that says what kind of field it is. That is the idiom every search box
 * on every platform uses, so nobody has to work out that it is one.
 *
 * [labelAbove] keeps the old arrangement for the one case that wants it: a
 * form. On the sign-in screen "Username" and "Password" have to stay readable
 * after the field is filled, or a mistyped entry cannot be checked against
 * what it was supposed to be.
 *
 * A pictograph at the front of [label] (`"🔍 Search titles…"`) becomes the
 * leading icon. See [Glyphs].
 */
@Composable
fun TvTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    password: Boolean = false,
    leadingIcon: ImageVector? = null,
    labelAbove: Boolean = false,
) {
    var focused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val isMobile = tv.enktel.app.BuildConfig.FLAVOR == "mobile"
    val parts = remember(label) { Glyphs.split(label) }
    val icon = leadingIcon ?: parts.mark?.icon
    val prompt = parts.text

    // Focus alone must not open the keyboard.
    //
    // Compose raises the IME the moment a BasicTextField gains focus. On a TV
    // the app moves focus *programmatically* — every screen asks for focus on
    // mount so the D-pad has somewhere to start — and on any screen whose
    // first focusable is a search box that meant the keyboard appeared by
    // itself, on top of whatever was playing. Setting windowSoftInputMode in
    // the manifest did not fix it, because the window flag governs the
    // activity's initial state, not an IME raised later by a focus change.
    //
    // So on TV the field is read-only until the user presses Select on it,
    // which is how every set-top box behaves: focus highlights, OK opens the
    // keyboard, Back closes it. On touch, focus only ever comes *from* a tap,
    // so the tap is the intent and the keyboard opens as usual.
    var typing by remember { mutableStateOf(false) }
    val editable = isMobile || typing
    LaunchedEffect(typing) { if (typing) keyboard?.show() else keyboard?.hide() }
    LaunchedEffect(focused) { if (!focused) typing = false }

    val shape = EnktelRadius.shapeMd
    val textStyle = EnktelType.body.copy(color = EnktelText, fontSize = 15.sp, lineHeight = 20.sp)

    Column(modifier.fillMaxWidth()) {
        if (labelAbove) {
            Text(prompt, color = EnktelTextDim, style = EnktelType.caption)
            Spacer(Modifier.height(6.dp))
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            readOnly = !editable,
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            textStyle = textStyle,
            cursorBrush = SolidColor(EnktelBlue),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(
                onNext = { focusManager.moveFocus(FocusDirection.Down) },
                onDone = { focusManager.moveFocus(FocusDirection.Down) },
            ),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused }
                // BasicTextField consumes DPAD on TV, trapping focus after text entry —
                // hand vertical presses back to the focus system explicitly.
                .onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (ev.key.nativeKeyCode) {
                        // Select opens the keyboard; Back closes it and hands
                        // the D-pad back to the screen rather than exiting.
                        AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                        AndroidKeyEvent.KEYCODE_ENTER,
                        AndroidKeyEvent.KEYCODE_NUMPAD_ENTER ->
                            if (!typing) { typing = true; true } else false
                        AndroidKeyEvent.KEYCODE_BACK ->
                            if (typing) { typing = false; true } else false
                        AndroidKeyEvent.KEYCODE_DPAD_DOWN -> { focusManager.moveFocus(FocusDirection.Down); true }
                        AndroidKeyEvent.KEYCODE_DPAD_UP -> { focusManager.moveFocus(FocusDirection.Up); true }
                        else -> false
                    }
                }
                .background(EnktelSurfaceHigh, shape)
                // A hairline at rest so the field has an edge on the palettes
                // whose surface sits close to the page; the accent when it is
                // the thing the D-pad is on.
                .border(
                    if (focused) 2.dp else 1.dp,
                    if (focused) EnktelBlue else EnktelBorder,
                    shape,
                )
                .height(48.dp)
                .padding(horizontal = 14.dp),
            decorationBox = { field ->
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    if (icon != null) {
                        Icon(
                            icon,
                            contentDescription = null,
                            tint = if (focused) EnktelBlue else EnktelTextDim,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        // The prompt, until there is something to show instead.
                        // Not when the label is above: saying it twice is noise.
                        if (value.isEmpty() && !labelAbove) {
                            Text(
                                prompt,
                                style = textStyle,
                                color = EnktelTextFaint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        field()
                    }
                }
            },
        )
    }
}

/**
 * The poster card's artwork size, named because other rails have to match it.
 *
 * Discover sets a platform's brand tile to [PosterH] so the tile and the
 * posters beside it share a top and a bottom edge; when this was a bare 210
 * written in two files they drifted, and the tile floated in the middle of
 * the rail with no edge lining up anywhere.
 */
val PosterW = 150.dp
val PosterH = 210.dp

/** The same, for the landscape card [PosterCard] draws when `wide` is set. */
val PosterWideW = 240.dp
val PosterWideH = 135.dp

@Composable
fun PosterCard(
    title: String,
    imageUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String = "",
    wide: Boolean = false,
    /**
     * 1-based position in a ranked rail (Trending, Top Rated, Top Picks).
     * Non-zero draws the outlined numeral; 0 leaves the artwork alone.
     */
    rank: Int = 0,
    /**
     * How far through the title the viewer is, 0f..1f. Draws the resume bar
     * along the bottom edge. 0f draws nothing, which is what every card that
     * has never been played should pass.
     */
    progress: Float = 0f,
    /**
     * Text to sniff for a streaming-service or network brand — usually the
     * catalogue category the title came from. A match draws the platform's
     * badge on the artwork; anything unrecognised draws nothing.
     */
    platformHint: String = "",
) {
    val w = if (wide) PosterWideW else PosterW
    val h = if (wide) PosterWideH else PosterH
    var focused by remember { mutableStateOf(false) }
    // v1.28.0 — report focus + poster URL to the enclosing FocusedPosterState
    // (if provided), so the AmbilightGlow backdrop can crossfade to whichever
    // poster the user rests on. Null when no screen has installed the state,
    // so the modifier degrades to a no-op elsewhere in the app.
    val focusedPoster = LocalFocusedPoster.current

    // Depth. The card previously drew on a transparent container with only a
    // focus ring, so it sat perfectly flat against the background — the ring
    // told you where focus was, but nothing lifted off the page, which is what
    // made rails read as a grid of stickers rather than physical cards.
    //
    // Both the elevation and the lift are animated rather than switched. A
    // shadow that appears instantly reads as a rendering artefact; one that
    // grows over ~180 ms reads as the card rising to meet you. The easing is
    // deliberately asymmetric — quick to lift, slower to settle — because that
    // is how weight behaves.
    val elevation by animateDpAsState(
        targetValue = if (focused) 18.dp else 3.dp,
        animationSpec = tween(durationMillis = if (focused) 180 else 260),
        label = "posterElevation",
    )
    val lift by animateDpAsState(
        targetValue = if (focused) (-6).dp else 0.dp,
        animationSpec = tween(durationMillis = if (focused) 180 else 260),
        label = "posterLift",
    )

    Surface(
        onClick = { NavSounds.open(); onClick() },
        modifier = modifier
            .width(w)
            // Drawn, not laid out. An `offset` here moves the card's focus
            // rect as well as its picture, which makes the cards either side
            // of a focused one count as "below" it and leaves a D-pad
            // ping-ponging along the rail instead of reaching the next one.
            // See focusLift.
            .focusLift(lift)
            // NB: no .shadow() here. This is the misaligned "glowing box".
            //
            // tv-material applies focusedScale to the Surface's own graphics
            // layer. A .shadow() written on the modifier chain *outside* that
            // Surface is not inside the scaled layer, so on focus it kept
            // drawing at 100 % while the bordered card drew at 105–108 % — a
            // brand-tinted rectangle sitting visibly offset from the card it
            // was supposed to be lighting, growing more wrong the further from
            // the screen centre the card sat.
            //
            // This is the same fault that was found and fixed in NavRailItem;
            // the fix was never carried across to the posters, which is why the
            // misaligned box was still being reported after the rail was clean.
            // The glow now lives on the inner Box below, inside the scaled
            // layer, so it shares one set of bounds with the border.
            .tapClick { NavSounds.open(); onClick() }.onFocusChanged {
            val wasFocused = focused
            focused = it.isFocused
            if (!wasFocused && it.isFocused) NavSounds.click()
            focusedPoster?.report(it.isFocused, imageUrl)
        },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(16.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            focusedContainerColor = Color.Transparent,
        ),
        // v1.35.0 — ring width and scale come from the active palette's focus
        // tokens instead of being pinned here. Deep Space specifies a tighter
        // 2 dp ring at 1.05×; the older palettes keep the v1.30.0 4 dp / 1.08×
        // treatment via the token defaults, so nothing regresses for a user
        // who has picked one of them.
        scale = ClickableSurfaceDefaults.scale(focusedScale = EnktelFocusScale),
        border = ClickableSurfaceDefaults.border(
            // The focus ring is the most-seen element when navigating a rail
            // with a remote, so it carries the brand spectrum rather than a
            // flat accent — the identity reads on every poster you land on,
            // even under full artwork.
            focusedBorder = androidx.tv.material3.Border(
                border = androidx.compose.foundation.BorderStroke(
                    EnktelFocusRingWidth,
                    Brush.linearGradient(EnktelBrandGradient),
                ),
                shape = RoundedCornerShape(16.dp),
            ),
        ),
    ) {
        // Cinematic poster treatment: image fills the card, title/subtitle sit on a
        // bottom gradient scrim baked into the artwork (Netflix-style caption).
        Box(
            Modifier
                .width(w)
                .height(h)
                // Inside the scaled layer, so the glow tracks the card exactly.
                // `elevation` carries the resting depth and focus adds the
                // brand tint, which is what the two separate shadows used to do
                // between them — one of which was drawing at the wrong size.
                .shadow(
                    elevation = if (focused) EnktelFocusGlowRadius else elevation,
                    shape = RoundedCornerShape(16.dp),
                    clip = false,
                    ambientColor = Color.Black,
                    spotColor = if (focused) EnktelFocusGlow else Color.Black,
                )
                .clip(RoundedCornerShape(16.dp))
                .background(EnktelSurfaceHigh),
        ) {
            if (imageUrl.isNotBlank()) {
                // Posters used to pop in from a flat grey plate.
                //
                // Shimmer.kt has held a skeleton treatment since v1.19 and
                // nothing ever called it — `shimmer()` and `PosterSkeleton`
                // had zero call sites in the whole app. On a Fire TV Stick
                // fetching thirty posters over a domestic connection that is
                // the first two seconds of every rail: a wall of identical
                // dead rectangles, which is the single cheapest-looking
                // moment in the product.
                //
                // The animation is bounded by load state rather than run
                // unconditionally behind loaded art — an infinite transition
                // per card, thirty cards to a rail, is exactly the kind of
                // thing that costs frames on the hardware this has to run on.
                var loading by remember(imageUrl) { mutableStateOf(true) }
                if (loading) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .shimmer(
                                baseColor = EnktelSurfaceHigh,
                                highlightColor = EnktelBlue.copy(alpha = 0.10f),
                            ),
                    )
                }
                AsyncImage(
                    model = imageUrl,
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    onState = { loading = it is coil3.compose.AsyncImagePainter.State.Loading },
                )
            } else {
                Monogram(title)
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.55f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.88f),
                        )
                    ),
            )
            // Rank numeral, drawn over the art at the leading edge.
            //
            // The hero banner has said "#3 TOP 10" since v1.27 and the rails
            // that are literally ranked orderings — Trending, Top Rated, Top
            // Picks — said nothing, so their order carried no meaning a viewer
            // could see. Outlined rather than filled because a solid numeral
            // this large fights the artwork it sits on; a stroke reads as a
            // number laid over a poster instead of a number stamped into it.
            if (rank > 0) {
                Text(
                    "$rank",
                    style = TextStyle(
                        fontSize = if (wide) 44.sp else 54.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White.copy(alpha = 0.92f),
                        drawStyle = Stroke(width = 3f),
                    ),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 6.dp, top = 2.dp),
                )
            }
            // Platform badge. StreamingBadges has recognised eighty services
            // and networks since v1.22 and was wired into exactly one screen
            // (Manage Categories), so a catalogue full of "Netflix — Action"
            // rows rendered the brand nowhere a viewer would ever browse.
            if (platformHint.isNotBlank()) {
                PlatformBadgeFor(
                    platformHint,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                )
            }
            Column(Modifier.align(Alignment.BottomStart).padding(10.dp)) {
                Text(
                    title, fontSize = if (wide) 13.sp else 14.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, color = EnktelTextOnArt,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        subtitle, style = EnktelType.caption, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, color = EnktelTextOnArtDim,
                    )
                }
            }
            // Resume bar, flush to the bottom edge.
            //
            // Continue Watching encoded progress as " · 45%" appended to the
            // subtitle at 11 sp — a figure nobody reads from a sofa, on the one
            // rail whose entire purpose is "how far through am I". The bar is
            // the idiom every streaming service uses because it answers the
            // question pre-attentively, without the viewer parsing anything.
            if (progress > 0f) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(Color.Black.copy(alpha = 0.55f)),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(progress.coerceIn(0f, 1f))
                            .height(4.dp)
                            .background(
                                Brush.horizontalGradient(EnktelBrandGradient),
                            ),
                    )
                }
            }
        }
    }
}

/** Small circular/rounded thumbnail with a text-initial fallback, used for compact list rows (e.g. DVR manager). */
@Composable
fun ThumbBox(label: String, imageUrl: String, modifier: Modifier = Modifier, size: androidx.compose.ui.unit.Dp = 56.dp) {
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(8.dp))
            .background(EnktelSurfaceHigh),
        contentAlignment = Alignment.Center,
    ) {
        if (imageUrl.isNotBlank()) {
            AsyncImage(
                model = imageUrl,
                contentDescription = label,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(4.dp),
            )
        } else {
            Monogram(label)
        }
    }
}

/** DPAD/touch-friendly confirmation overlay, consistent with the app's existing full-screen dialog pattern. */
@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String = "Confirm",
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val first = rememberModalFocus(onDismiss)
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(0.65f)).tapClick(onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            onClick = {},
            modifier = Modifier.padding(horizontal = 24.dp).widthIn(max = 420.dp).fillMaxWidth().modalFocusTrap(),
            shape = ClickableSurfaceDefaults.shape(EnktelRadius.shapeXl),
            colors = ClickableSurfaceDefaults.colors(
                containerColor = EnktelSurface,
                contentColor = EnktelText,
                focusedContainerColor = EnktelSurface,
                focusedContentColor = EnktelText,
            ),
            // The card is a Surface only so a tap inside it is swallowed
            // rather than dismissing. It must not swell when focus crosses it.
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
            border = ClickableSurfaceDefaults.border(
                border = androidx.tv.material3.Border(
                    androidx.compose.foundation.BorderStroke(1.dp, EnktelBorder),
                    shape = EnktelRadius.shapeXl,
                ),
                focusedBorder = androidx.tv.material3.Border(
                    androidx.compose.foundation.BorderStroke(1.dp, EnktelBorder),
                    shape = EnktelRadius.shapeXl,
                ),
            ),
        ) {
            Column(Modifier.padding(24.dp)) {
                Text(title, style = EnktelType.title, color = EnktelText)
                Spacer(Modifier.height(8.dp))
                Text(message, style = EnktelType.body, color = EnktelTextDim)
                Spacer(Modifier.height(22.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FocusButton(confirmLabel, kind = ButtonKind.Primary, onClick = onConfirm)
                    // Focus starts on Cancel: a confirmation is often a delete,
                    // and a second OK press should not be the thing that does it.
                    FocusButton(
                        "Cancel", kind = ButtonKind.Ghost, onClick = onDismiss,
                        modifier = Modifier.focusRequester(first),
                    )
                }
            }
        }
    }
}

@Composable
fun <T> ContentRail(
    title: String,
    items: List<T>,
    key: (T) -> Any,
    modifier: Modifier = Modifier,
    accent: Color = EnktelBlue,
    subtitle: String = "",
    itemContent: @Composable (T) -> Unit,
) = ContentRailIndexed(title, items, key, modifier, accent, subtitle) { _, item ->
    itemContent(item)
}

/**
 * [ContentRail] where the item builder is handed its position, so a rail that
 * *is* an ordering — Trending, Top Rated, Top Picks — can pass the rank down
 * to [PosterCard] and have the numeral drawn on the artwork.
 *
 * This exists as a second entry point rather than a changed signature because
 * `ContentRail` has around thirty call sites and only three of them are ranked.
 */
@Composable
fun <T> ContentRailIndexed(
    title: String,
    items: List<T>,
    key: (T) -> Any,
    modifier: Modifier = Modifier,
    accent: Color = EnktelBlue,
    subtitle: String = "",
    itemContent: @Composable (Int, T) -> Unit,
) {
    if (items.isEmpty()) return
    // Every rail in the app comes through here, so this is where a repeated
    // key is made impossible rather than at thirty call sites — see uniqueBy
    // for what a repeated key does to a screen. `key` is deliberately not a
    // remember key: it is a new lambda on every call and always means the
    // same thing for a given rail.
    @Suppress("NAME_SHADOWING")
    val items = remember(items) { items.uniqueBy(key) }
    // focusGroup() is what makes DOWN work on this screen.
    //
    // Without it, every card in every rail is a flat peer in one focus
    // search. Compose then picks the best candidate in the requested
    // direction by geometry — and because a rail is far wider than it is
    // tall, a card down-and-to-the-side routinely scores better than the one
    // directly below. The visible result is a DOWN press that moves
    // sideways, which is exactly what it looked like. Holding DOWN
    // eventually escaped only because the repeat drove the list to scroll and
    // compose a fresh rail.
    //
    // Grouping makes the rail a single stop: the parent search sees one
    // target per rail and steps between them vertically. focusRestorer() then
    // returns to the card you were last on when you come back up, instead of
    // snapping to the start of the row.
    // 48 dp was hard-coded here and in the row below, which is a television's
    // overscan margin and a third of a 411 dp handset. Every rail in the app
    // sat that far in on a phone while the screen headings above them moved to
    // a phone gutter, so the two stopped lining up. ScreenShape knows which
    // viewport this is; on the ten-foot build it still answers with the
    // overscan-safe figure, so nothing changes on a television.
    val gutter = rememberScreenShape().padH

    Column(modifier.fillMaxWidth().focusGroup()) {
        // One heading for every rail. The count used to sit at the far right
        // edge of the screen, a full width away from the title it belonged
        // to; SectionHeader keeps it beside the words.
        SectionHeader(
            title = title,
            count = items.size,
            note = subtitle,
            accent = accent,
            modifier = Modifier.padding(start = gutter, end = gutter, bottom = 4.dp, top = 4.dp),
        )
        LazyRow(
            modifier = Modifier.focusRestorer(),
            // Vertical padding is load-bearing, not decoration: a focused card
            // lifts 6 dp and casts an 18 dp shadow, and a LazyRow clips to its
            // own bounds — without headroom the glow is sliced off flat along
            // the rail edge, which looks worse than having no shadow at all.
            contentPadding = PaddingValues(horizontal = gutter, vertical = 14.dp),
            // 14 dp was tight once cards gained a cast shadow; neighbouring
            // shadows overlapped and the row read as one mass rather than
            // separate cards.
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            itemsIndexed(items, key = { _, item -> key(item) }) { i, item -> itemContent(i, item) }
        }
    }
}

@Composable
fun Badge(text: String, color: Color = EnktelBlue) {
    Box(
        Modifier
            .background(color.copy(alpha = 0.2f), RoundedCornerShape(4.dp))
            .border(1.dp, color.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        // "⏪ 20:15" and "🔊 Channel 7" are badges that led with a character.
        GlyphText(text, style = EnktelType.overline, color = color, maxLines = 1)
    }
}

@Composable
fun ProgressBarThin(fraction: Float, modifier: Modifier = Modifier) {
    Box(
        modifier
            .height(4.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(Color.White.copy(alpha = 0.2f)),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Transparent),
        )
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(4.dp)
                .background(Brush.horizontalGradient(EnktelBrandGradient)),
        )
    }
}

/**
 * What a screen shows when it has nothing to show, or is still finding out.
 *
 * It was one line of bold dim text set dead centre, at whatever width the
 * sentence came to — so a long one ran edge to edge across a television and
 * a short one was a caption floating in a black screen. An empty Watchlist
 * and a failed load looked identical, and neither looked intended.
 *
 * Now a measure a person can read (about 60 characters), centred, and — when
 * the caller says what kind of emptiness this is — the icon of the thing that
 * would have been here. "No recordings yet" under a recorder icon reads as a
 * place where recordings will go. The same words alone read as a fault.
 */
@Composable
fun CenterMessage(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 440.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (icon != null) {
                Box(
                    Modifier
                        .size(60.dp)
                        .clip(CircleShape)
                        .background(EnktelSurfaceHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, contentDescription = null, tint = EnktelTextDim, modifier = Modifier.size(28.dp))
                }
                Spacer(Modifier.height(16.dp))
            }
            Text(
                text,
                color = EnktelTextDim,
                style = EnktelType.body.copy(fontSize = 15.sp, lineHeight = 22.sp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = EnktelType.headline, color = EnktelText, modifier = modifier)
}

@Composable
fun PinDialog(
    title: String,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    val first = rememberModalFocus(onDismiss)
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .padding(horizontal = 24.dp)
                .widthIn(max = 340.dp)
                .fillMaxWidth()
                .modalFocusTrap()
                .background(EnktelSurface, EnktelRadius.shapeXl)
                .border(1.dp, EnktelBorder, EnktelRadius.shapeXl)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(title, color = EnktelText, style = EnktelType.title)
            TvTextField(
                pin, { pin = it.filter(Char::isDigit).take(8) }, "PIN",
                modifier = Modifier.focusRequester(first),
                password = true,
                leadingIcon = androidx.compose.material.icons.Icons.Rounded.Lock,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FocusButton("Unlock", kind = ButtonKind.Primary, onClick = { onSubmit(pin) })
                FocusButton("Cancel", kind = ButtonKind.Ghost, onClick = onDismiss)
            }
        }
    }
}

@Composable
fun KeyValue(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, color = EnktelTextDim, style = EnktelType.caption, modifier = Modifier.width(140.dp))
        Text(value, color = EnktelText, style = EnktelType.caption)
    }
}

/**
 * Hands a link to whatever the device shares with.
 *
 * The link is the https one rather than the `enktel://` scheme, because that
 * is the half that survives a messaging app: a chat client linkifies an http(s)
 * URL and leaves a custom scheme as plain text, so a friend without the app
 * gets a web page instead of a dead tap. Android's app-links filter claims it
 * back for EnkTel when it is installed.
 *
 * Silent when nothing on the device can share — a bare Fire TV Stick has no
 * share target at all, and a button that reports failure it cannot fix is
 * worse than one that just isn't there.
 */
/**
 * Fires the system share sheet for [target]. Returns false when the device has
 * nothing to share with, so the caller can fall back.
 *
 * The link is the https one rather than the `enktel://` scheme, because that is
 * the half that survives a messaging app: a chat client linkifies an http(s)
 * URL and leaves a custom scheme as plain text, so a friend without the app
 * installed gets a web page instead of a dead tap. Android's app-links filter
 * claims it back for EnkTel when it is installed.
 */
fun shareTarget(context: android.content.Context, target: tv.enktel.app.DeepLink.Target): Boolean {
    val url = tv.enktel.app.DeepLink.shareUrl(target)
    val text = if (target.name.isBlank()) url else "${target.name}\n$url"
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(android.content.Intent.EXTRA_TEXT, text)
        putExtra(android.content.Intent.EXTRA_SUBJECT, target.name)
    }
    val chooser = android.content.Intent.createChooser(send, "Share with")
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    if (runCatching { context.startActivity(chooser); true }.getOrDefault(false)) return true
    // A bare Fire TV Stick has no share target at all. The clipboard is on
    // every device, so the link still goes somewhere the user can use.
    val clip = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
        as? android.content.ClipboardManager ?: return false
    clip.setPrimaryClip(android.content.ClipData.newPlainText(target.name, url))
    return false
}

@Composable
fun ShareButton(
    target: tv.enktel.app.DeepLink.Target,
    label: String = "Share",
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val toaster = LocalToaster.current
    FocusButton(
        // Callers used to pass "↗ Share channel"; the arrow is the icon now.
        Glyphs.strip(label),
        icon = androidx.compose.material.icons.Icons.Rounded.Share,
        onClick = {
            if (!shareTarget(context, target)) toaster.info("Link copied to the clipboard")
        },
    )
}

/**
 * A visible way back, for the screens a phone arrives at by tapping something.
 *
 * ### Why it exists
 *
 * > After five or six films you give up.
 *
 * The complaint that produced [BrowsePosition] had a second half: a details
 * page gives no sign of how to leave it. Back works — a gesture, the system
 * button, a remote — but a page that fills the screen and offers only "Play"
 * asks the viewer to remember a control rather than see one, and a viewer who
 * is browsing rather than choosing is on this page precisely because they
 * mean to leave it again.
 *
 * ### Why not on television
 *
 * Every remote has a Back button, so the arrow would buy nothing there — and
 * it would cost something. The TV shell re-requests focus into the content on
 * each arrival, so a focusable control in the top-left corner becomes the
 * first thing focus lands on, and OK would leave the page the viewer just
 * opened. Call sites gate on the flavour for that reason.
 */
@Composable
fun BackArrow(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(BACK_ARROW_SIZE)
            .clip(CircleShape)
            // A filled plate rather than a wash over whatever is behind it.
            // Rendered on a page with no backdrop image, a translucent black
            // disc on a near-black background left the glyph floating with no
            // visible target around it — it read as decoration rather than a
            // control, and nothing showed where to tap.
            .background(EnktelSurfaceHigh.copy(alpha = 0.92f))
            .tapClick(onClick),
        contentAlignment = Alignment.Center,
    ) {
        // Drawn, like every other control now. The character it replaced was
        // a thin text arrow on some devices and a blue emoji box on others.
        Icon(
            androidx.compose.material.icons.Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "Back",
            tint = EnktelText,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** Height the content has to leave clear for a pinned [BackArrow]. */
val BACK_ARROW_SIZE = 38.dp

/** Arrow plus its margins — what a page adds to its top padding. */
val BACK_ARROW_BAND = 50.dp
