package libri.app.kit

/**
 * The colors of one theme, Day or Night. A view asks for a role ("ink", "accent") and never names a color itself. The
 * theme is switched in Settings, not by the clock or the phone's dark setting. The reading page's paper and text are
 * stored with the reading settings: [paper] and [text] are only what a theme starts with.
 */
class Palette(
    val id: String,
    val dark: Boolean,
    /** The one color of every bar, card, key, sheet and the drawer. */
    val surface: Int,
    /** Text and icons; quieter text. */
    val ink: Int, val muted: Int,
    /** "Now": progress and slider fills, a lit lamp, the open tab's icon, play. */
    val accent: Int,
    /** Listening in charts; the ring of a lamp that is off; what cannot be pressed now. */
    val second: Int,
    /** A raised part's shadow down-right and its light up-left, strength in the alpha. */
    val shadowDark: Int, val shadowLight: Int,
    /** The eased edge: the light line inside a raised part's top-left rim, the shade inside its bottom-right. */
    val edgeLight: Int, val edgeShade: Int,
    /** The flat tint over a screen that has a sheet or the drawer on it. */
    val dim: Int,
    /** What the reading page starts with in this theme. */
    val paper: Int, val text: Int,
    /** The picked word's wash: the accent, faint. */
    val wash: Int,
) {
    /**
     * The same with no light shadow, for a card or a menu over the book's page: over a dark page by day the light shadow
     * stands as a white haze round the card. The dark shadow alone still lifts it.
     */
    val overPage: Palette by lazy {
        Palette(id = id + "-page", dark = dark, surface = surface, ink = ink, muted = muted, accent = accent, second = second,
            shadowDark = shadowDark, shadowLight = 0, edgeLight = edgeLight, edgeShade = edgeShade, dim = dim, paper = paper,
            text = text, wash = wash)
    }

    /**
     * The same for an e-ink screen: quieter text in the ink, as 16 grays lose it; no dim. By day also pure black on pure
     * white, where near-black would land a step above black; the accent in the ink, so what it marks is told by its
     * weight, box or underline; and what is off in [STILL_SECOND]. The night keeps its colors. Its own id makes turning
     * E-ink on or off paint the app again.
     */
    val still: Palette by lazy {
        val ink = if (dark) ink else STILL_INK
        val accent = if (dark) accent else ink
        Palette(id = "$id:still", dark = dark, surface = if (dark) surface else STILL_SURFACE, ink = ink, muted = ink,
            accent = accent, second = if (dark) second else STILL_SECOND, shadowDark = shadowDark, shadowLight = shadowLight,
            edgeLight = edgeLight, edgeShade = edgeShade, dim = 0, paper = paper, text = text,
            wash = if (dark) wash else (wash and 0xFF000000.toInt()) or (accent and 0xFFFFFF))
    }

    companion object {
        /** Day's soft blue, Night's ember orange; a selection on the page takes them by the page's lightness (SelectionLayer). */
        const val ACCENT_DAY = 0xFF3E74C8.toInt()
        const val ACCENT_NIGHT = 0xFFD97757.toInt()

        /**
         * By day with E-ink on ([still]): the surface, the ink, and what is off, a gray darker than the middle so that a
         * panel's black-and-white modes draw it in black and it never drops out.
         */
        const val STILL_SURFACE = 0xFFFFFFFF.toInt()
        const val STILL_INK = 0xFF000000.toInt()
        const val STILL_SECOND = 0xFF767676.toInt()

        val DAY = Palette(
            id = "day", dark = false, surface = 0xFFE6E6EA.toInt(), ink = 0xFF2A2A2E.toInt(), muted = 0xFF5A5A62.toInt(),
            accent = ACCENT_DAY, second = 0xFF9C9CA8.toInt(),
            shadowDark = 0x8C9696A5.toInt(), shadowLight = 0xF2FAFAFD.toInt(), edgeLight = 0xE6FAFAFD.toInt(), edgeShade = 0x669696A5,
            dim = 0x47464652, paper = 0xFFF4F0E8.toInt(), text = 0xFF2B2620.toInt(),
            wash = 0x383E74C8,
        )
        val NIGHT = Palette(
            id = "night", dark = true, surface = 0xFF2A2A2F.toInt(), ink = 0xFFE4E4E8.toInt(), muted = 0xFFA3A3AD.toInt(),
            accent = ACCENT_NIGHT, second = 0xFF6C6C78.toInt(),
            shadowDark = 0x990C0C10.toInt(), shadowLight = 0x8C42424C.toInt(), edgeLight = 0x8050505C.toInt(), edgeShade = 0x8008080C.toInt(),
            dim = 0x73000000, paper = 0xFF1C1C1E.toInt(), text = 0xFFD8D4CA.toInt(),
            wash = 0x45D97757,
        )

        /** A palette with the look's colors in it: its surface and text as the style sets them (the wash follows the text). */
        fun styled(base: Palette, style: Style): Palette {
            val surface = (if (base.dark) style.nightSurface else style.daySurface) ?: base.surface
            val ink = (if (base.dark) style.nightInk else style.dayInk) ?: base.ink
            // No accent in the look: what was in it is in the text's color.
            val accent = ink
            return Palette(
                id = base.id + ":eink", dark = base.dark, surface = surface, ink = ink, muted = base.muted,
                accent = accent, second = base.second, shadowDark = base.shadowDark, shadowLight = base.shadowLight,
                edgeLight = base.edgeLight, edgeShade = base.edgeShade, dim = base.dim, paper = base.paper, text = base.text,
                wash = (base.wash and 0xFF000000.toInt()) or (accent and 0xFFFFFF),
            )
        }

        /** Stored theme ids that are dark; every other id is Day. */
        private val DARK_IDS = setOf("night", "black", "pepper", "ebony", "dusk", "espresso", "dark")

        fun of(id: String): Palette = if (id.lowercase() in DARK_IDS) NIGHT else DAY

        fun of(night: Boolean): Palette = if (night) NIGHT else DAY
    }
}
