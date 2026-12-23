package libri.core.reader

/*
 * Reading themes: page and text colors with the paper and ink, saved together. The four built in can be edited and
 * reset, not deleted.
 */

data class ReadingTheme(
    val id: String,
    val name: String,
    /** Colors as #rrggbb. */
    val bg: String,
    val fg: String,
    /** A PaperKind, or "none". */
    val paper: String,
    /** The texture's size, 50–200 (percent of its own). */
    val paperScale: Int,
    /** Darker edges, 0–100. */
    val vignette: Int,
    /** An InkKind, or "none". */
    val ink: String,
    val inkStrength: Int,
    /** How solid the letters are with Clean ink, 40–100. */
    val textOpacity: Int,
    val builtIn: Boolean,
    /** The three paper and three text colors offered, as the reader changed them; the defaults when null. */
    val paperSwatches: List<String>? = null,
    val textSwatches: List<String>? = null,
) {
    /** The swatches are stored only when the reader changed them. */
    fun toJson(): Map<String, Any?> = linkedMapOf<String, Any?>(
        "id" to id, "name" to name, "bg" to bg, "fg" to fg, "paper" to paper,
        "paperScale" to paperScale, "vignette" to vignette, "ink" to ink, "inkStrength" to inkStrength,
        "textOpacity" to textOpacity, "builtIn" to builtIn,
    ).apply {
        if (paperSwatches != null) put("paperSwatches", paperSwatches)
        if (textSwatches != null) put("textSwatches", textSwatches)
    }
}

/** A plain theme: no paper, Clean ink, full strength. */
private fun plain(id: String, name: String, bg: String, fg: String, builtIn: Boolean = true) = ReadingTheme(
    id = id, name = name, bg = bg, fg = fg, paper = "none", paperScale = 100, vignette = 0,
    ink = "none", inkStrength = 100, textOpacity = 100, builtIn = builtIn,
)

private val WHITE = plain("light", "White", "#fbfbf8", "#1d1e21")

/** Two for the day, White and Ivory, and two for the night, Ebony and true Black. Stored ids must not change. */
val BUILT_IN_THEMES: List<ReadingTheme> = listOf(
    WHITE,
    plain("cream", "Ivory", "#f7f2e8", "#2b2620"),
    plain("dark", "Ebony", "#1c1b1a", "#e9e7e4"),
    plain("black", "Black", "#000000", "#bcc0c8"),
)

/** The built-in themes' former names: an edited one saved under one takes the present name. */
private val FORMER_NAMES: Map<String, String> = mapOf("light" to "Light", "cream" to "Cream", "dark" to "Dark")

/** Ebony's former (bg, fg): an edited Ebony saved with one takes the present color; a color the reader picked stays. */
private val FORMER_COLORS: Map<String, List<Pair<String, String>>> = mapOf(
    "dark" to listOf("#1e2128" to "#d9dce3", "#1a1615" to "#eae4df"),
)

/** Retired built-in themes, dropped, a pick of one read as its successor. Never give a new theme one of these ids. */
private val RETIRED_THEMES: Map<String, String> = mapOf("sepia" to "cream", "dusk" to "dark")

fun retiredTheme(id: String): String = RETIRED_THEMES[id] ?: id

private val HEX = Regex("^#[0-9a-f]{6}$", RegexOption.IGNORE_CASE)
private val SHORT_HEX = Regex("^#[0-9a-f]{3}$")

/** A #rrggbb color (three-digit forms too), or the fallback. */
fun parseColor(value: Any?, fallback: String): String {
    if (value !is String) return fallback
    val color = value.trim().lowercase()
    if (HEX.matches(color)) return color
    return if (SHORT_HEX.matches(color)) "#" + color.substring(1).map { "$it$it" }.joinToString("") else fallback
}

/** The hex digits (two at most) at `i` as a number; NaN when there are none. */
private fun hexChannel(hex: String, i: Int): Double {
    var value = 0
    var digits = 0
    for (k in i until minOf(i + 2, hex.length)) {
        val d = when (val c = hex[k]) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> break
        }
        value = value * 16 + d
        digits++
    }
    return if (digits == 0) Double.NaN else value.toDouble()
}

/** Relative luminance (WCAG) of a #rrggbb color, 0..1. */
fun luminance(hex: String): Double {
    fun channel(i: Int): Double {
        val c = hexChannel(hex, i) / 255
        return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
    }
    return 0.2126 * channel(1) + 0.7152 * channel(3) + 0.0722 * channel(5)
}

private fun isDarkColor(hex: String): Boolean = luminance(hex) < 0.25

/** A dark page: light text on it, the night half of day/night. */
fun isDark(theme: ReadingTheme): Boolean = isDarkColor(theme.bg)

private fun wholeWithin(value: Any?, min: Int, max: Int, fallback: Int): Int {
    val n = (value as? Number)?.toDouble() ?: return fallback
    return if (n.isFinite()) Math.round(n).coerceIn(min.toLong(), max.toLong()).toInt() else fallback
}

/** Papers of older versions, as the nearest one offered. */
private val DROPPED_PAPERS: Map<String, String> = mapOf(
    "cotton" to "none", "grain" to "none", "newsprint" to "none", "antique" to PaperKind.PRESS, "linen" to "none",
    "aged" to PaperKind.PRESS, "parchment" to PaperKind.PRESS, "vellum" to "none", "typing" to "none", "fine" to PaperKind.DUSK,
    "rag" to PaperKind.PRESS, "wool" to PaperKind.PRESS, "tissue" to PaperKind.ONION, "crumple" to "none", "brushed" to "none",
    "papyrus" to PaperKind.LAID, "pique" to PaperKind.LAID, "fiber" to PaperKind.PRESS,
)

/** A stored paper (a PaperKind or "none"). */
fun parsePaper(value: Any?, fallback: String): String {
    if (value is String) DROPPED_PAPERS[value]?.let { return it }
    if (value == "none") return "none"
    return PAPER_KINDS.firstOrNull { it == value } ?: fallback
}

/** Inks of older versions, as the nearest one offered. */
private val DROPPED_INKS: Map<String, String> = mapOf(
    "bleed" to InkKind.CARBON, "irongall" to InkKind.PRESS, "typewriter" to InkKind.CARBON, "antique" to InkKind.PRESS,
    "letterpress" to InkKind.PRESS, "soft" to InkKind.CARBON, "grain" to InkKind.PRESS, "embossed" to InkKind.PRESS,
    "chalk" to InkKind.TYPED,
)

/** A stored ink (an InkKind or "none"). */
fun parseInk(value: Any?, fallback: String): String {
    if (value == "none") return "none"
    if (value is String) DROPPED_INKS[value]?.let { return it }
    return INK_KINDS.firstOrNull { it == value } ?: fallback
}

/** A stored theme over `builtIn`, the one it is an edit of, or null for one of the reader's own. */
private fun parseTheme(value: Any?, builtIn: ReadingTheme?): ReadingTheme? {
    val t = value as? Map<*, *> ?: return builtIn
    val base = builtIn ?: plain("", "", "#fbfbf8", "#1d1e21")
    val id = (t["id"] as? String)?.takeIf { it.isNotEmpty() } ?: base.id
    if (id.isEmpty()) return null
    val storedName = (t["name"] as? String)?.trim()?.take(40) ?: ""
    val renamed = builtIn != null && FORMER_NAMES[id] == storedName
    val formerColors = if (builtIn == null) emptyList() else FORMER_COLORS[id] ?: emptyList()
    val bg = parseColor(t["bg"], base.bg)
    val fg = parseColor(t["fg"], base.fg)
    return ReadingTheme(
        id = id,
        name = if (storedName.isNotEmpty() && !renamed) storedName else base.name.ifEmpty { "My theme" },
        bg = if (formerColors.any { it.first == bg }) base.bg else bg,
        fg = if (formerColors.any { it.second == fg }) base.fg else fg,
        paper = parsePaper(t["paper"], base.paper),
        paperScale = wholeWithin(t["paperScale"], 50, 200, base.paperScale),
        vignette = wholeWithin(t["vignette"], 0, 100, base.vignette),
        ink = parseInk(t["ink"], base.ink),
        inkStrength = wholeWithin(t["inkStrength"], 0, 100, base.inkStrength),
        textOpacity = wholeWithin(t["textOpacity"], 40, 100, base.textOpacity),
        builtIn = builtIn != null,
        paperSwatches = parseSwatches(t["paperSwatches"]),
        textSwatches = parseSwatches(t["textSwatches"]),
    )
}

/** Three stored colors, or null. */
private fun parseSwatches(value: Any?): List<String>? {
    if (value !is List<*> || value.size != 3) return null
    val colors = value.map { parseColor(it, "") }
    return if (colors.all { it.isNotEmpty() }) colors else null
}

/** A theme's paper and ink as one of the LOOKS: how effects stored outside the themes in older settings move in. */
fun onLook(t: ReadingTheme): ReadingTheme {
    val look = lookOf(t.paper, t.ink) ?: return t
    return t.copy(
        paper = look.paper,
        ink = look.ink,
        inkStrength = if (t.ink == "none") 0 else t.inkStrength,
    )
}

/** The stored theme list: the built-in ones (as edited) first, then the reader's own (40 at most). */
fun parseThemes(value: Any?): List<ReadingTheme> {
    val stored = value as? List<*> ?: emptyList<Any?>()
    val byId = HashMap<String, Any?>()
    for (t in stored) {
        val id = (t as? Map<*, *>)?.get("id")
        if (id is String) byId[id] = t
    }
    fun isOwnId(id: Any?) = id is String && BUILT_IN_THEMES.none { it.id == id } && id !in RETIRED_THEMES
    val builtIns = BUILT_IN_THEMES.map { parseTheme(byId[it.id], it) ?: it }
    val own = stored
        .filter { isOwnId((it as? Map<*, *>)?.get("id")) }
        .mapNotNull { parseTheme(it, null) }
        .take(40)
    return builtIns + own
}

/** A theme by id, or the first one (White) when it is gone. */
fun findTheme(themes: List<ReadingTheme>, id: String): ReadingTheme = themes.firstOrNull { it.id == id } ?: themes.firstOrNull() ?: WHITE
