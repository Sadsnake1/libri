package libri.core.reader

import libri.core.dict.DEFINITION_LANGUAGES
import libri.core.dict.parseDictLanguages
import libri.core.library.SHELF_TYPES
import libri.core.library.ShelfSort
import libri.core.library.ShelfView
import libri.core.library.parseShelfSort
import libri.core.stats.FINISHED_SORTS
import libri.core.stats.FinishedSort
import libri.core.util.keepUnknown
import java.math.BigDecimal
import java.math.RoundingMode

/* The reader's and the app's settings, saved as one record. Stored keys never change: old settings must still load. */

/** The bundled fonts. A stored one that is not among them ("libron", say) reads as the default, Literata. */
object BuiltInFont {
    const val LITERATA = "literata"
    const val SANS = "sans"
    const val BASKERVILLE = "baskerville"
    const val MERRIWEATHER = "merriweather"
    /** Latin letters only. */
    const val READERLY = "readerly"
    /** Latin letters only. */
    const val LEXEND = "lexend"
    /** The phone's own sans. */
    const val PHONE = "phone"
}

/** As the phone is set, always with the phone, or held upright or sideways. */
object Orientation {
    const val SYSTEM = "system"
    const val AUTO = "auto"
    const val PORTRAIT = "portrait"
    const val LANDSCAPE = "landscape"
    val VALUES = listOf(SYSTEM, AUTO, PORTRAIT, LANDSCAPE)
}

/** How a page of text moves as it turns. PDFs slide. */
object TurnAnimation {
    const val SLIDE = "slide"
    const val CURL = "curl"
    const val NONE = "none"
    val VALUES = listOf(SLIDE, CURL, NONE)
}

/** The share screen's boards. */
object ShareBoard {
    const val WALL = "wall"
    const val TIERS = "tiers"
    const val YEAR = "year"
    const val ONE = "one"
    val VALUES = listOf(WALL, TIERS, YEAR, ONE)
}

data class AppSettings(
    val theme: String,
    /** The built-in themes, as edited, then the reader's own. */
    val themes: List<ReadingTheme>,
    /** A BuiltInFont, or CUSTOM_PREFIX + a fonts-folder family. */
    val font: String,
    /** CSS px. */
    val fontSize: Double,
    /** 300–700; a font with only a regular and a bold takes the nearer. */
    val fontWeight: Double,
    /** Hundredths of an em. */
    val letterSpacing: Double,
    /** Hundredths of an em, added to the font's own. */
    val wordSpacing: Double,
    val lineHeight: Double,
    /** Space after each paragraph, in CSS px. */
    val paragraphSpacing: Double,
    /** First-line indent, in ems. */
    val paragraphIndent: Double,
    /** CSS px. */
    val marginLeft: Double,
    val marginRight: Double,
    val marginTop: Double,
    val marginBottom: Double,
    val justify: Boolean,
    val hyphenate: Boolean,
    val volumeKeys: Boolean,
    /** Volume up turns forward; by default down does. */
    val volumeUpForward: Boolean = false,
    /** The themes the day/night button switches between. */
    val dayTheme: String,
    val nightTheme: String,
    /** 0–1 (the phone gets 1% at least), or null to follow the system. */
    val brightness: Double?,
    /** The brightness last set by hand, shown and taken again while the system's is followed. */
    val brightnessHand: Double,
    /** Taps turn pages; else every tap opens the menus. */
    val tapToTurn: Boolean,
    /** TapZones. */
    val tapZones: String,
    val swipeToTurn: Boolean,
    /** A TurnAnimation. */
    val turnAnimation: String,
    /** A reflowing book's text scrolls, and still turns a screen at a time by taps, swipes and keys. */
    val scrollText: Boolean,
    /** With the text scrolled, side taps still turn a screen at a time; off, a tap opens the menus. */
    val scrollTaps: Boolean,
    /** "ltr" or "rtl" for every book; a book that reads right to left, or a PDF or comic with its own, keeps its own. */
    val pageDirection: String,
    val keepScreenOn: Boolean,
    /** The E-ink switch: nothing animates and a page is shown once, complete. Turned on with withStillScreen. */
    val stillScreen: Boolean = false,
    /** E-ink was offered on the first shelf (a maker of e-ink readers, EinkMakers): it is not offered again. */
    val stillScreenAsked: Boolean = false,
    /** The phone's bar stays while an ebook is read; off, it shows only with the reader's bar. */
    val statusBarWhileReading: Boolean,
    /** An Orientation, for the whole app. */
    val orientation: String,
    val nightLights: NightLights,
    val dropCaps: Boolean,
    /** What the status bar under the page shows at each place (StatusItem). */
    val statusLeft: String,
    val statusMiddle: String,
    val statusRight: String,
    /** The status bar's font (a StatusFont, a BuiltInFont or a fonts-folder family), size in px (whole) and weight. */
    val statusFont: String,
    val statusSize: Double,
    val statusWeight: Double = 400.0,
    val progressBar: Boolean = false,
    /** A second status line, over the text (StatusItem); none at first. */
    val statusTopLeft: String = StatusItem.NONE,
    val statusTopMiddle: String = StatusItem.NONE,
    val statusTopRight: String = StatusItem.NONE,
    /** PDFs and comics: a PageFit, a PageSpread and a PageMove. */
    val pageFit: String,
    val pageSpread: String,
    val pageMove: String,
    /** The order of the Read and Listen shelves (ShelfSort), and whether turned round. */
    val bookSort: String,
    val audioSort: String,
    val bookSortReverse: Boolean,
    val audioSortReverse: Boolean,
    /** ShelfView. */
    val shelfView: String,
    /** The file kinds the Read shelf leaves out (ShelfType); empty shows all. */
    val shelfHiddenTypes: List<String>,
    val audioView: String,
    /** The file types the Listen shelf leaves out (audioType: "m4b", "mp3", "audio" for none); empty shows all. */
    val audioHiddenTypes: List<String>,
    /** Reviews as a grid or a list, a FinishedSort, and whether turned round. */
    val finishedView: String,
    val finishedSort: String,
    val finishedSortReverse: Boolean,
    /** The ShareBoard used last. */
    val shareBoard: String,
    /** The Read and Listen pages; at least one is on. */
    val books: Boolean,
    val audiobooks: Boolean,
    /** The fonts on the Text sheet's wheel by choice name ("custom:Name" for the folder's); one at least. */
    val wheelFonts: List<String>,
    /** 'auto' (the book's own language where its Wiktionary can be read, else English) or a language code. */
    val dictLanguage: String,
    /** A selection is looked up online as the popup opens; off, nothing is sent. */
    val lookUpWords: Boolean,
    /** ML Kit's language code; "" until the reader picks one. */
    val translateTo: String,
    /** The languages offered for definitions (dict/Ticked.kt); null until the reader ticks any. */
    val dictLanguages: List<String>?,
    /** Run Libri Run's best score, kept here so a backup carries it. */
    val runLibriRunBest: Int,
    /** Which form the stored settings were saved in (parseSettings reads the older ones). */
    val settingsVersion: Int,
    /** The app's own look, Day (false) or Night (true); null until chosen, then it follows the half read in. */
    val uiNight: Boolean? = null,
) {
    /** Every field under its name: what parseSettings reads back. */
    fun toJson(): Map<String, Any?> = linkedMapOf(
        "theme" to theme,
        "themes" to themes.map { it.toJson() },
        "font" to font,
        "fontSize" to fontSize,
        "fontWeight" to fontWeight,
        "letterSpacing" to letterSpacing,
        "wordSpacing" to wordSpacing,
        "lineHeight" to lineHeight,
        "paragraphSpacing" to paragraphSpacing,
        "paragraphIndent" to paragraphIndent,
        "marginLeft" to marginLeft,
        "marginRight" to marginRight,
        "marginTop" to marginTop,
        "marginBottom" to marginBottom,
        "justify" to justify,
        "hyphenate" to hyphenate,
        "volumeKeys" to volumeKeys,
        "volumeUpForward" to volumeUpForward,
        "dayTheme" to dayTheme,
        "nightTheme" to nightTheme,
        "brightness" to brightness,
        "brightnessHand" to brightnessHand,
        "tapToTurn" to tapToTurn,
        "tapZones" to tapZones,
        "swipeToTurn" to swipeToTurn,
        "turnAnimation" to turnAnimation,
        "scrollText" to scrollText,
        "scrollTaps" to scrollTaps,
        "pageDirection" to pageDirection,
        "keepScreenOn" to keepScreenOn,
        "stillScreen" to stillScreen,
        "stillScreenAsked" to stillScreenAsked,
        "statusBarWhileReading" to statusBarWhileReading,
        "orientation" to orientation,
        "nightLights" to nightLights.toJson(),
        "dropCaps" to dropCaps,
        "statusLeft" to statusLeft,
        "statusMiddle" to statusMiddle,
        "statusRight" to statusRight,
        "statusFont" to statusFont,
        "statusSize" to statusSize,
        "statusWeight" to statusWeight,
        "progressBar" to progressBar,
        "statusTopLeft" to statusTopLeft,
        "statusTopMiddle" to statusTopMiddle,
        "statusTopRight" to statusTopRight,
        "pageFit" to pageFit,
        "pageSpread" to pageSpread,
        "pageMove" to pageMove,
        "bookSort" to bookSort,
        "audioSort" to audioSort,
        "bookSortReverse" to bookSortReverse,
        "audioSortReverse" to audioSortReverse,
        "shelfView" to shelfView,
        "shelfHiddenTypes" to ArrayList(shelfHiddenTypes),
        "audioView" to audioView,
        "audioHiddenTypes" to ArrayList(audioHiddenTypes),
        "finishedView" to finishedView,
        "finishedSort" to finishedSort,
        "finishedSortReverse" to finishedSortReverse,
        "shareBoard" to shareBoard,
        "books" to books,
        "audiobooks" to audiobooks,
        "wheelFonts" to wheelFonts,
        "dictLanguage" to dictLanguage,
        "lookUpWords" to lookUpWords,
        "translateTo" to translateTo,
        "dictLanguages" to dictLanguages,
        "runLibriRunBest" to runLibriRunBest,
        "settingsVersion" to settingsVersion,
        "uiNight" to uiNight,
    )
}

private const val SETTINGS_VERSION = 6

data class SliderRange(val min: Double, val max: Double, val step: Double)

/** The keys of RANGES. */
object RangeKey {
    const val FONT_SIZE = "fontSize"
    const val FONT_WEIGHT = "fontWeight"
    const val LETTER_SPACING = "letterSpacing"
    const val WORD_SPACING = "wordSpacing"
    const val LINE_HEIGHT = "lineHeight"
    const val PARAGRAPH_SPACING = "paragraphSpacing"
    const val PARAGRAPH_INDENT = "paragraphIndent"
    const val MARGIN_LEFT = "marginLeft"
    const val MARGIN_RIGHT = "marginRight"
    const val MARGIN_TOP = "marginTop"
    const val MARGIN_BOTTOM = "marginBottom"
    const val PAPER_SCALE = "paperScale"
    const val VIGNETTE = "vignette"
    const val INK_STRENGTH = "inkStrength"
    const val STATUS_SIZE = "statusSize"
    const val STATUS_WEIGHT = "statusWeight"
}

val RANGES: Map<String, SliderRange> = linkedMapOf(
    RangeKey.FONT_SIZE to SliderRange(10.0, 40.0, 0.1),
    RangeKey.FONT_WEIGHT to SliderRange(300.0, 800.0, 10.0),
    RangeKey.LETTER_SPACING to SliderRange(-5.0, 20.0, 1.0),
    RangeKey.WORD_SPACING to SliderRange(-10.0, 60.0, 2.0),
    RangeKey.LINE_HEIGHT to SliderRange(1.0, 2.6, 0.05),
    RangeKey.PARAGRAPH_SPACING to SliderRange(0.0, 40.0, 1.0),
    RangeKey.PARAGRAPH_INDENT to SliderRange(0.0, 4.0, 0.1),
    RangeKey.MARGIN_LEFT to SliderRange(0.0, 96.0, 1.0),
    RangeKey.MARGIN_RIGHT to SliderRange(0.0, 96.0, 1.0),
    RangeKey.MARGIN_TOP to SliderRange(0.0, 120.0, 1.0),
    RangeKey.MARGIN_BOTTOM to SliderRange(0.0, 120.0, 1.0),
    // The percent the tiles are drawn at, shown as 0 to 100% (formatSetting); past twice, most papers grow too coarse.
    RangeKey.PAPER_SCALE to SliderRange(50.0, 200.0, 15.0),
    RangeKey.VIGNETTE to SliderRange(0.0, 100.0, 5.0),
    RangeKey.INK_STRENGTH to SliderRange(0.0, 100.0, 5.0),
    // Whole sizes only: a stored 10.5 reads as 11.
    RangeKey.STATUS_SIZE to SliderRange(9.0, 16.0, 1.0),
    RangeKey.STATUS_WEIGHT to SliderRange(300.0, 800.0, 10.0),
)

/** The status bar's font: these, a reading font, or a fonts-folder one ("custom:Name"). */
object StatusFont {
    const val SYSTEM = "system"
    const val UI = "ui"
    const val LITERATA = BuiltInFont.LITERATA
}

private val STATUS_FONTS = listOf(StatusFont.SYSTEM, StatusFont.UI, StatusFont.LITERATA)

val FONT_LABELS: Map<String, String> = linkedMapOf(
    BuiltInFont.LITERATA to "Literata",
    BuiltInFont.READERLY to "Readerly",
    BuiltInFont.BASKERVILLE to "Libre Baskerville",
    BuiltInFont.MERRIWEATHER to "Merriweather",
    BuiltInFont.SANS to "Atkinson Hyperlegible Next",
    BuiltInFont.LEXEND to "Lexend",
    BuiltInFont.PHONE to "The phone's font",
)

/** The reading fonts' names on the wheels, shortened to fit. */
val FONT_WHEEL_LABELS: Map<String, String> = LinkedHashMap(FONT_LABELS).apply {
    put(BuiltInFont.BASKERVILLE, "Baskerville")
    put(BuiltInFont.SANS, "Atkinson")
}

private val BUILT_IN_FONTS: List<String> = FONT_LABELS.keys.toList()

val DEFAULT_SETTINGS = AppSettings(
    // Night first, on true Black: the page off on an OLED screen, gray text, no ink, no paper (Pavel, 20 December).
    theme = "black",
    themes = BUILT_IN_THEMES,
    font = BuiltInFont.LITERATA,
    fontSize = 18.0,
    fontWeight = 400.0,
    letterSpacing = 0.0,
    wordSpacing = 0.0,
    lineHeight = 1.5,
    paragraphSpacing = 0.0,
    paragraphIndent = 2.0,
    marginLeft = 20.0,
    marginRight = 20.0,
    marginTop = 24.0,
    marginBottom = 12.0,
    justify = true,
    hyphenate = true,
    volumeKeys = true,
    dayTheme = "cream",
    nightTheme = "black",
    brightness = null,
    brightnessHand = 0.5,
    tapToTurn = true,
    tapZones = TapZones.SIDES,
    swipeToTurn = true,
    turnAnimation = TurnAnimation.SLIDE,
    pageDirection = PageDirection.LTR,
    keepScreenOn = true,
    statusBarWhileReading = true,
    orientation = Orientation.SYSTEM,
    nightLights = DEFAULT_NIGHT_LIGHTS,
    dropCaps = true,
    statusLeft = StatusItem.CHAPTER_PAGE,
    statusMiddle = StatusItem.NONE,
    statusRight = StatusItem.PERCENT,
    statusFont = StatusFont.SYSTEM,
    statusSize = 11.0,
    pageFit = PageFit.WIDTH,
    pageSpread = PageSpread.AUTO,
    pageMove = PageMove.DOWN,
    scrollText = false,
    scrollTaps = true,
    bookSort = ShelfSort.RECENT,
    audioSort = ShelfSort.RECENT,
    bookSortReverse = false,
    audioSortReverse = false,
    shelfView = ShelfView.GRID,
    shelfHiddenTypes = emptyList(),
    audioView = ShelfView.GRID,
    audioHiddenTypes = emptyList(),
    finishedView = ShelfView.GRID,
    finishedSort = FinishedSort.STARS,
    finishedSortReverse = false,
    shareBoard = ShareBoard.WALL,
    books = true,
    audiobooks = true,
    wheelFonts = listOf(BuiltInFont.LITERATA, BuiltInFont.READERLY, BuiltInFont.BASKERVILLE, BuiltInFont.MERRIWEATHER, BuiltInFont.SANS),
    dictLanguage = "auto",
    lookUpWords = true,
    translateTo = "",
    dictLanguages = null,
    runLibriRunBest = 0,
    settingsVersion = SETTINGS_VERSION,
)

/** The theme on the page, and whether it is a night one. */
data class ThemeInUse(val theme: ReadingTheme, val dark: Boolean)

fun themeOf(s: AppSettings): ThemeInUse {
    val t = findTheme(s.themes, s.theme)
    return ThemeInUse(t, isDark(t))
}

/** The family name of a fonts-folder choice, or null for a bundled font. */
fun customFamily(font: String): String? = if (font.startsWith(CUSTOM_PREFIX)) font.substring(CUSTOM_PREFIX.length) else null

/** The alphabets some of the shipped fonts lack (all but Literata and the phone's own). */
object Script {
    const val CYRILLIC = "cyrillic"
    const val GREEK = "greek"
}

private val CYRILLIC_LANGUAGES = setOf("ru", "rus", "uk", "ukr", "be", "bel", "bg", "bul", "mk", "mkd", "kk", "kaz", "ky", "kir", "tg", "tgk", "mn", "mon", "ba", "bak",
    "tt", "tat", "cv", "chv", "sah", "os", "oss", "ab", "abk", "ce", "che")

/** [Script.CYRILLIC] or [Script.GREEK] when a book's language is written in it; null for any other. */
fun scriptOf(language: String): String? {
    val tag = language.trim().lowercase().replace('_', '-')
    val lang = tag.substringBefore('-')
    // Serbian is written in both alphabets: its Latin form says so (sr-Latn).
    if (lang == "sr" || lang == "srp") return if ("latn" in tag.split('-')) null else Script.CYRILLIC
    if (lang in CYRILLIC_LANGUAGES) return Script.CYRILLIC
    if (lang == "el" || lang == "ell" || lang == "gre" || lang == "grc") return Script.GREEK
    return null
}

/** Whether a font has Cyrillic and Greek letters ([scriptOf]): Literata and the phone's do, a folder one is taken to. */
fun fontHas(font: String): Boolean =
    font == BuiltInFont.LITERATA || font == BuiltInFont.PHONE || customFamily(font) != null

/** The bundled font chosen, or null for a fonts-folder one. */
fun builtInFont(font: String): String? = if (customFamily(font) == null) font else null

/** The wheel's list with a font put on or taken off; the last one stays. */
fun withWheelFont(list: List<String>, font: String): List<String> {
    val next = if (font in list) list.filter { it != font } else list + font
    return next.ifEmpty { list }
}

/** A value snapped to its slider's step and bounds, float noise cleaned; `key` is a RangeKey. */
fun snap(key: String, value: Double): Double {
    val (min, max, step) = RANGES.getValue(key)
    val stepped = Math.round((value - min) / step) * step + min
    val clamped = minOf(max, maxOf(min, stepped))
    return Math.round(clamped * 1000) / 1000.0
}

// ---------- Reading what is stored ----------

private fun oneOf(known: List<String>, value: Any?, fallback: String): String = known.firstOrNull { it == value } ?: fallback

private fun finite(value: Any?): Double? = (value as? Number)?.toDouble()?.takeIf { it.isFinite() }

private fun numberOr(value: Any?, fallback: Double): Double = finite(value) ?: fallback

/** A stored share, 0 to 1; null for anything but a number. */
private fun parseShare(value: Any?): Double? = finite(value)?.let { minOf(1.0, maxOf(0.0, it)) }

private fun isFolderFont(value: String): Boolean = value.startsWith(CUSTOM_PREFIX) && value.length > CUSTOM_PREFIX.length

private fun parseFont(value: Any?, fallback: String): String {
    if (value !is String) return fallback
    return if (isFolderFont(value)) value else oneOf(BUILT_IN_FONTS, value, fallback)
}

private fun parseStatusFont(value: Any?, fallback: String): String {
    // Older names for the serif.
    if (value == "serif" || value == "georgia") return BuiltInFont.LITERATA
    if (value !is String) return fallback
    if (value in FONT_LABELS) return value
    return if (isFolderFont(value)) value else oneOf(STATUS_FONTS, value, fallback)
}

/** The wheel's known fonts, once each; the default when none is usable. */
private fun parseWheelFonts(value: Any?, fallback: List<String>): List<String> {
    if (value !is List<*>) return fallback
    val kept = value.filterIsInstance<String>().filterTo(LinkedHashSet()) { x -> x in BUILT_IN_FONTS || isFolderFont(x) }
    return if (kept.isNotEmpty()) kept.toList() else fallback
}

/** A whole number of 0 or more; anything else is 0. */
fun parseBest(value: Any?): Int {
    val n = finite(value) ?: return 0
    return if (n > 0) Math.floor(n).coerceAtMost(Int.MAX_VALUE.toDouble()).toInt() else 0
}

/** Settings from before themes kept one paper and ink for all: they move onto the theme in use. */
private fun migrateEffects(themes: List<ReadingTheme>, v: Map<*, *>): List<ReadingTheme> {
    if (v["themes"] is List<*> || (!v.containsKey("paper") && !v.containsKey("ink"))) return themes
    val id = v["theme"] as? String ?: "dark"
    // Whole, as the theme keeps it; the next reading of the themes bounds it.
    fun strength(value: Any?, fallback: Int): Int =
        finite(value)?.let { Math.round(it).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt() } ?: fallback
    return themes.map { t ->
        if (t.id == id) {
            onLook(
                t.copy(
                    paper = parsePaper(v["paper"], t.paper),
                    ink = parseInk(v["ink"], t.ink),
                    inkStrength = strength(v["inkStrength"], t.inkStrength),
                ),
            )
        } else {
            t
        }
    }
}

/** A value as JavaScript's Number() reads it: the stored settings' version is read so. */
private fun looseNumber(value: Any?): Double = when (value) {
    null -> 0.0
    is Number -> value.toDouble()
    is Boolean -> if (value) 1.0 else 0.0
    is String -> value.trim().let { if (it.isEmpty()) 0.0 else it.toDoubleOrNull() ?: Double.NaN }
    is List<*> -> when (value.size) {
        0 -> 0.0
        1 -> looseNumber(value[0]?.let { if (it is List<*> || it is Map<*, *>) it else it.toString() } ?: "")
        else -> Double.NaN
    }
    else -> Double.NaN
}

private val TRANSLATE_CODE = Regex("^[a-z]{2,3}$")

/** Reads stored settings, keeping valid fields and defaulting the rest. */
fun parseSettings(value: Any?): AppSettings {
    val v: Map<*, *> = value as? Map<*, *> ?: emptyMap<String, Any?>()
    val d = DEFAULT_SETTINGS
    fun savedBefore(version: Int) = !(looseNumber(v["settingsVersion"]) >= version)
    fun bool(key: String, fallback: Boolean) = v[key] as? Boolean ?: fallback
    fun range(key: String, fallback: Double) = snap(key, numberOr(v[key], fallback))
    fun view(key: String) = if (v[key] == ShelfView.LIST) ShelfView.LIST else ShelfView.GRID

    val themes = migrateEffects(parseThemes(v["themes"]), v)
    // Settings from before the Black theme have a switch that turns the dark one black.
    fun blackened(id: String) = if (v["amoled"] == true && id == "dark" && themes.any { it.id == "black" }) "black" else id
    fun storedTheme(key: String, fallback: String, suits: (ReadingTheme) -> Boolean): String {
        val id = (v[key] as? String)?.let { retiredTheme(it) }
        return themes.firstOrNull { it.id == id && suits(it) }?.id ?: fallback
    }
    val dayTheme = storedTheme("dayTheme", d.dayTheme) { !isDark(it) }
    val nightTheme = blackened(storedTheme("nightTheme", d.nightTheme) { isDark(it) })

    // Sizes above 40 are a percent of 16 px (older settings).
    val storedSize = v["fontSize"] as? Number
    val fontSize = snap(
        RangeKey.FONT_SIZE,
        if (storedSize != null && storedSize.toDouble() > 40) storedSize.toDouble() * 16 / 100 else numberOr(storedSize, d.fontSize),
    )
    // Before version 5 'sans' was the app's own sans: it, and the 13 px it came with, take the present defaults.
    val formerStatusSans = v["statusFont"] == BuiltInFont.SANS && savedBefore(5)
    // The old statusTop moved the status line over the page: its places become the top line's, the bottom one empty.
    val bottomLeft = oneOf(STATUS_ITEMS, v["statusLeft"], d.statusLeft)
    val bottomMiddle = oneOf(STATUS_ITEMS, v["statusMiddle"], d.statusMiddle)
    val bottomRight = oneOf(STATUS_ITEMS, v["statusRight"], d.statusRight)
    val movedUp = v["statusTop"] == true && v["statusTopLeft"] == null && v["statusTopMiddle"] == null && v["statusTopRight"] == null
    val storedSpacing = v["paragraphSpacing"] as? Number
    val bookSort = v["bookSort"]

    return AppSettings(
        theme = blackened(storedTheme("theme", d.theme) { true }),
        themes = themes,
        font = parseFont(v["font"], d.font),
        fontSize = fontSize,
        fontWeight = range(RangeKey.FONT_WEIGHT, d.fontWeight),
        letterSpacing = range(RangeKey.LETTER_SPACING, d.letterSpacing),
        wordSpacing = range(RangeKey.WORD_SPACING, d.wordSpacing),
        lineHeight = range(RangeKey.LINE_HEIGHT, d.lineHeight),
        // A percent of the letters' size before version 6.
        paragraphSpacing = if (savedBefore(6) && storedSpacing != null) {
            snap(RangeKey.PARAGRAPH_SPACING, Math.round(storedSpacing.toDouble() / 100 * fontSize).toDouble())
        } else {
            range(RangeKey.PARAGRAPH_SPACING, d.paragraphSpacing)
        },
        // The default was 1.5 before version 4: an untouched one takes the present default.
        paragraphIndent = if (savedBefore(4) && (v["paragraphIndent"] as? Number)?.toDouble() == 1.5) d.paragraphIndent else range(RangeKey.PARAGRAPH_INDENT, d.paragraphIndent),
        marginLeft = range(RangeKey.MARGIN_LEFT, d.marginLeft),
        marginRight = range(RangeKey.MARGIN_RIGHT, d.marginRight),
        marginTop = range(RangeKey.MARGIN_TOP, d.marginTop),
        marginBottom = range(RangeKey.MARGIN_BOTTOM, d.marginBottom),
        justify = bool("justify", d.justify),
        hyphenate = bool("hyphenate", d.hyphenate),
        volumeKeys = bool("volumeKeys", d.volumeKeys),
        volumeUpForward = bool("volumeUpForward", d.volumeUpForward),
        books = bool("books", d.books) || !bool("audiobooks", d.audiobooks),
        audiobooks = bool("audiobooks", d.audiobooks),
        dayTheme = dayTheme,
        nightTheme = nightTheme,
        brightness = parseShare(v["brightness"]),
        brightnessHand = parseShare(v["brightnessHand"]) ?: parseShare(v["brightness"]) ?: d.brightnessHand,
        // One way to turn pages always stays on.
        tapToTurn = bool("tapToTurn", d.tapToTurn) || !bool("swipeToTurn", d.swipeToTurn),
        swipeToTurn = bool("swipeToTurn", d.swipeToTurn),
        tapZones = oneOf(TAP_ZONES, v["tapZones"], d.tapZones),
        turnAnimation = oneOf(TurnAnimation.VALUES, v["turnAnimation"], d.turnAnimation),
        pageDirection = if (v["pageDirection"] == PageDirection.RTL) PageDirection.RTL else PageDirection.LTR,
        keepScreenOn = bool("keepScreenOn", d.keepScreenOn),
        stillScreen = bool("stillScreen", d.stillScreen),
        stillScreenAsked = bool("stillScreenAsked", d.stillScreenAsked),
        statusBarWhileReading = bool("statusBarWhileReading", d.statusBarWhileReading),
        orientation = oneOf(Orientation.VALUES, v["orientation"], d.orientation),
        nightLights = parseNightLights(v),
        dropCaps = bool("dropCaps", d.dropCaps),
        statusLeft = if (movedUp) StatusItem.NONE else bottomLeft,
        statusMiddle = if (movedUp) StatusItem.NONE else bottomMiddle,
        statusRight = if (movedUp) StatusItem.NONE else bottomRight,
        statusFont = if (formerStatusSans) d.statusFont else parseStatusFont(v["statusFont"], d.statusFont),
        statusSize = if (formerStatusSans && (v["statusSize"] as? Number)?.toDouble() == 13.0) d.statusSize else range(RangeKey.STATUS_SIZE, d.statusSize),
        statusWeight = range(RangeKey.STATUS_WEIGHT, d.statusWeight),
        pageFit = parsePageFit(v["pageFit"], v["pageMove"], v["pageScroll"]),
        pageSpread = oneOf(PageSpread.VALUES, v["pageSpread"], d.pageSpread),
        pageMove = parsePageMove(v["pageMove"], v["pageScroll"], d.pageMove),
        scrollText = bool("scrollText", d.scrollText) || v["pageTurn"] == "scroll",
        scrollTaps = bool("scrollTaps", d.scrollTaps),
        progressBar = bool("progressBar", d.progressBar),
        statusTopLeft = if (movedUp) bottomLeft else oneOf(STATUS_ITEMS, v["statusTopLeft"], d.statusTopLeft),
        statusTopMiddle = if (movedUp) bottomMiddle else oneOf(STATUS_ITEMS, v["statusTopMiddle"], d.statusTopMiddle),
        statusTopRight = if (movedUp) bottomRight else oneOf(STATUS_ITEMS, v["statusTopRight"], d.statusTopRight),
        bookSort = parseShelfSort(bookSort, d.bookSort),
        audioSort = parseShelfSort(v["audioSort"], d.audioSort),
        // A stored sort by series or collection reads as Recently read, its usual way round.
        bookSortReverse = bookSort != "series" && bookSort != "collection" && bool("bookSortReverse", d.bookSortReverse),
        audioSortReverse = bool("audioSortReverse", d.audioSortReverse),
        shelfView = view("shelfView"),
        shelfHiddenTypes = (v["shelfHiddenTypes"] as? List<*>)?.filterIsInstance<String>()?.filter { it in SHELF_TYPES }?.distinct() ?: d.shelfHiddenTypes,
        audioView = view("audioView"),
        audioHiddenTypes = (v["audioHiddenTypes"] as? List<*>)?.filterIsInstance<String>()?.map { it.lowercase() }?.filter { it.isNotBlank() }?.distinct()
            ?: d.audioHiddenTypes,
        finishedView = view("finishedView"),
        finishedSort = oneOf(FINISHED_SORTS, v["finishedSort"], d.finishedSort),
        finishedSortReverse = bool("finishedSortReverse", d.finishedSortReverse),
        shareBoard = oneOf(ShareBoard.VALUES, v["shareBoard"], d.shareBoard),
        wheelFonts = parseWheelFonts(v["wheelFonts"], d.wheelFonts),
        dictLanguage = (v["dictLanguage"] as? String)?.takeIf { it == "auto" || it in DEFINITION_LANGUAGES } ?: d.dictLanguage,
        lookUpWords = bool("lookUpWords", d.lookUpWords),
        translateTo = (v["translateTo"] as? String)?.takeIf { TRANSLATE_CODE.matches(it) } ?: d.translateTo,
        dictLanguages = parseDictLanguages(v["dictLanguages"]),
        runLibriRunBest = parseBest(v["runLibriRunBest"]),
        // A later version's number is kept, so it does not upgrade these settings again.
        settingsVersion = maxOf(SETTINGS_VERSION, looseNumber(v["settingsVersion"]).takeIf { !it.isNaN() }?.toInt() ?: 0),
        uiNight = v["uiNight"] as? Boolean,
    )
}

/** Settings to store: `s`, with every field a later version wrote in `stored` (on disk) kept; [RETIRED_SETTINGS] go. */
fun settingsRecord(s: AppSettings, stored: Any?): Map<String, Any?> = keepUnknown(stored, s.toJson(), SETTINGS_FIELDS)

/** Fields older versions wrote that are not written again (some read once by parseSettings); they go at the next save. */
private val RETIRED_SETTINGS = setOf(
    "amoled", "breakMinutes", "pageScroll", "ink", "inkStrength", "paper", "paperStrength",
    "statusTop", "scanContrast", "engines", "shareHidden", "look", "appMode", "appDay", "appNight", "appTheme", "readerToolOrder", "dayStart", "nightStart",
    "ownTiers", "shareOwnTiers", "twoColumns", "welcomed", "pageTurn",
)

private val SETTINGS_FIELDS: Set<String> by lazy { DEFAULT_SETTINGS.toJson().keys + RETIRED_SETTINGS }

/** How a slider value of RangeKey `key` reads; pixels are the bare number. */
fun formatSetting(key: String, value: Double): String = when (key) {
    RangeKey.PAPER_SCALE -> {
        // Its range read as 0 to 100%.
        val r = RANGES.getValue(RangeKey.PAPER_SCALE)
        "${Math.round((value - r.min) / (r.max - r.min) * 100)}%"
    }
    RangeKey.INK_STRENGTH -> "${jsNumber(value)}%"
    RangeKey.LINE_HEIGHT -> jsFixed(value, 2).removeSuffix("0")
    RangeKey.PARAGRAPH_INDENT -> jsFixed(value, 1)
    RangeKey.VIGNETTE -> if (value == 0.0) "Off" else "${jsNumber(value)}%"
    else -> jsNumber(value)
}

// ---------- Numbers as JavaScript writes them (stored keys and shown values depend on it) ----------

/** 18, 12.5, 0.03 (never "18.0"). */
internal fun jsNumber(value: Double): String = when {
    value.isNaN() -> "NaN"
    value.isInfinite() -> if (value > 0) "Infinity" else "-Infinity"
    value == Math.rint(value) && Math.abs(value) < 1e21 -> BigDecimal(value).toPlainString()
    else -> value.toString().let { if ('E' in it) BigDecimal(it).toPlainString() else it }
}

/** `digits` decimals as toFixed writes them: the exact double rounded half up ("%.2f" differs at a tie). */
internal fun jsFixed(value: Double, digits: Int): String = when {
    value.isNaN() -> "NaN"
    value < 0 -> "-" + jsFixed(-value, digits)
    else -> BigDecimal(value).setScale(digits, RoundingMode.HALF_UP).toPlainString()
}
