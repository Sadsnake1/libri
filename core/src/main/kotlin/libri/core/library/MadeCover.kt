package libri.core.library

import libri.core.util.Hash
import libri.core.util.JS_SPACE_RUN

/*
 * A cover for a book that has none, from its title and author alone, so it is the same everywhere. Only what to draw,
 * in a box 60 units wide (app/library/MadeCoverPainter.kt draws it). Nothing is stored.
 */

object MadeDesign {
    const val FRAME = "frame"
    const val BAND = "band"
    const val SUN = "sun"
    const val CORNER = "corner"
    const val LETTER = "letter"
    const val STRIPES = "stripes"
}

val MADE_DESIGNS: List<String> = listOf(MadeDesign.FRAME, MadeDesign.BAND, MadeDesign.SUN, MadeDesign.CORNER, MadeDesign.LETTER, MadeDesign.STRIPES)

/** Background, ink and accent. */
private val MADE_PALETTES: List<Triple<String, String, String>> = listOf(
    Triple("#1f4e5a", "#f1e9d6", "#e0a13a"), Triple("#e3b23c", "#1c1b1a", "#b9432f"), Triple("#22273f", "#e8e2d0", "#c8553d"), Triple("#ece3cf", "#2a2622", "#5d7a4e"),
    Triple("#7b2d3b", "#f3e7d3", "#e8b96a"), Triple("#dcd3c0", "#23364a", "#b5523a"), Triple("#2f5d50", "#f0ead9", "#f0c35a"), Triple("#4a3a66", "#efe6f2", "#e39b6b"),
    Triple("#c9553a", "#fbf1df", "#22273f"), Triple("#f1ead8", "#3a2f28", "#2f6f8a"), Triple("#1c1b1a", "#e9e2d0", "#9c8a5a"), Triple("#b7c9c2", "#1f2f2b", "#c2452f"),
    Triple("#39536e", "#f2ecdd", "#f0b44c"), Triple("#e9dcc4", "#5a2b22", "#2f5d50"), Triple("#5c6b3c", "#f4eedb", "#e6c15a"), Triple("#2a2f36", "#e7e1d2", "#d86f45"),
    Triple("#d9c7a8", "#27313f", "#8a3b2e"), Triple("#8a4f2a", "#f6ecd9", "#22273f"), Triple("#27456b", "#f0e8d8", "#e2a245"),
)

/** A shape to draw, in the cover's units; colors are "#rrggbb". */
sealed class MadeShape {
    abstract val color: String

    data class Rect(val x: Double, val y: Double, val w: Double, val h: Double, override val color: String, val opacity: Double) : MadeShape()
    /** A rectangle's outline, `line` thick. */
    data class Frame(val x: Double, val y: Double, val w: Double, val h: Double, override val color: String, val line: Double) : MadeShape()
    data class Circle(val cx: Double, val cy: Double, val r: Double, override val color: String) : MadeShape()
    /** A filled polygon through `points` (x to y). */
    data class Poly(val points: List<Pair<Double, Double>>, override val color: String) : MadeShape()
    data class Line(val x1: Double, val y1: Double, val x2: Double, val y2: Double, override val color: String, val line: Double, val opacity: Double) : MadeShape()
}

data class MadeText(
    val text: String,
    val x: Double,
    /** The baseline. */
    val y: Double,
    val size: Double,
    val weight: Int,
    /** BOOK (the titles' serif) or UI. */
    val face: String,
    /** START, MIDDLE or END: where `x` is on the line. */
    val anchor: String,
    val color: String,
    val opacity: Double,
    /** Letter spacing, in units. */
    val spacing: Double,
) {
    companion object {
        const val BOOK = "book"
        const val UI = "ui"
        const val START = "start"
        const val MIDDLE = "middle"
        const val END = "end"
    }
}

data class MadeCover(
    /** A MadeDesign. */
    val design: String,
    val width: Double,
    val height: Double,
    val background: String,
    val shapes: List<MadeShape>,
    val texts: List<MadeText>,
)

private const val WIDTH = 60.0
/** A letter's width, of its size: wide enough to keep a line inside the cover in either face. */
private const val LETTER = 0.56
/** Of the type's size. */
private const val LINE_HEIGHT = 1.14
private const val MAX_LINES = 5
/** The most of the cover's height the title takes, by design. */
private val TITLE_ROOM: Map<String, Double> = mapOf(
    MadeDesign.FRAME to 0.4, MadeDesign.BAND to 0.4, MadeDesign.SUN to 0.36, MadeDesign.CORNER to 0.4, MadeDesign.LETTER to 0.36, MadeDesign.STRIPES to 0.3,
)

private val LETTER_OR_DIGIT = Regex("[\\p{L}\\p{N}]")

/** Lines of about `perLine` letters, broken between words; past five lines it ends in an ellipsis. */
fun wrapTitle(title: String, perLine: Int): List<String> {
    val lines = ArrayList<String>()
    var line = ""
    for (word in title.trim().split(JS_SPACE_RUN)) {
        if (line.isNotEmpty() && line.length + 1 + word.length > perLine) {
            lines.add(line)
            line = word
        } else {
            line = if (line.isNotEmpty()) "$line $word" else word
        }
    }
    lines.add(line)
    if (lines.size <= MAX_LINES) return lines
    val kept = ArrayList(lines.subList(0, MAX_LINES))
    kept[MAX_LINES - 1] = "${kept[MAX_LINES - 1].take(maxOf(1, perLine - 1))}…"
    return kept
}

/** An author at the foot stands this far above it, clear of the shelf's progress badge (about 10 units high). */
private const val BADGE_CLEAR = 13.0

/** `ratio`: height over width (1.5 a book, 1 an audiobook). `small` leaves the author out (unreadable under ~40 px). */
fun madeCover(title: String, author: String, ratio: Double = 1.5, small: Boolean = false): MadeCover {
    val height = WIDTH * maxOf(0.6, ratio)
    val hash = Hash.of("$title\n$author")
    fun hashPart(from: Int): Int = hash.substring(from, from + 4).toInt(16)
    val design = MADE_DESIGNS[hashPart(0) % MADE_DESIGNS.size]
    val (background, ink, accent) = MADE_PALETTES[hashPart(4) % MADE_PALETTES.size]

    val name = title.trim().ifEmpty { "?" }
    val lines = wrapTitle(name, if (name.length <= 16) 9 else if (name.length <= 30) 11 else 13)
    val longest = maxOf(1, lines.maxOf { it.length })
    val size = minOf(8.4, 50 / (longest * LETTER), (TITLE_ROOM.getValue(design) * height) / (lines.size * LINE_HEIGHT))
    val lineHeight = size * LINE_HEIGHT
    // From the title's first baseline to its last.
    val titleDrop = (lines.size - 1) * lineHeight
    val fullByline = if (small) "" else author.trim().uppercase()
    val byline = if (fullByline.length <= 22) fullByline else "${fullByline.take(21)}…"

    val shapes = ArrayList<MadeShape>()
    val texts = ArrayList<MadeText>()
    fun addTitle(firstBaseline: Double, color: String, face: String, weight: Int, anchor: String, x: Double) {
        lines.forEachIndexed { i, text -> texts.add(MadeText(text, x, firstBaseline + i * lineHeight, size, weight, face, anchor, color, 1.0, 0.0)) }
    }
    val footAuthor = height - BADGE_CLEAR
    fun addAuthor(y: Double, anchor: String, x: Double) {
        if (byline.isNotEmpty()) texts.add(MadeText(byline, x, y, 3.3, 700, MadeText.UI, anchor, ink, 0.82, 0.35))
    }

    when (design) {
        MadeDesign.FRAME -> {
            shapes.add(MadeShape.Frame(3.5, 3.5, 53.0, height - 7, ink, 0.8))
            shapes.add(MadeShape.Frame(5.2, 5.2, 49.6, height - 10.4, ink, 0.3))
            addTitle(height * 0.36 - titleDrop / 2 + size * 0.35, ink, MadeText.BOOK, 600, MadeText.MIDDLE, 30.0)
            val ornamentY = minOf(height * 0.7, footAuthor - 7.5)
            shapes.add(MadeShape.Poly(listOf(30.0 to ornamentY - 3.2, 33.2 to ornamentY, 30.0 to ornamentY + 3.2, 26.8 to ornamentY), accent))
            shapes.add(MadeShape.Line(16.0, ornamentY, 23.0, ornamentY, ink, 0.5, 1.0))
            shapes.add(MadeShape.Line(37.0, ornamentY, 44.0, ornamentY, ink, 0.5, 1.0))
            addAuthor(footAuthor, MadeText.MIDDLE, 30.0)
        }
        MadeDesign.BAND -> {
            val bandH = lines.size * lineHeight + 7
            val y = height * 0.46 - bandH / 2
            shapes.add(MadeShape.Rect(0.0, y, WIDTH, bandH, ink, 1.0))
            shapes.add(MadeShape.Rect(24.0, y - 8, 12.0, 2.4, accent, 1.0))
            addTitle(y + 3.5 + size * 0.86, background, MadeText.UI, 800, MadeText.MIDDLE, 30.0)
            addAuthor(footAuthor, MadeText.MIDDLE, 30.0)
        }
        MadeDesign.SUN -> {
            // The author under the title; the sun below both, shrunk when a long title leaves less room.
            val under = 7 + size + titleDrop + 6.5
            val r = minOf(height * 0.16, 13.0, (height - 6.5 - under - 2.5) / 2).coerceAtLeast(3.0)
            val cy = maxOf(height * 0.7, under + 2.5 + r)
            val horizonY = minOf(cy + r + 3, height - 1)
            shapes.add(MadeShape.Circle(30.0, cy, r, accent))
            shapes.add(MadeShape.Line(8.0, horizonY, 52.0, horizonY, ink, 0.5, 0.6))
            addTitle(7 + size, ink, MadeText.BOOK, 600, MadeText.MIDDLE, 30.0)
            addAuthor(under, MadeText.MIDDLE, 30.0)
        }
        MadeDesign.CORNER -> {
            shapes.add(MadeShape.Poly(listOf(WIDTH to height, WIDTH to height * 0.54, 18.0 to height), accent))
            addTitle(7 + size, ink, MadeText.UI, 800, MadeText.START, 6.0)
            addAuthor(7 + size + titleDrop + 6.5, MadeText.START, 6.0)
        }
        MadeDesign.LETTER -> {
            val textFoot = 6 + size + titleDrop + (if (byline.isNotEmpty()) 6.5 else 0.0)
            val letterSize = minOf((height * 0.985 - textFoot - 4) / 0.72, 84.0)
            val letter = LETTER_OR_DIGIT.find(name)?.value ?: "?"
            texts.add(MadeText(letter.uppercase(), 57.0, height * 0.985, letterSize, 700, MadeText.BOOK, MadeText.END, accent, 1.0, 0.0))
            addTitle(6 + size, ink, MadeText.BOOK, 600, MadeText.START, 6.0)
            addAuthor(6 + size + titleDrop + 6.5, MadeText.START, 6.0)
        }
        MadeDesign.STRIPES -> {
            // The title low, but high enough for the author under it to clear the badge; the stripes above, shortened to fit.
            val titleBase = maxOf(6 + size + 8.0, minOf(height * 0.52 + size, footAuthor - 6.5 - titleDrop))
            val stripes = (0 until 5).map { 2 + hash[8 + it].digitToInt(16) % 5 }
            val band = minOf(height * 0.34, titleBase - size - 3 - 6).coerceAtLeast(4.0)
            val scale = band / (stripes.sum() + 4 * 2.2)
            var y = 6.0
            stripes.forEachIndexed { i, stripe ->
                shapes.add(MadeShape.Rect(6.0, y, 48.0, stripe * scale, if (i % 2 == 0) accent else ink, if (i % 2 == 0) 1.0 else 0.85))
                y += (stripe + 2.2) * scale
            }
            addTitle(titleBase, ink, MadeText.BOOK, 600, MadeText.MIDDLE, 30.0)
            addAuthor(maxOf(footAuthor, titleBase + titleDrop + 6.5), MadeText.MIDDLE, 30.0)
        }
    }
    return MadeCover(design, WIDTH, height, background, shapes, texts)
}
