package tv.enktel.app.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

// ---------------------------------------------------------------------------
// Theme palettes — pick from Settings ▸ Appearance ▸ Theme.
// Each palette keeps the dark background but changes the accent / secondary
// pair. The static values further down are the *runtime* colors picked from
// whatever palette is active (via LocalPalette), so existing screens that
// reference `EnktelBlue` etc. keep working and re-color automatically.
// ---------------------------------------------------------------------------

data class EnktelPalette(
    val id: String,
    val label: String,
    val bg: Color,
    val surface: Color,
    val surfaceHigh: Color,
    val text: Color,
    val textDim: Color,
    val primary: Color,
    val primaryDeep: Color,
    val secondary: Color,
    val live: Color,
    val ok: Color,
    val border: Color,
    // ---- v1.35.0 focus tokens ---------------------------------------------
    // The D-pad focus treatment used to be hardcoded at each call site
    // (PosterCard's border width, TvFocusScale's constants), which meant
    // "make focus 2 dp instead of 4" was a hunt across files and the two
    // could drift apart. They're palette fields now, so a theme owns its
    // whole focus language and every focusable surface stays consistent.
    //
    // Defaults reproduce the v1.30.0 treatment exactly, so palettes that
    // don't opt in are visually unchanged.
    /** Thickness of the focus outline drawn around a focused card. */
    val focusRingWidth: Dp = 4.dp,
    /** Radius of the diffuse coloured glow behind a focused card. */
    val focusGlowRadius: Dp = 18.dp,
    /** Alpha applied to [primary] to produce that glow. */
    val focusGlowAlpha: Float = 0.5f,
    /** Scale a focusable grows to while focused. */
    val focusScale: Float = 1.08f,
    /** Tertiary text — dimmer than [textDim], for de-emphasised metadata. */
    val textFaint: Color = Color(0xFF64748B),
    /**
     * Caution: degraded but working. Between [ok] and [live].
     *
     * The palette had success and alert and nothing in between, so every place
     * that needed "this is poor, not broken" — a slow-line chip, a nearly-full
     * disk, a trial about to lapse — reached for the same hardcoded amber. Nine
     * call sites, none of which re-coloured with the theme.
     *
     * Unlike [live], this one is deliberately *not* held apart from [primary]
     * by hue. That rule exists because [primary] draws the focus ring and
     * [live] paints a dead stream, and confusing those two is uniquely bad. A
     * caution chip that happens to sit near the accent on the amber theme is
     * merely redundant, and forcing it elsewhere would cost more than it buys.
     */
    val warn: Color = Color(0xFFFBBF24),
    /**
     * The signature multi-stop brand gradient — the single most visible mark
     * of the v1.84 visual identity. It paints the splash wash, the focused
     * primary button, the nav rail's active indicator and the hero scrim, so a
     * theme's whole personality reads in one sweep rather than one flat accent.
     *
     * `null` means "this palette has no bespoke sweep", and [brandGradientOrDefault]
     * falls back to a straight [primary]→[secondary] ramp — so every one of the
     * older eleven palettes gets a coherent gradient for free without having to
     * hand-tune three stops each.
     */
    val brandGradient: List<Color>? = null,
    /**
     * "Broadcast": draw panels, the nav rail, the tab bar and the home
     * tiles as solid surfaces instead of glass and gradient washes.
     *
     * Off for every palette that existed before Broadcast, so a viewer who
     * picked one of them sees exactly what they saw before. The player chrome
     * over video keeps its glass either way; see `frostedGlass(overVideo)`.
     */
    val solid: Boolean = false,
    /**
     * Use the bundled brand typefaces — Barlow Condensed for display and
     * headline text, Inter for everything else — instead of the system font.
     * See [EnktelFonts]. Off for the older palettes, for the same reason as
     * [solid].
     */
    val brandType: Boolean = false,
) {
    /** The brand gradient to actually draw: the bespoke sweep, or a primary→secondary fallback. */
    val brandGradientOrDefault: List<Color>
        get() = brandGradient ?: listOf(primary, secondary)
    /**
     * The ink drawn *on* [primary]: a focused button's label, a selected
     * segment's text, the glyph inside a filled accent control.
     *
     * Every focused control in the app fills with [primary] and used to set
     * its label in white. Measured against the palettes above, white on the
     * accent comes to between 1.2:1 and 3.1:1 — it fails in all eleven, and it
     * is worst exactly where it matters most: 1.22:1 on High Contrast's yellow
     * and 1.20:1 on Monochrome's near-white, where the label of whichever
     * button has focus is close to invisible. These accents were chosen to be
     * luminous against a black page, which is the opposite of what a white
     * label needs under it.
     *
     * Computed, not declared, so it cannot be forgotten on the next palette:
     * whichever of near-black and white contrasts better with the accent.
     * Today that is near-black for every palette (6:1 to 15:1).
     */
    val onPrimary: Color
        get() = if (contrastWith(primary, InkOnLight) >= contrastWith(primary, Color.White)) InkOnLight else Color.White

    /** As [onPrimary], for the alert colour — a focused destructive button. */
    val onLive: Color
        get() = if (contrastWith(live, InkOnLight) >= contrastWith(live, Color.White)) InkOnLight else Color.White
}

/** Near-black ink for labels on a luminous fill. Not pure black: it sits on colour, not on OLED-off. */
private val InkOnLight = Color(0xFF05080D)

private fun channelLuminance(c: Float): Double {
    val v = c.toDouble()
    return if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
}

private fun relativeLuminance(c: Color): Double =
    0.2126 * channelLuminance(c.red) + 0.7152 * channelLuminance(c.green) + 0.0722 * channelLuminance(c.blue)

/**
 * The ink that reads best on a fill of [fill]: near-black or white.
 *
 * For controls that take their own accent — a chip coloured for a sport, a
 * badge in the alert red — where the palette cannot have decided in advance.
 */
fun inkOn(fill: Color): Color =
    if (contrastWith(fill, InkOnLight) >= contrastWith(fill, Color.White)) InkOnLight else Color.White

/** WCAG contrast ratio between two opaque colours, 1.0 to 21.0. */
internal fun contrastWith(a: Color, b: Color): Double {
    val la = relativeLuminance(a)
    val lb = relativeLuminance(b)
    return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
}

// ---------------------------------------------------------------------------
// EnkTel 2 palettes.
//
// One design, seven colourways. Before EnkTel 2 there were fifteen palettes,
// and several of them changed the layout as well as the colours (the "solid"
// and "brandType" switches), so the app looked like a different product
// depending on which button had been pressed in Appearance. Now every palette
// draws the same surfaces, the same type and the same layouts; a palette only
// chooses the accent and how warm or cool the greys sit under it.
//
// Old ids still resolve, through [LEGACY_PALETTE_IDS], so nobody's saved
// choice lands on a missing theme.
//
// Every value is pinned by PaletteContrastTest. The numbers were checked
// against its floors before they were written here.
// ---------------------------------------------------------------------------

/**
 * **Night**, the EnkTel 2 default.
 *
 * A neutral near-black page, solid charcoal surfaces and a soft violet accent
 * that runs into the brand cyan in [brandGradient] (the wolf logo's ring). The
 * violet carries focus and the one primary action on a screen; red stays for
 * LIVE, recording and errors, more than 100° away in hue.
 */
private val PaletteNight = EnktelPalette(
    id = "night", label = "Night",
    bg = Color(0xFF09090D), surface = Color(0xFF15151C), surfaceHigh = Color(0xFF20202A),
    text = Color(0xFFF5F5F8), textDim = Color(0xFFA9A9B8),
    primary = Color(0xFFA796FF), primaryDeep = Color(0xFF7B61FF), secondary = Color(0xFF2ED3F5),
    live = Color(0xFFFF4D6D), ok = Color(0xFF34D399), border = Color(0xFF33333F),
    focusRingWidth = 3.dp, focusGlowRadius = 18.dp, focusGlowAlpha = 0.42f, focusScale = 1.05f,
    textFaint = Color(0xFF71717F),
    warn = Color(0xFFFBBF24),
    brandGradient = listOf(Color(0xFF8B6CFF), Color(0xFF5B7CFF), Color(0xFF2ED3F5)),
    solid = true,
    brandType = true,
)

/** **Ocean**: the old EnkTel cyan-blue, on the EnkTel 2 surfaces. */
private val PaletteOcean = EnktelPalette(
    id = "ocean", label = "Ocean",
    bg = Color(0xFF07090D), surface = Color(0xFF12161D), surfaceHigh = Color(0xFF1B212B),
    text = Color(0xFFF3F6FA), textDim = Color(0xFFA3ADBB),
    primary = Color(0xFF38BDF8), primaryDeep = Color(0xFF0284C7), secondary = Color(0xFF818CF8),
    live = Color(0xFFFF4D6D), ok = Color(0xFF34D399), border = Color(0xFF2C3440),
    focusRingWidth = 3.dp, focusGlowRadius = 16.dp, focusGlowAlpha = 0.42f, focusScale = 1.05f,
    textFaint = Color(0xFF6B7482),
    brandGradient = listOf(Color(0xFF38BDF8), Color(0xFF0284C7)),
    solid = true,
    brandType = true,
)

/**
 * **Crimson**. A red accent cannot use red for LIVE, so here LIVE is cyan:
 * 170° away, and it survives every common form of colour blindness.
 */
private val PaletteCrimson = EnktelPalette(
    id = "crimson", label = "Crimson",
    bg = Color(0xFF0B0809), surface = Color(0xFF1A1214), surfaceHigh = Color(0xFF25191D),
    text = Color(0xFFFAF3F4), textDim = Color(0xFFB6A2A7),
    primary = Color(0xFFFF5A5F), primaryDeep = Color(0xFFC42F35), secondary = Color(0xFFFF9E7A),
    live = Color(0xFF22D3EE), ok = Color(0xFF3DD68C), border = Color(0xFF43303A),
    focusRingWidth = 3.dp, focusGlowRadius = 18.dp, focusGlowAlpha = 0.45f, focusScale = 1.05f,
    textFaint = Color(0xFF7C6A70),
    solid = true,
    brandType = true,
)

private val PaletteEmerald = EnktelPalette(
    id = "emerald", label = "Emerald",
    bg = Color(0xFF060A09), surface = Color(0xFF111816), surfaceHigh = Color(0xFF1A2420),
    text = Color(0xFFF0FAF5), textDim = Color(0xFF9CB4AA),
    primary = Color(0xFF2DD4A0), primaryDeep = Color(0xFF0E8F68), secondary = Color(0xFF6EE7C4),
    live = Color(0xFFFF5470), ok = Color(0xFF8CD98C), border = Color(0xFF2B403A),
    focusRingWidth = 3.dp, focusGlowRadius = 14.dp, focusGlowAlpha = 0.38f, focusScale = 1.05f,
    textFaint = Color(0xFF64837A),
    solid = true,
    brandType = true,
)

/** **Amber**. LIVE is rose here: plain red sits too close to the accent. */
private val PaletteAmber = EnktelPalette(
    id = "amber", label = "Amber",
    bg = Color(0xFF0B0907), surface = Color(0xFF18140D), surfaceHigh = Color(0xFF231D13),
    text = Color(0xFFFCF6EC), textDim = Color(0xFFB8A78B),
    primary = Color(0xFFFFB020), primaryDeep = Color(0xFFB9760A), secondary = Color(0xFFFFD974),
    live = Color(0xFFFF4D8D), ok = Color(0xFF4ADE80), border = Color(0xFF463825),
    focusRingWidth = 3.dp, focusGlowRadius = 12.dp, focusGlowAlpha = 0.32f, focusScale = 1.05f,
    textFaint = Color(0xFF7E7059),
    warn = Color(0xFFFDE68A),
    solid = true,
    brandType = true,
)

/** **Mono**: greyscale, so LIVE is the only colour on screen. No glow; a wider ring. */
private val PaletteMono = EnktelPalette(
    id = "monochrome", label = "Mono",
    bg = Color(0xFF000000), surface = Color(0xFF121212), surfaceHigh = Color(0xFF1F1F1F),
    text = Color(0xFFF2F2F2), textDim = Color(0xFFA8A8A8),
    primary = Color(0xFFEAEAEA), primaryDeep = Color(0xFFBDBDBD), secondary = Color(0xFF858585),
    live = Color(0xFFFF4D6D), ok = Color(0xFF34D399), border = Color(0xFF3A3A3A),
    focusRingWidth = 4.dp, focusGlowRadius = 0.dp, focusGlowAlpha = 0f, focusScale = 1.06f,
    textFaint = Color(0xFF6E6E6E),
    solid = true,
    brandType = true,
)

/** **High contrast**, for low vision: pure black, yellow focus, the widest ring and no glow. */
private val PaletteHighContrast = EnktelPalette(
    id = "high_contrast", label = "High contrast",
    bg = Color(0xFF000000), surface = Color(0xFF000000), surfaceHigh = Color(0xFF181818),
    text = Color(0xFFFFFFFF), textDim = Color(0xFFDDDDDD),
    primary = Color(0xFFFFEB3B), primaryDeep = Color(0xFFFBC02D), secondary = Color(0xFF00E5FF),
    live = Color(0xFFFF1744), ok = Color(0xFF00E676), border = Color(0xFF8A8A8A),
    focusRingWidth = 6.dp, focusGlowRadius = 0.dp, focusGlowAlpha = 0f, focusScale = 1.08f,
    textFaint = Color(0xFFBBBBBB),
    warn = Color(0xFFFF9100),
    solid = true,
    brandType = true,
)

/** The default palette id, written by nothing: an absent preference reads as this. */
const val DEFAULT_PALETTE_ID = "night"

val ALL_PALETTES = listOf(
    PaletteNight, PaletteOcean, PaletteCrimson, PaletteEmerald, PaletteAmber,
    PaletteMono, PaletteHighContrast,
)

/**
 * Where each retired palette id now lands.
 *
 * The id is what is stored in preferences, so a removed palette must map to a
 * live one rather than silently falling through. The cyan and blue themes go
 * to Ocean, the purple and multicolour ones to Night, and the rest to their
 * namesakes.
 */
val LEGACY_PALETTE_IDS: Map<String, String> = mapOf(
    "broadcast" to "night", "frost" to "night", "aurora" to "night", "sunset" to "night",
    "enktel_neon" to "night", "deep_space" to "night", "cinematic" to "night",
    "obsidian" to "night", "midnight" to "night",
    "enktel_blue" to "ocean",
)

fun paletteFor(id: String): EnktelPalette {
    val resolved = LEGACY_PALETTE_IDS[id] ?: id
    return ALL_PALETTES.firstOrNull { it.id == resolved } ?: PaletteNight
}

private val LocalPalette = compositionLocalOf { PaletteNight }
/** Alpha multiplier (0-1) for overlay surfaces — dialogs, info bars, panels. */
val LocalOverlayOpacity = compositionLocalOf { 0.92f }

// ---------------------------------------------------------------------------
// Compat aliases — existing screens grab these Color constants directly.
// They now resolve against the *active* palette rather than a hardcoded blue.
// ---------------------------------------------------------------------------
val EnktelBlue: Color @Composable get() = LocalPalette.current.primary
val EnktelBlueDeep: Color @Composable get() = LocalPalette.current.primaryDeep
val EnktelPurple: Color @Composable get() = LocalPalette.current.secondary
val EnktelBg: Color @Composable get() = LocalPalette.current.bg
val EnktelSurface: Color @Composable get() = LocalPalette.current.surface
val EnktelSurfaceHigh: Color @Composable get() = LocalPalette.current.surfaceHigh
val EnktelText: Color @Composable get() = LocalPalette.current.text
val EnktelTextDim: Color @Composable get() = LocalPalette.current.textDim
val EnktelLive: Color @Composable get() = LocalPalette.current.live
val EnktelOk: Color @Composable get() = LocalPalette.current.ok

// ---------------------------------------------------------------------------
// Design tokens. Read these instead of hardcoding a value at a call site —
// that's what keeps one theme's focus language consistent across every
// focusable surface in the app.
// ---------------------------------------------------------------------------

/** Structural divider / outline colour. */
val EnktelBorder: Color @Composable get() = LocalPalette.current.border

/** Tertiary text: de-emphasised metadata, below [EnktelTextDim]. */
val EnktelTextFaint: Color @Composable get() = LocalPalette.current.textFaint

/** Caution — degraded but working. See [EnktelPalette.warn]. */
val EnktelWarn: Color @Composable get() = LocalPalette.current.warn

/** Ink for anything drawn on a fill of the accent. See [EnktelPalette.onPrimary]. */
val EnktelOnPrimary: Color @Composable get() = LocalPalette.current.onPrimary

/**
 * The active theme's signature brand gradient (2–3 stops), for the splash, the
 * focused primary control, the nav rail indicator and the hero scrim. Always
 * non-empty — falls back to a primary→secondary ramp for palettes that don't
 * declare a bespoke sweep. See [EnktelPalette.brandGradient].
 */
val EnktelBrandGradient: List<Color> @Composable get() = LocalPalette.current.brandGradientOrDefault

/** True when the active theme draws solid surfaces. See [EnktelPalette.solid]. */
val EnktelSolid: Boolean @Composable get() = LocalPalette.current.solid

/** True when the active theme uses the bundled typefaces. See [EnktelPalette.brandType]. */
val EnktelBrandType: Boolean @Composable get() = LocalPalette.current.brandType

/** Ink for anything drawn on a fill of the alert colour. */
val EnktelOnLive: Color @Composable get() = LocalPalette.current.onLive

/** Thickness of the D-pad focus outline. */
val EnktelFocusRingWidth: Dp @Composable get() = LocalPalette.current.focusRingWidth

/** Radius of the diffuse glow behind a focused card. */
val EnktelFocusGlowRadius: Dp @Composable get() = LocalPalette.current.focusGlowRadius

/** Scale a focusable grows to while focused. */
val EnktelFocusScale: Float @Composable get() = LocalPalette.current.focusScale

/**
 * Colour of the focus glow — the accent at the palette's glow alpha.
 *
 * Rendered via `Modifier.shadow(spotColor = …)`, which only honours a
 * coloured spot colour on API 28+. On API 23-27 it degrades to a neutral
 * shadow; the 2 dp ring still reads, so focus is never ambiguous on those
 * devices.
 */
val EnktelFocusGlow: Color
    @Composable get() = LocalPalette.current.primary.copy(alpha = LocalPalette.current.focusGlowAlpha)

@Composable
fun EnktelTheme(
    themeId: String = DEFAULT_PALETTE_ID,
    overlayOpacity: Float = 0.92f,
    textScalePct: Int = 100,
    /**
     * The resolved language id — "en" or "sh", never "system".
     *
     * Provided here rather than read from settings at each call site so that
     * changing it redraws the tree in place: no activity recreation, so the
     * viewer keeps their scroll position and whatever they were half way
     * through typing. See tv.enktel.app.i18n.Strings.
     */
    lang: String = tv.enktel.app.i18n.Lang.EN,
    content: @Composable () -> Unit,
) {
    val palette = paletteFor(themeId)
    val density = LocalDensity.current
    val scaledDensity = Density(density.density, density.fontScale * (textScalePct / 100f))
    CompositionLocalProvider(
        LocalPalette provides palette,
        LocalOverlayOpacity provides overlayOpacity.coerceIn(0.6f, 1f),
        LocalDensity provides scaledDensity,
        tv.enktel.app.i18n.LocalStrings provides tv.enktel.app.i18n.stringsFor(lang),
        // tv-material's LocalContentColor defaults to *black*, and only a
        // Surface ever replaces it. Every Text or Icon drawn straight onto the
        // page without naming a colour was therefore black on a near-black
        // background — the sign-in screen's own heading among them. Nothing
        // in this app is ever drawn on white, so the page's default ink is
        // the palette's text colour.
        androidx.tv.material3.LocalContentColor provides palette.text,
    ) {
        MaterialTheme(
            colorScheme = darkColorScheme(
                primary = palette.primary,
                onPrimary = palette.onPrimary,
                secondary = palette.secondary,
                onSecondary = Color.White,
                background = palette.bg,
                onBackground = palette.text,
                surface = palette.surface,
                onSurface = palette.text,
                surfaceVariant = palette.surfaceHigh,
                onSurfaceVariant = palette.textDim,
                border = palette.border,
            ),
            // Without this every bare Text ran on tv-material's 24 sp line and
            // 0.5 sp tracking, whatever size it was drawn at. See
            // EnktelMaterialTypography.
            typography = if (palette.brandType) EnktelBrandTypography else EnktelMaterialTypography,
            content = content,
        )
    }
}
