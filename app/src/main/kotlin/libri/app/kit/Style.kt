package libri.app.kit

/**
 * The look's numbers, read by everything Surface paints and by the palettes: one look, with a [day] and a [night] half,
 * and the day's with E-ink on, [stillDay].
 */
data class Style(
    /** How soft the shadows are: their blur, times the part's lift. */
    val blur: Float = 0.8f,
    /** How far the shadows fall from the part, times its lift. */
    val distance: Float = 1f,
    /** The dark shadow's strength, times the palette's. */
    val shade: Float = 1f,
    /** The light glow's strength, times the palette's. */
    val glow: Float = 0.55f,
    /** Which way the dark shadow falls, in degrees (0 right, 90 down); the glow and the rim's light turn the other way. */
    val angle: Float = 45f,
    /** The eased rim inside a raised part, times the palette's. */
    val rim: Float = 1f,
    /** The rim's width, times the drawn one (2 dp). */
    val rimWidth: Float = 1f,
    /** Every corner's radius, times the drawn one: 1 as drawn, less for squarer parts, 0 square. Round parts take [round]. */
    val corners: Float = 1f,
    /** The corners of round parts (round keys, pills, tabs, a pill's round end), times their own: 1 round, 0 square. */
    val round: Float = 1f,
    /** How deep pressed parts sink (wells, the open tab's dent, a key held down), times the drawn depth. */
    val wells: Float = 1f,
    /** An outline round every raised or pressed part, in dp, in the text's color: 0 none. */
    val outline: Float = 0f,
    /** The outline's strength: how much of the text's color it takes. */
    val outlineStrength: Float = 0.5f,
    /** The dark shadow in the text color, as solid as [shade] says: with no blur, a hard printed shadow. */
    val shadowInk: Boolean = false,
    /** Keys inside a bar or a box are flat cells, not raised. */
    val flatKeys: Boolean = false,
    /** A part pressed in because it is on has a box drawn inside it, for a look with no shadow to show it (Part.drawShape). */
    val boxOn: Boolean = false,
    /** Lines between the cells of a bar or a box, and under the dictionary card's word, in the outline's color. */
    val separators: Boolean = false,
    /** A book's top bar in a box, as the foot's pill is. */
    val boxedTop: Boolean = false,
    /** A book's bars float on the page with no frame behind them; the page shows round them. */
    val floatingBars: Boolean = false,
    /** A paper grain over every screen but a book's page (which has its own paper): 0 none. */
    val grain: Float = 0f,
    /** The dictionary card in a box of its own at the screen's foot (at the top when the words are down there). */
    val dictionaryAtFoot: Boolean = false,
    /** A book's boxes (bars, selection popup, dictionary card) filled with the page's own color, not the surface. */
    val pageBoxes: Boolean = false,
    /** The covers' outline on the shelf, in dp (0 none), and its strength, in the text's color; the progress pill shares it. */
    val coverOutline: Float = 2.5f,
    val coverOutlineStrength: Float = 1f,
    /** Day's and Night's surface and text colors, or null for the palette's own. */
    val daySurface: Int? = null,
    val dayInk: Int? = null,
    val nightSurface: Int? = null,
    val nightInk: Int? = null,
) {
    companion object {
        /**
         * The one look, as printed on paper: square boxes outlined in ink, a hard ink shadow by day, flat keys split by
         * lines, a light grain. By night the surface is black (every pixel off on OLED) and nothing casts a shadow.
         */
        val EINK_DAY = Style(blur = 0f, distance = 0.6f, shade = 1f, glow = 0f, rim = 0f, corners = 0f, round = 0f, wells = 0f,
            outline = 1.5f, outlineStrength = 1f, shadowInk = true, flatKeys = true, separators = true,
            boxedTop = true, floatingBars = true, grain = 0.15f,
            dictionaryAtFoot = true, pageBoxes = true,
            daySurface = 0xFFF3F0EA.toInt(), dayInk = 0xFF1C1B19.toInt(), nightSurface = 0xFF000000.toInt(), nightInk = 0xFFE9E5DC.toInt())
        /** By day the chosen option is framed as by night too, so the two halves mark it alike. */
        val day: Style = EINK_DAY.copy(boxOn = true)
        // No grain by night: on black it would light pixels an OLED keeps off.
        val night: Style = EINK_DAY.copy(distance = 0f, shade = 0f, outlineStrength = 0.45f, grain = 0f, boxOn = true)
        /**
         * The day with E-ink on (Tokens.still): no shadow, as by night. The hard ink shadows are the largest black areas of
         * the interface, and a sheet that opens or closes would draw them again and leave their ghost. A part keeps its
         * room, a part that is on its box, and a key under the finger its press.
         */
        val stillDay: Style = day.copy(distance = 0f, shade = 0f)

        fun of(dark: Boolean): Style = if (dark) night else if (Tokens.still) stillDay else day
    }
}
