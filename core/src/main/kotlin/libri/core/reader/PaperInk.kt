package libri.core.reader

import java.math.BigDecimal

/*
 * Paper and ink, any paper with any ink: a paper is noise tiles (TileSpec, drawn by app/ink) and washes. Light pages get
 * warm dark grain, dark pages light, so the page's own color shows through. Never a strong relief: it reads as plaster.
 */

/** The papers, in the order shown. Never give a new kind a name in Themes.kt's dropped lists. */
object PaperKind {
    const val DUSK = "dusk"
    const val ONION = "onion"
    const val PRESS = "press"
    const val LAID = "laid"
    // Not "grain": an older paper of that name reads as None.
    const val GRAIN = "filmgrain"
}

val PAPER_KINDS: List<String> = listOf(PaperKind.DUSK, PaperKind.ONION, PaperKind.PRESS, PaperKind.LAID, PaperKind.GRAIN)

/** The inks, in the order shown. */
object InkKind {
    const val PRESS = "press"
    const val CARBON = "carbon"
    const val FADED = "faded"
    // The lab inks (LabInks.kt).
    const val TYPED = "typed"
    const val WORN = "worn"
}

val INK_KINDS: List<String> = listOf(InkKind.PRESS, InkKind.CARBON, InkKind.FADED, InkKind.TYPED, InkKind.WORN)

val PAPER_LABELS: Map<String, String> = linkedMapOf(
    "none" to "None",
    PaperKind.DUSK to "Dusk",
    PaperKind.ONION to "Onionskin",
    PaperKind.PRESS to "Felt",
    PaperKind.LAID to "Laid",
    PaperKind.GRAIN to "Grain",
)

val INK_LABELS: Map<String, String> = linkedMapOf(
    "none" to "None",
    InkKind.PRESS to "Press",
    InkKind.CARBON to "Carbon",
    InkKind.FADED to "Aged",
    InkKind.TYPED to "Graphite",
    InkKind.WORN to "Fountain",
)

/** A paper with the ink that goes with it. */
data class Look(val id: String, val name: String, val paper: String, val ink: String)

/** Older settings' paper and ink outside the themes are moved onto one of these (Themes.kt onLook). */
val LOOKS: List<Look> = listOf(
    Look("folio", "Folio", PaperKind.PRESS, InkKind.PRESS),
    Look("carbon", "Carbon", PaperKind.ONION, InkKind.CARBON),
    Look("letter", "Letter", PaperKind.LAID, InkKind.PRESS),
)

/** A theme's look: the one with its paper, else with its ink; null when plain. */
fun lookOf(paper: String, ink: String): Look? = LOOKS.firstOrNull { it.paper == paper } ?: LOOKS.firstOrNull { it.ink == ink }

/**
 * What a paper gives an ink, each 0..1: how much of its height the ink feels at Strength 100 ([tooth]), how far a wet
 * edge creeps ([thirst]), how far the sheet takes an impression ([give]).
 */
data class SheetNumbers(val tooth: Double, val thirst: Double, val give: Double)

/** Plain's (no tooth) for a paper not named. */
fun sheetNumbers(paper: String): SheetNumbers = when (paper) {
    PaperKind.DUSK -> SheetNumbers(0.0, 0.30, 0.30)
    PaperKind.ONION -> SheetNumbers(0.25, 0.15, 0.15)
    PaperKind.GRAIN -> SheetNumbers(0.30, 0.30, 0.25)
    PaperKind.PRESS -> SheetNumbers(0.55, 0.70, 0.90)
    PaperKind.LAID -> SheetNumbers(0.50, 0.45, 0.50)
    else -> SheetNumbers(0.0, 0.30, 0.30)
}

/** How deep a pressed letter dents a sheet of this `give`, times the ink's own dent: 1 on Plain, as tuned. */
fun dentOn(give: Double): Double {
    fun depth(g: Double) = 0.4 + 0.9 * g.coerceIn(0.0, 1.0)
    return depth(give) / depth(sheetNumbers("none").give)
}

object TileKind {
    /** Soft light and dark patches. */
    const val MOTTLE = "mottle"
    /** A surface lit from the top left. */
    const val RELIEF = "relief"
    /** A sheet's fine tooth and fibers lit from the top left. */
    const val SURFACE = "surface"
    const val LAID = "laid"
    /** The reverse page's lines showing through a thin sheet. */
    const val GHOST = "ghost"
    const val GRAIN = "grain"
}

/** One noise tile of a paper, as numbers for the app's painter. */
data class TileSpec(
    /** The tile's size in CSS px (it repeats). */
    val size: Int,
    /** Noise cells across the tile at the coarsest octave, sideways and down. */
    val cells: List<Int>,
    val octaves: Int,
    val seed: Int,
    /** A TileKind. */
    val kind: String,
    /** How strong, 0..1: the layer's alpha, or how much of the ink is worn away. */
    val amount: Double,
    val dark: Boolean,
    /** Relief only: how deep the surface is. */
    val depth: Double? = null,
    /** A ghost's color on a dark page (r, g, b); the warm white when not given. */
    val tint: List<Int>? = null,
    /** Laid only: about how far apart the ribs are, in CSS px (fitted so the tile repeats). */
    val rib: Double? = null,
    /** Ghost only: about how far apart the lines are, in CSS px (fitted so the tile repeats). */
    val line: Double? = null,
    /** Mottle only: drawn at the screen's density, not at 1× as soft patches are. */
    val fine: Boolean = false,
    /** A pure black page: only the light side's peaks show, so most pixels stay off. */
    val black: Boolean = false,
    /** A dark page's light side, times this (the painter's own when not given). */
    val light: Double? = null,
)

/** One background layer of a paper: a noise tile or a CSS image (a wash). */
data class PaperLayer(
    val tile: TileSpec? = null,
    val image: String? = null,
    val size: String,
    /** Stays with the screen (the vignette, the page's light); else it moves with the text. */
    val fixed: Boolean,
    /** The layer whose height the ink grips (renderHeight): its tooth or its surface, one per paper. */
    val grip: Boolean = false,
)

/** Three decimals at most. */
private fun decimal(v: Double): String = BigDecimal.valueOf(Math.round(v * 1000)).movePointLeft(3).stripTrailingZeros().toPlainString()

private fun square(size: Long): String = "${size}px ${size}px"

/** A layer as big as the page or, `fixed`, the screen. */
private fun wash(image: String, fixed: Boolean) = PaperLayer(image = image, size = "100% 100%", fixed = fixed)

/** The Vignette, still with the screen: at 100 the shade reaches 60% (85% dark); two steps, so no ring shows. */
private fun vignetteLayer(amount: Double, dark: Boolean): PaperLayer {
    val alpha = (if (dark) 0.85 else 0.6) * amount
    val rgb = if (dark) "0,0,0" else "60,38,12"
    val inner = Math.round(60 - 28 * amount)
    val middle = Math.round((inner + 100) / 2.0)
    return wash("radial-gradient(ellipse 78% 72% at center, transparent $inner%, rgba($rgb,${decimal(alpha * 0.42)}) $middle%, rgba($rgb,${decimal(alpha)}) 100%)", true)
}

/** The light on a held page, with a `gutter` shadow by the spine (0 for a loose sheet); it shades the ink too. */
private fun pageLight(amount: Double, dark: Boolean, gutter: Double): List<PaperLayer> {
    val rgb = if (dark) "0,0,0" else "70,46,18"
    fun alpha(v: Double) = decimal(v * amount * (if (dark) 1.6 else 1.0))
    val layers = mutableListOf(
        wash("linear-gradient(to bottom right, rgba($rgb,0) 0%, rgba($rgb,${alpha(0.065)}) 100%)", true),
        wash("radial-gradient(ellipse 72% 64% at center, rgba($rgb,0) 72%, rgba($rgb,${alpha(0.055)}) 100%)", true),
    )
    if (gutter > 0) {
        layers.add(wash("linear-gradient(to right, rgba($rgb,${alpha(gutter)}) 0%, rgba($rgb,${alpha(gutter * 0.35)}) 3%, rgba($rgb,0) 9%)", true))
    }
    return layers
}

data class PaperOptions(
    /** The texture's size: 1 is its own, 0.5 half, 2 double. */
    val scale: Double = 1.0,
    /** Darker edges, 0..1. */
    val vignette: Double = 0.0,
    val black: Boolean = false,
)

private val BLACK_PAGE = Regex("^#?0{6}$")

/** A pure black page: its grain is drawn so that most pixels stay off. */
fun isBlackPage(bg: String): Boolean = BLACK_PAGE.matches(bg)

/** Every channel under 12: for an ink, as good as black. */
fun isNearBlack(bg: String): Boolean {
    val hex = bg.removePrefix("#")
    if (hex.length != 6) return false
    return (0 until 3).all { (hex.substring(it * 2, it * 2 + 2).toIntOrNull(16) ?: 255) < 12 }
}

/** The layers of a paper (a PaperKind or "none"), top first. */
fun paperLayers(kind: String, dark: Boolean, options: PaperOptions = PaperOptions()): List<PaperLayer> {
    val vignette = maxOf(0.0, minOf(1.0, options.vignette))
    val edges = if (vignette > 0) listOf(vignetteLayer(vignette, dark)) else emptyList()
    return edges + textureLayers(kind, dark, options)
}

/** The layers of a sheet's back, as the Curl shows it: a thin sheet's has no lines of the page under it. */
fun sheetBack(layers: List<PaperLayer>): List<PaperLayer> = layers.filter { it.tile?.kind != TileKind.GHOST }

private fun textureLayers(kind: String, dark: Boolean, options: PaperOptions): List<PaperLayer> {
    // A tile is drawn scaled, not made anew, so a large one costs nothing more.
    val scale = maxOf(0.5, minOf(2.0, options.scale))
    val black = dark && options.black
    fun tile(spec: TileSpec) = PaperLayer(tile = spec.copy(dark = dark, black = black), size = square(Math.round(spec.size * scale)), fixed = false)
    // A flat, fine tooth, unlit; at the screen's density on a dark page.
    fun tooth(amount: Double, cells: Int) = tile(TileSpec(size = 240, cells = listOf(cells, cells), octaves = 2, seed = 2, kind = TileKind.MOTTLE, amount = amount, dark = dark, fine = dark))
    // Soft clouds where the pulp lay thicker or thinner.
    fun clouds(amount: Double, cells: Int, seed: Int) = tile(TileSpec(size = 480, cells = listOf(cells, cells), octaves = 4, seed = seed, kind = TileKind.MOTTLE, amount = amount, dark = dark))
    fun felt(amount: Double) = tile(TileSpec(size = 240, cells = listOf(64, 64), octaves = 2, seed = 4, kind = TileKind.RELIEF, amount = amount, dark = dark, depth = 0.3))
    fun surface(amount: Double, seed: Int) = tile(TileSpec(size = 200, cells = listOf(1, 1), octaves = 1, seed = seed, kind = TileKind.SURFACE, amount = amount, dark = dark))
    return when (kind) {
        // Felted cotton: a lit tooth, a felt relief under it by day, faint clouds, the page's light and a gutter.
        PaperKind.PRESS -> pageLight(1.0, dark, 0.075) + surface(if (dark) 0.08 else 0.055, 23).copy(grip = true) +
            (if (dark) emptyList() else listOf(felt(0.03))) + clouds(if (dark) 0.035 else 0.04, 5, 24)
        // Onionskin: a thin, cooler sheet (its wash by day alone), the page under it showing through, clouds, a light
        // tooth; a loose sheet, no gutter.
        PaperKind.ONION -> (if (dark) emptyList() else listOf(wash("linear-gradient(rgba(250,252,255,${decimal(0.3)}), rgba(250,252,255,${decimal(0.3)}))", false))) +
            pageLight(0.7, dark, 0.0) +
            tile(
                TileSpec(
                    size = 250, cells = listOf(1, 1), octaves = 1, seed = 71, kind = TileKind.GHOST, line = 25.0,
                    amount = if (dark) 0.09 else 0.1, dark = dark,
                    tint = if (dark) listOf(214, 226, 255) else null, light = if (dark) 1.2 else null,
                ),
            ) +
            clouds(if (dark) 0.045 else 0.065, 3, 72) +
            tooth(if (dark) 0.05 else 0.04, 170).copy(grip = true)
        // Laid paper: ribs and a light tooth, no gutter. No clouds: they read as dirt here.
        PaperKind.LAID -> pageLight(0.8, dark, 0.0) +
            tile(TileSpec(size = 160, cells = listOf(3, 3), octaves = 2, seed = 81, kind = TileKind.LAID, rib = 4.2, amount = if (dark) 0.095 else 0.085, dark = dark)).copy(grip = true) +
            tooth(0.06, 140)
        // A vertical gradient, no grain: lighter at the top, warmer or deeper at the foot, eased so it shows no line.
        PaperKind.DUSK -> listOf(
            wash(
                if (dark) {
                    "linear-gradient(to bottom, rgba(255,226,190,${decimal(0.07)}) 0%, rgba(255,226,190,0) 36%, rgba(0,0,0,0) 42%, rgba(0,0,0,${decimal(0.15)}) 68%, rgba(0,0,0,${decimal(0.46)}) 100%)"
                } else {
                    "linear-gradient(to bottom, rgba(255,255,255,${decimal(0.42)}) 0%, rgba(255,255,255,0) 36%, rgba(168,96,44,0) 42%, rgba(168,96,44,${decimal(0.07)}) 68%, rgba(168,96,44,${decimal(0.2)}) 100%)"
                },
                false,
            ),
        )
        PaperKind.GRAIN -> listOf(tile(TileSpec(size = 200, cells = listOf(1, 1), octaves = 1, seed = 91, kind = TileKind.GRAIN, amount = if (dark) 0.12 else 0.14, dark = dark)).copy(grip = true))
        else -> emptyList()
    }
}

// ---------- Ink ----------

private val RGB = Regex("^#?([0-9a-f]{2})([0-9a-f]{2})([0-9a-f]{2})$", RegexOption.IGNORE_CASE)

/** A #rrggbb color's channels, 0..255; null for anything else. */
internal fun parseRgb(hex: String): IntArray? {
    val m = RGB.find(hex) ?: return null
    return IntArray(3) { m.groupValues[it + 1].toInt(16) }
}

/** Relative luminance (WCAG), 0..1. */
internal fun rgbLuminance(rgb: IntArray): Double {
    fun linear(channel: Int): Double {
        val c = channel / 255.0
        return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
    }
    return 0.2126 * linear(rgb[0]) + 0.7152 * linear(rgb[1]) + 0.0722 * linear(rgb[2])
}

/** A #rrggbb color's channels read leniently: a shorter one padded with zeros in front, a non-hex channel NaN. */
private fun loose(hex: String): DoubleArray {
    val digits = hex.replace("#", "").padStart(6, '0')
    return DoubleArray(3) { i ->
        val from = i * 2
        val two = if (from >= digits.length) "" else digits.substring(from, minOf(digits.length, from + 2))
        two.toIntOrNull(16)?.toDouble() ?: Double.NaN
    }
}

/** The text drawn at `opacity` over the page, as one color. */
private fun over(fg: String, bg: String, opacity: Double): String {
    val page = loose(bg)
    val text = loose(fg)
    return "#" + (0 until 3).joinToString("") { i ->
        Math.round(page[i] + (text[i] - page[i]) * opacity).toString(16).padStart(2, '0')
    }
}

/** Contrast between two #rrggbb colors (WCAG); one that is not a color counts as black. */
fun contrastRatio(a: String, b: String): Double {
    fun luminanceOf(hex: String) = rgbLuminance(parseRgb(hex) ?: IntArray(3))
    val la = luminanceOf(a)
    val lb = luminanceOf(b)
    return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
}

/** An ink's see-through, raised until the text keeps 4.5:1 against the page; never above 1. */
fun readableOpacity(fg: String, bg: String, opacity: Double): Double {
    var o = opacity
    while (o < 1 && contrastRatio(over(fg, bg, o), bg) < 4.5) o = minOf(1.0, o + 0.02)
    return Math.round(o * 1000) / 1000.0
}
