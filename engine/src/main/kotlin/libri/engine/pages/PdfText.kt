package libri.engine.pages

import libri.engine.io.ByteSource
import java.io.ByteArrayOutputStream
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * A search's match or a selection on a PDF page, read by [PdfText]: where it starts in the page's text, its rectangles
 * (left, top, right, bottom in points from the shown page's top left), and for a selection its words.
 */
class PdfPageHit(val start: Int, val boxes: FloatArray, val text: String = "")

/**
 * A PDF's page text read from the file itself, for the phones whose PDF code gives none: a page's words and where each
 * letter lies, a search in them, the words under a touch, and the web addresses written in them. Read from the page's
 * content streams and fonts (ISO 32000-1, 8.3 and 9.2 to 9.10). A broken part gives no text of its own, never an error.
 * The page read last is kept. One thread at a time.
 */
class PdfText(private val source: ByteSource) {
    private var file: PdfFile? = null
    private var shut = false
    /** The fonts read, by their dictionary; let go with the file's objects ([PdfFile.trim]), which read new dictionaries. */
    private val fonts = IdentityHashMap<PdfDict, FontSpec>()
    private var keptIndex = -1
    private var kept: PageText? = null

    fun text(page: Int): String = pageText(page).text

    /**
     * Whether a page shows glyphs and gives no words: a font with no way back to its letters (no Unicode map), so its
     * text is unread rather than absent, and a search in it finds nothing for that reason.
     */
    fun unread(page: Int): Boolean = pageText(page).unread

    /** Every match of `query` on a page, in the page's order, case ignored. */
    fun matches(page: Int, query: String): List<PdfPageHit> = if (query.isEmpty()) emptyList() else pageText(page).matches(query)

    /** The words between two points of a page (points from the shown page's top left), or the word at a point. */
    fun select(page: Int, x0: Float, y0: Float, x1: Float, y1: Float): PdfPageHit? = pageText(page).select(x0, y0, x1, y1)

    /** The web and mail addresses written in a page's text, one link for each line an address lies on. */
    fun links(page: Int): List<PdfPageLink> = pageText(page).webLinks()

    /** The file, opened once; null when it cannot be read or is protected, and then never tried again. */
    private fun open(): PdfFile? {
        file?.let { return it }
        if (shut) return null
        // Whatever fails while the file is opened, it has no text: the page then shows without search or selection.
        val f = try { PdfFile(source).takeIf { !it.encrypted } } catch (_: Throwable) { null }
        if (f == null) { shut = true; return null }
        file = f
        return f
    }

    private fun pageText(index: Int): PageText {
        if (index == keptIndex) kept?.let { return it }
        val f = open() ?: return NO_TEXT
        if (f.objectsKept > PdfFile.MOST_OBJECTS) {
            f.trim()
            fonts.clear()
        }
        // A page that cannot be read, whatever the reason, has no text.
        val made = try { readPage(f, index) } catch (_: Throwable) { NO_TEXT }
        keptIndex = index
        kept = made
        return made
    }

    private fun readPage(f: PdfFile, index: Int): PageText {
        val page = f.page(index)
        val box = f.shownBox(page) ?: return NO_TEXT
        val unit = f.number(page.dict["UserUnit"])?.takeIf { it > 0.0 } ?: 1.0
        val content = contentOf(f, page.dict["Contents"]) ?: return NO_TEXT
        if (content.isEmpty()) return NO_TEXT
        val glyphs = GlyphCollector(box, page.turn, unit)
        StreamWalker(f, fonts, glyphs).walk(content, page.resources, IDENTITY.copyOf(), 0)
        return glyphs.build()
    }

    /** A page's content, its streams joined, as much as [MAX_CONTENT] holds; a stream that cannot be read is left out. */
    private fun contentOf(f: PdfFile, contents: Any?): ByteArray? {
        val c = guarded { f.resolve(contents) } ?: return ByteArray(0)
        val parts = when (c) {
            is PdfStream -> listOf(c)
            is List<*> -> c.mapNotNull { guarded { f.stream(it) } }
            else -> return null
        }
        if (parts.isEmpty()) return ByteArray(0)
        val out = ByteArrayOutputStream()
        for (s in parts) {
            val bytes = guarded { f.decoded(s, MAX_CONTENT) } ?: continue
            if (out.size() + bytes.size + 1 > MAX_CONTENT) break
            out.write(bytes)
            out.write(' '.code)
        }
        return out.toByteArray()
    }
}

/** The most a page's content may hold, streams joined. */
private const val MAX_CONTENT = 8 * 1024 * 1024
/** The operators read on a page at most, its forms' included. */
private const val MAX_OPERATORS = 300_000
/** The chars a page's text holds at most. */
private const val MAX_CHARS = 250_000
/** Forms drawn within forms, at most. */
private const val MAX_FORM_DEPTH = 6

private val NO_TEXT = PageText("", FloatArray(0), IntArray(0), emptyList())

/** A page whose glyphs gave no letters. */
private val UNREAD_TEXT = PageText("", FloatArray(0), IntArray(0), emptyList(), unread = true)

/** The transform that changes nothing. Never changed itself: copied into a matrix that is. */
private val IDENTITY = doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)

/** `m` moved by (dx, dy) in its own space, in place: [multiply] of that move and `m`, without a new array. */
private fun moveBy(m: DoubleArray, dx: Double, dy: Double) {
    val e = dx * m[0] + dy * m[2] + m[4]
    val f = dx * m[1] + dy * m[3] + m[5]
    m[4] = e
    m[5] = f
}

/** One line of a page's text: its chars `start until end`, and the box round them. */
private class LineSpan(val start: Int, val end: Int, val left: Float, val top: Float, val right: Float, val bottom: Float)

/**
 * A page's text as read: its chars, each char's box (four numbers: left, top, right, bottom on the shown page) and the
 * line it is on (a '\n' that ends a line is on that line), and the lines.
 */
private class PageText(
    val text: String,
    private val boxes: FloatArray,
    private val linesOf: IntArray,
    private val lines: List<LineSpan>,
    /** Glyphs were shown and none gave a letter ([PdfText.unread]). */
    val unread: Boolean = false,
) {
    fun matches(query: String): List<PdfPageHit> {
        if (text.length < query.length) return emptyList()
        val out = ArrayList<PdfPageHit>()
        var i = 0
        val limit = text.length - query.length
        while (i <= limit) {
            val end = matchEnd(i, query)
            if (end >= 0) {
                out += PdfPageHit(i, boxesOf(i, end))
                i = end
            } else {
                i++
            }
        }
        return out
    }

    /**
     * Where `query` ends when it matches at `at`, or -1; a space and a line break match each other. A word hyphenated at
     * a line's end matches whole, the hyphen and the line break passed over ("Con-" / "gress" for "congress"), as the
     * phone's own PDF search does from Android 15.
     */
    private fun matchEnd(at: Int, query: String): Int {
        var t = at
        for (k in query.indices) {
            val b = query[k]
            if (k > 0 && t < text.length && text[t] == '-' && b != '-') t = pastLineEnd(t + 1) ?: t
            if (t >= text.length) return -1
            val a = text[t]
            if (a.equals(b, ignoreCase = true) || (b == ' ' || b == '\n') && (a == ' ' || a == '\n')) { t++; continue }
            return -1
        }
        return t
    }

    /** Past a line break at `from` (spaces round it allowed) and the spaces after it; null when no line ends there. */
    private fun pastLineEnd(from: Int): Int? {
        var t = from
        while (t < text.length && text[t] == ' ') t++
        if (t >= text.length || text[t] != '\n') return null
        t++
        while (t < text.length && text[t] == ' ') t++
        return t
    }

    fun select(x0: Float, y0: Float, x1: Float, y1: Float): PdfPageHit? {
        if (text.isEmpty() || lines.isEmpty()) return null
        // Both points (all but) the same: the word at that point, within its line.
        if (hypot(x1 - x0, y1 - y0) <= 1.5f) {
            val hit = wordCharNear(x0, y0) ?: return null
            var a = hit
            var b = hit + 1
            if (isWord(text[hit])) {
                val line = linesOf[hit]
                while (a > 0 && linesOf[a - 1] == line && continuesWord(a - 1)) a--
                while (b < text.length && linesOf[b] == line && continuesWord(b)) b++
                while (a < hit && !isWord(text[a])) a++
                while (b > hit + 1 && !isWord(text[b - 1])) b--
            }
            val picked = text.substring(a, b)
            return if (picked.isBlank()) null else PdfPageHit(0, boxesOf(a, b), picked)
        }
        val i0 = charNear(x0, y0)
        val i1 = charNear(x1, y1)
        if (i0 < 0 || i1 < 0) return null
        var a = min(i0, i1)
        var b = max(i0, i1) + 1
        while (a < b && text[a].isWhitespace()) a++
        while (b > a && text[b - 1].isWhitespace()) b--
        if (a >= b) return null
        return PdfPageHit(0, boxesOf(a, b), text.substring(a, b))
    }

    fun webLinks(): List<PdfPageLink> {
        if (text.length < 8) return emptyList()
        val out = ArrayList<PdfPageLink>()
        for (m in WEB_ADDRESS.findAll(text)) {
            // Punctuation after an address ends the sentence round it.
            var end = m.range.last + 1
            while (end > m.range.first && text[end - 1] in ".,;:!?)']\"") end--
            val url = text.substring(m.range.first, end)
            if (url.length <= 8) continue
            val rects = boxesOf(m.range.first, end)
            var k = 0
            while (k + 3 < rects.size) {
                out += PdfPageLink(rects.copyOfRange(k, k + 4), -1, url)
                k += 4
            }
        }
        return out
    }

    /** The char nearest a point, spaces aside, within about a letter's height of it; up and down count three times. */
    private fun wordCharNear(x: Float, y: Float): Int? {
        var best = -1
        var bestDist = Float.MAX_VALUE
        for (k in text.indices) {
            if (text[k].isWhitespace()) continue
            val l = boxes[k * 4]
            val t = boxes[k * 4 + 1]
            val r = boxes[k * 4 + 2]
            val b = boxes[k * 4 + 3]
            val h = max(4f, b - t)
            val dx = if (x < l) l - x else if (x > r) x - r else 0f
            val dy = if (y < t) t - y else if (y > b) y - b else 0f
            if (dy > max(6f, 0.75f * h) || dx > max(10f, 1.2f * h)) continue
            val d = dy * 3f + dx
            if (d < bestDist) {
                bestDist = d
                best = k
            }
        }
        return if (best >= 0) best else null
    }

    /** The char nearest a point on the line nearest it (up and down weigh sixteen times across), for a selection's ends. */
    private fun charNear(x: Float, y: Float): Int {
        var bestLine: LineSpan? = null
        var bestScore = Float.MAX_VALUE
        for (line in lines) {
            val dy = if (y < line.top) line.top - y else if (y > line.bottom) y - line.bottom else 0f
            val dx = if (x < line.left) line.left - x else if (x > line.right) x - line.right else 0f
            val score = dy * 4f + dx * 0.25f
            if (score < bestScore) {
                bestScore = score
                bestLine = line
            }
        }
        val line = bestLine ?: return -1
        var best = line.start
        var bestDx = Float.MAX_VALUE
        for (k in line.start until line.end) {
            if (text[k] == '\n') continue
            val l = boxes[k * 4]
            val r = boxes[k * 4 + 2]
            val dx = if (x < l) l - x else if (x > r) x - r else 0f
            if (dx < bestDx) {
                bestDx = dx
                best = k
                if (dx == 0f) break
            }
        }
        return best
    }

    private fun isWord(c: Char): Boolean = c.isLetterOrDigit() || c == '_'

    /** Whether the char at `i` is part of a word: a letter or digit, or an apostrophe or hyphen between two. */
    private fun continuesWord(i: Int): Boolean {
        val c = text[i]
        if (isWord(c)) return true
        if (c != '\'' && c != '\u2019' && c != '-') return false
        return i > 0 && i + 1 < text.length && isWord(text[i - 1]) && isWord(text[i + 1])
    }

    /** The rectangles round chars `from until to`, one for each line they are on (four numbers each). */
    private fun boxesOf(from: Int, to: Int): FloatArray {
        var out = FloatArray(16)
        var n = 0
        var line = -1
        for (k in from until to) {
            if (text[k] == '\n') continue
            val l = boxes[k * 4]
            val t = boxes[k * 4 + 1]
            val r = boxes[k * 4 + 2]
            val b = boxes[k * 4 + 3]
            if (r <= l && b <= t) continue
            if (n == 0 || linesOf[k] != line) {
                if (n + 4 > out.size) out = out.copyOf(out.size * 2)
                out[n] = l
                out[n + 1] = t
                out[n + 2] = max(r, l + 0.5f)
                out[n + 3] = max(b, t + 0.5f)
                n += 4
                line = linesOf[k]
            } else {
                out[n - 4] = min(out[n - 4], l)
                out[n - 3] = min(out[n - 3], t)
                out[n - 2] = max(out[n - 2], r)
                out[n - 1] = max(out[n - 1], b)
            }
        }
        return out.copyOf(n)
    }

    private companion object {
        val WEB_ADDRESS = Regex("""(?:https?://|mailto:)[^\s<>()"'\[\]]+""", RegexOption.IGNORE_CASE)
    }
}

/**
 * Gathers the glyphs a page shows, in the order shown, into its text: a char where each glyph's letters lie, a line
 * break where the next glyph is not on the line of the last, a space where it stands apart from it. Positions are on
 * the shown page: the `crop` box (left, bottom, right, top in the page's space), turned by `turn`, times `unit`.
 */
private class GlyphCollector(private val crop: DoubleArray, private val turn: Int, unit: Double) {
    private val scale = unit.toFloat()
    private val text = StringBuilder()
    private var boxes = FloatArray(1024)
    private var linesOf = IntArray(256)
    private var lineId = 0
    /** The last char kept: where the line runs on from, which way it runs, its height and box. */
    private var hasPrev = false
    private var prevEndX = 0f
    private var prevEndY = 0f
    private var prevDirX = 1f
    private var prevDirY = 0f
    private var prevH = 12f
    private var prevT = 0f
    private var prevR = 0f
    private var prevB = 0f
    /** A glyph's box, and one letter's of it, on the shown page (left, top, right, bottom). */
    private val glyphBox = FloatArray(4)
    private val letterBox = FloatArray(4)
    /** Points of a glyph on the shown page, x and y each: the middle of its start, of its end, of its foot, of its top. */
    private val points = FloatArray(8)

    /**
     * A glyph that shows `str`, the box `x0, y0` to `x1, y1` of its own space put on the page by `m`; each of its letters
     * gets an even share of its width.
     */
    fun emit(str: String, x0: Double, y0: Double, x1: Double, y1: Double, m: DoubleArray) {
        if (str.isEmpty() || text.length >= MAX_CHARS) return
        if (!shownBox(x0, y0, x1, y1, m, glyphBox)) return
        val midX = (x0 + x1) * 0.5
        val midY = (y0 + y1) * 0.5
        if (!shownPoint(x0, midY, m, 0) || !shownPoint(x1, midY, m, 2)) return
        if (!shownPoint(midX, y0, m, 4) || !shownPoint(midX, y1, m, 6)) return
        val startX = points[0]
        val startY = points[1]
        val h = max(1f, hypot(points[6] - points[4], points[7] - points[5]))
        val dx = points[2] - startX
        val dy = points[3] - startY
        val advLen = hypot(dx, dy)
        val dirX: Float
        val dirY: Float
        if (advLen > 1e-3f) {
            dirX = dx / advLen
            dirY = dy / advLen
        } else {
            // A glyph of no width: the way its space's x runs on the page.
            if (!shownPoint(0.0, 0.0, m, 4) || !shownPoint(1.0, 0.0, m, 6)) return
            val bl = hypot(points[6] - points[4], points[7] - points[5]).coerceAtLeast(1e-4f)
            dirX = (points[6] - points[4]) / bl
            dirY = (points[7] - points[5]) / bl
        }
        if (hasPrev) {
            val refH = min(h, prevH)
            val vx = startX - prevEndX
            val vy = startY - prevEndY
            val along = vx * dirX + vy * dirY
            val across = abs(-vx * dirY + vy * dirX)
            // The same line: running the same way, off it by under about half a letter, back by under two thirds of one.
            val sameDir = dirX * prevDirX + dirY * prevDirY > 0.7f
            val sameLine = sameDir && across <= 0.55f * refH && along >= -0.65f * refH
            if (!sameLine) {
                if (text.isNotEmpty() && text[text.length - 1] != '\n') {
                    while (text.isNotEmpty() && text[text.length - 1] == ' ') popChar()
                    if (text.isNotEmpty() && text[text.length - 1] != '\n') {
                        pushChar('\n', prevR, prevT, prevR, prevB, lineId)
                        lineId++
                    }
                }
            } else if (along > 0.16f * refH && text.isNotEmpty() && !text[text.length - 1].isWhitespace() && !str[0].isWhitespace()) {
                // A gap of over a sixth of a letter's height between two letters is a space; its box is the gap, half a
                // letter wide at most.
                val span = min(along, 0.55f * refH)
                val sx1 = prevEndX + dirX * span
                val sy1 = prevEndY + dirY * span
                val half = 0.5f * refH
                val nx = -dirY * half
                val ny = dirX * half
                val sl = min(min(prevEndX + nx, prevEndX - nx), min(sx1 + nx, sx1 - nx))
                val sr = max(max(prevEndX + nx, prevEndX - nx), max(sx1 + nx, sx1 - nx))
                val st = min(min(prevEndY + ny, prevEndY - ny), min(sy1 + ny, sy1 - ny))
                val sb = max(max(prevEndY + ny, prevEndY - ny), max(sy1 + ny, sy1 - ny))
                pushChar(' ', sl, st, max(sl + 0.2f, sr), max(st + 0.2f, sb), lineId)
            }
        }
        val count = str.length
        val stepX = (x1 - x0) / count
        for (i in 0 until count) {
            if (text.length >= MAX_CHARS) break
            val ch = str[i]
            val box = if (count == 1 || !shownBox(x0 + stepX * i, y0, x0 + stepX * (i + 1), y1, m, letterBox)) glyphBox else letterBox
            val cl = box[0]
            val ct = box[1]
            val cr = max(cl + 0.2f, box[2])
            val cb = max(ct + 0.2f, box[3])
            if (ch == '\r' || ch == '\n') {
                if (text.isNotEmpty() && text[text.length - 1] != '\n') {
                    pushChar('\n', cl, ct, cl, cb, lineId)
                    lineId++
                }
                continue
            }
            val norm = if (ch < ' ' || ch == '\u00A0') ' ' else ch
            val endFrac = (i + 1).toFloat() / count
            val cxEnd = startX + dx * endFrac
            val cyEnd = startY + dy * endFrac
            // A space after a space or a line break is not kept; the line runs on past it.
            if (norm == ' ' && text.isNotEmpty() && (text[text.length - 1] == ' ' || text[text.length - 1] == '\n')) {
                prevEndX = cxEnd
                prevEndY = cyEnd
                prevR = max(prevR, cr)
                continue
            }
            pushChar(norm, cl, ct, cr, cb, lineId)
            prevEndX = cxEnd
            prevEndY = cyEnd
            prevDirX = dirX
            prevDirY = dirY
            prevH = h
            prevT = ct
            prevR = cr
            prevB = cb
            hasPrev = true
        }
    }

    private fun pushChar(ch: Char, l: Float, t: Float, r: Float, b: Float, line: Int) {
        val idx = text.length
        if (idx >= linesOf.size) {
            linesOf = linesOf.copyOf(linesOf.size * 2)
            boxes = boxes.copyOf(linesOf.size * 4)
        }
        text.append(ch)
        linesOf[idx] = line
        boxes[idx * 4] = l
        boxes[idx * 4 + 1] = t
        boxes[idx * 4 + 2] = r
        boxes[idx * 4 + 3] = b
    }

    private fun popChar() {
        if (text.isNotEmpty()) text.setLength(text.length - 1)
    }

    /** The point `x, y` of a glyph's space put on the page by `m`, into [points] at `at`; false when beyond numbers. */
    private fun shownPoint(x: Double, y: Double, m: DoubleArray, at: Int): Boolean {
        val ux = x * m[0] + y * m[2] + m[4]
        val uy = x * m[1] + y * m[3] + m[5]
        if (!ux.isFinite() || !uy.isFinite()) return false
        val u = scale
        when (turn) {
            90 -> { points[at] = ((uy - crop[1]) * u).toFloat(); points[at + 1] = ((ux - crop[0]) * u).toFloat() }
            180 -> { points[at] = ((crop[2] - ux) * u).toFloat(); points[at + 1] = ((uy - crop[1]) * u).toFloat() }
            270 -> { points[at] = ((crop[3] - uy) * u).toFloat(); points[at + 1] = ((crop[2] - ux) * u).toFloat() }
            else -> { points[at] = ((ux - crop[0]) * u).toFloat(); points[at + 1] = ((crop[3] - uy) * u).toFloat() }
        }
        return true
    }

    /**
     * The box round `x0, y0` to `x1, y1` of a glyph's space put on the page by `m`, into `into`; false when it is beyond
     * numbers or its middle lies outside the crop box (by more than four points).
     */
    private fun shownBox(x0: Double, y0: Double, x1: Double, y1: Double, m: DoubleArray, into: FloatArray): Boolean {
        var uxMin = Double.POSITIVE_INFINITY
        var uyMin = Double.POSITIVE_INFINITY
        var uxMax = Double.NEGATIVE_INFINITY
        var uyMax = Double.NEGATIVE_INFINITY
        // The corners in turn: x0 y0, x1 y0, x1 y1, x0 y1.
        for (i in 0..3) {
            val x = if (i == 0 || i == 3) x0 else x1
            val y = if (i < 2) y0 else y1
            val ux = x * m[0] + y * m[2] + m[4]
            val uy = x * m[1] + y * m[3] + m[5]
            if (!ux.isFinite() || !uy.isFinite()) return false
            if (ux < uxMin) uxMin = ux
            if (uy < uyMin) uyMin = uy
            if (ux > uxMax) uxMax = ux
            if (uy > uyMax) uyMax = uy
        }
        val cx = (uxMin + uxMax) * 0.5
        val cy = (uyMin + uyMax) * 0.5
        if (cx < crop[0] - 4.0 || cx > crop[2] + 4.0 || cy < crop[1] - 4.0 || cy > crop[3] + 4.0) return false
        val left = crop[0]
        val bottom = crop[1]
        val right = crop[2]
        val top = crop[3]
        val u = scale
        when (turn) {
            90 -> put(into, (uyMin - bottom) * u, (uxMin - left) * u, (uyMax - bottom) * u, (uxMax - left) * u)
            180 -> put(into, (right - uxMax) * u, (uyMin - bottom) * u, (right - uxMin) * u, (uyMax - bottom) * u)
            270 -> put(into, (top - uyMax) * u, (right - uxMax) * u, (top - uyMin) * u, (right - uxMin) * u)
            else -> put(into, (uxMin - left) * u, (top - uyMax) * u, (uxMax - left) * u, (top - uyMin) * u)
        }
        return true
    }

    private fun put(into: FloatArray, l: Double, t: Double, r: Double, b: Double) {
        into[0] = l.toFloat()
        into[1] = t.toFloat()
        into[2] = r.toFloat()
        into[3] = b.toFloat()
    }

    /** Glyphs shown that gave no letter. */
    var unmapped = 0

    fun build(): PageText {
        while (text.isNotEmpty() && text[text.length - 1].isWhitespace()) popChar()
        val n = text.length
        if (n == 0) return if (unmapped > 0) UNREAD_TEXT else NO_TEXT
        val finalBoxes = boxes.copyOf(n * 4)
        val finalLines = linesOf.copyOf(n)
        val spans = ArrayList<LineSpan>()
        var start = 0
        while (start < n) {
            val id = finalLines[start]
            var end = start
            var l = Float.MAX_VALUE
            var t = Float.MAX_VALUE
            var r = -Float.MAX_VALUE
            var b = -Float.MAX_VALUE
            while (end < n && finalLines[end] == id) {
                if (text[end] != '\n') {
                    l = min(l, finalBoxes[end * 4])
                    t = min(t, finalBoxes[end * 4 + 1])
                    r = max(r, finalBoxes[end * 4 + 2])
                    b = max(b, finalBoxes[end * 4 + 3])
                }
                end++
            }
            if (l <= r && t <= b) spans += LineSpan(start, end, l, t, r, b)
            start = end
        }
        return PageText(text.toString(), finalBoxes, finalLines, spans)
    }
}

/**
 * Reads a content stream's operators (and its forms') for the text they show: the graphics and text state each glyph
 * is shown in, handed with the glyph to `out`. What cannot be read is passed over.
 */
private class StreamWalker(
    private val f: PdfFile,
    private val fontCache: IdentityHashMap<PdfDict, FontSpec>,
    private val out: GlyphCollector,
) {
    private var steps = 0
    /** A glyph's matrix (the text's then the page's), made again for each glyph. */
    private val glyphMatrix = DoubleArray(6)

    private class State(
        var ctm: DoubleArray,
        var font: FontSpec? = null,
        var fontSize: Double = 12.0,
        var charSpace: Double = 0.0,
        var wordSpace: Double = 0.0,
        var hScale: Double = 1.0,
        var leading: Double = 0.0,
        var rise: Double = 0.0,
    ) {
        fun copy(): State = State(ctm.copyOf(), font, fontSize, charSpace, wordSpace, hScale, leading, rise)
    }

    fun walk(content: ByteArray, resources: PdfDict?, ctm: DoubleArray, formDepth: Int) {
        if (formDepth > MAX_FORM_DEPTH) return
        val fontsDict = guarded { f.dict(resources?.get("Font")) }
        val xobjects = guarded { f.dict(resources?.get("XObject")) }
        val bytes = ArrayBytes(content)
        val lx = PdfLexer(bytes, 0)
        val operands = ArrayList<Any?>()
        var state = State(ctm)
        val saved = ArrayList<State>()
        // The text matrix and the text line matrix.
        val tm = IDENTITY.copyOf()
        val tlm = IDENTITY.copyOf()
        while (++steps <= MAX_OPERATORS) {
            val token = guarded { lx.next() } ?: break
            if (token === PdfLexer.END) break
            if (token !is PdfWord) {
                operands.add(token)
                if (operands.size > 128) operands.removeAt(0)
                continue
            }
            when (token.word) {
                "q" -> if (saved.size < 48) saved.add(state.copy())
                "Q" -> if (saved.isNotEmpty()) state = saved.removeAt(saved.size - 1)
                "cm" -> lastMatrix(operands)?.let { state.ctm = multiply(it, state.ctm) }
                "BT" -> {
                    IDENTITY.copyInto(tm)
                    IDENTITY.copyInto(tlm)
                }
                "Tf" -> if (operands.size >= 2) {
                    val name = (operands[operands.size - 2] as? PdfName)?.name
                    val size = (operands[operands.size - 1] as? Number)?.toDouble()
                    if (size != null) state.fontSize = size
                    if (name != null) {
                        val fd = guarded { f.dict(fontsDict?.get(name)) }
                        state.font = if (fd != null) fontCache.getOrPut(fd) { FontSpec.from(f, fd) } else null
                    }
                }
                "Tc" -> lastNumber(operands)?.let { state.charSpace = it }
                "Tw" -> lastNumber(operands)?.let { state.wordSpace = it }
                "Tz" -> lastNumber(operands)?.let { state.hScale = it / 100.0 }
                "TL" -> lastNumber(operands)?.let { state.leading = it }
                "Ts" -> lastNumber(operands)?.let { state.rise = it }
                "Tm" -> lastMatrix(operands)?.let {
                    it.copyInto(tlm)
                    it.copyInto(tm)
                }
                "Td", "TD" -> if (operands.size >= 2) {
                    val tx = (operands[operands.size - 2] as? Number)?.toDouble()
                    val ty = (operands[operands.size - 1] as? Number)?.toDouble()
                    if (tx != null && ty != null) {
                        if (token.word == "TD") state.leading = -ty
                        moveBy(tlm, tx, ty)
                        tlm.copyInto(tm)
                    }
                }
                "T*" -> nextLine(tm, tlm, state.leading)
                "Tj" -> (operands.lastOrNull() as? PdfString)?.let { showString(it.bytes, state, tm) }
                "'" -> (operands.lastOrNull() as? PdfString)?.let {
                    nextLine(tm, tlm, state.leading)
                    showString(it.bytes, state, tm)
                }
                "\"" -> if (operands.size >= 3) {
                    (operands[operands.size - 3] as? Number)?.toDouble()?.let { state.wordSpace = it }
                    (operands[operands.size - 2] as? Number)?.toDouble()?.let { state.charSpace = it }
                    (operands[operands.size - 1] as? PdfString)?.let {
                        nextLine(tm, tlm, state.leading)
                        showString(it.bytes, state, tm)
                    }
                }
                "TJ" -> (operands.lastOrNull() as? List<*>)?.let { items ->
                    for (item in items) {
                        when (item) {
                            is PdfString -> showString(item.bytes, state, tm)
                            // A number moves the next glyph back by thousandths of the font's size.
                            is Number -> {
                                val shift = -item.toDouble() * 0.001 * state.fontSize
                                if (state.font?.vertical == true) moveBy(tm, 0.0, shift) else moveBy(tm, shift * state.hScale, 0.0)
                            }
                        }
                    }
                }
                "Do" -> {
                    val name = (operands.lastOrNull() as? PdfName)?.name
                    val xo = if (name != null) guarded { f.stream(xobjects?.get(name)) } else null
                    if (xo != null && guarded { f.name(xo.dict["Subtype"]) } == "Form") {
                        val formBytes = guarded { f.decoded(xo, MAX_CONTENT) }
                        if (formBytes != null && formBytes.isNotEmpty()) {
                            val formMatrix = guarded { f.array(xo.dict["Matrix"]) }?.let { matrixOf(it) } ?: IDENTITY
                            val formResources = guarded { f.dict(xo.dict["Resources"]) } ?: resources
                            walk(formBytes, formResources, multiply(formMatrix, state.ctm), formDepth + 1)
                        }
                    }
                }
                "BI" -> skipInlineImage(bytes, lx)
            }
            operands.clear()
        }
    }

    /** The text line matrix moved down a line (by the leading), and the text matrix set to it. */
    private fun nextLine(tm: DoubleArray, tlm: DoubleArray, leading: Double) {
        moveBy(tlm, 0.0, -leading)
        tlm.copyInto(tm)
    }

    /** Shows `raw`'s glyphs from the text matrix `tm`, which each glyph moves on (in place). */
    private fun showString(raw: ByteArray, state: State, tm: DoubleArray) {
        val font = state.font ?: FontSpec.DEFAULT
        val ctm = state.ctm
        if (!(tm[0] * ctm[0] + tm[1] * ctm[2]).isFinite()) return
        var p = 0
        while (p < raw.size) {
            val step = font.readCode(raw, p)
            val code = step ushr 8
            val len = step and 0xFF
            p += len
            val unicode = font.decode(code)
            val w0 = font.widthOf(code)
            val fs = state.fontSize
            val wordSpace = if (code == 32 && len == 1) state.wordSpace else 0.0
            if (font.vertical) {
                val dy = w0 * fs + state.charSpace + wordSpace
                if (unicode.isNotEmpty()) {
                    multiplyInto(tm, ctm, glyphMatrix)
                    out.emit(unicode, -0.5 * fs, w0 * fs, 0.5 * fs, 0.0, glyphMatrix)
                } else out.unmapped++
                moveBy(tm, 0.0, dy)
            } else {
                val glyphW = w0 * fs * state.hScale
                val adv = (w0 * fs + state.charSpace + wordSpace) * state.hScale
                if (unicode.isNotEmpty()) {
                    multiplyInto(tm, ctm, glyphMatrix)
                    out.emit(unicode, 0.0, state.rise + font.descent * fs, glyphW, state.rise + font.ascent * fs, glyphMatrix)
                } else out.unmapped++
                moveBy(tm, adv, 0.0)
            }
        }
    }

    /** Skips from `BI` past `ID <image bytes> EI`, so an image's bytes are not read as operators. */
    private fun skipInlineImage(bytes: PdfBytes, lx: PdfLexer) {
        while (true) {
            val t = guarded { lx.next() } ?: return
            if (t === PdfLexer.END) return
            if (t is PdfWord && t.word == "ID") break
        }
        var p = lx.pos
        if (PdfLexer.isSpace(bytes.at(p))) p++
        val limit = bytes.size
        while (p + 2 <= limit) {
            if (bytes.at(p) == 'E'.code && bytes.at(p + 1) == 'I'.code &&
                PdfLexer.isSpace(bytes.at(p - 1)) && (p + 2 == limit || PdfLexer.isSpace(bytes.at(p + 2)) || PdfLexer.isDelimiter(bytes.at(p + 2)))
            ) {
                lx.pos = p + 2
                return
            }
            p++
        }
        lx.pos = limit
    }

    private fun lastNumber(operands: List<Any?>): Double? = (operands.lastOrNull() as? Number)?.toDouble()

    /** The last six operands as a matrix, or null unless all six are numbers. */
    private fun lastMatrix(operands: List<Any?>): DoubleArray? {
        if (operands.size < 6) return null
        val base = operands.size - 6
        val m = DoubleArray(6)
        for (i in 0..5) m[i] = (operands[base + i] as? Number)?.toDouble() ?: return null
        return m
    }

    /** A form's /Matrix, or null unless it holds six numbers. */
    private fun matrixOf(list: List<Any?>): DoubleArray? {
        if (list.size != 6) return null
        val m = DoubleArray(6)
        for (i in 0..5) m[i] = (f.resolve(list[i]) as? Number)?.toDouble() ?: return null
        return m
    }
}

/** A font's values by character code, looked up without boxing a code: the codes sorted, each value at its code's place. */
private class CodeTable<T : Any>(from: Map<Int, T>) {
    private val codes: IntArray = from.keys.toIntArray().apply { sort() }
    private val values: List<T> = codes.map { from.getValue(it) }

    operator fun get(code: Int): T? {
        val i = codes.binarySearch(code)
        return if (i >= 0) values[i] else null
    }
}

/** A PDF font's code lengths, character mapping (/ToUnicode or /Encoding) and glyph metrics in em units. */
private class FontSpec(
    private val twoByte: Boolean,
    /** The code space: each range its length in bytes, its first code and its last. */
    private val ranges: List<IntArray>,
    private val toUnicode: CodeTable<String>?,
    private val encoding: Array<String?>?,
    private val widths: CodeTable<Double>,
    private val defaultWidth: Double,
    val ascent: Double,
    val descent: Double,
    val vertical: Boolean,
) {
    /** The code at `at` and how many bytes it takes: `(code shl 8) or length`. */
    fun readCode(b: ByteArray, at: Int): Int {
        val b0 = b[at].toInt() and 0xFF
        if (ranges.isNotEmpty()) {
            var acc = 0
            for (len in 1..min(4, b.size - at)) {
                acc = (acc shl 8) or (b[at + len - 1].toInt() and 0xFF)
                if (inRanges(len, acc)) return (acc shl 8) or len
            }
        }
        if (twoByte && at + 1 < b.size) {
            val c = (b0 shl 8) or (b[at + 1].toInt() and 0xFF)
            return (c shl 8) or 2
        }
        return (b0 shl 8) or 1
    }

    private fun inRanges(length: Int, code: Int): Boolean {
        for (i in 0 until ranges.size) {
            val r = ranges[i]
            if (r[0] == length && code >= r[1] && code <= r[2]) return true
        }
        return false
    }

    fun decode(code: Int): String {
        toUnicode?.get(code)?.let { return it }
        if (code in 0..255) encoding?.get(code)?.let { return it }
        if (!twoByte && code in 0..255) return WIN_ANSI[code] ?: code.toChar().toString()
        return if (code in 0x20..0xD7FF || code in 0xE000..0xFFFD) code.toChar().toString() else ""
    }

    fun widthOf(code: Int): Double = widths[code] ?: if (vertical) -1.0 else defaultWidth

    companion object {
        val DEFAULT = FontSpec(false, emptyList(), null, null, CodeTable(emptyMap()), 0.55, 0.78, -0.22, false)

        fun from(f: PdfFile, dict: PdfDict): FontSpec {
            val subtype = guarded { f.name(dict["Subtype"]) } ?: ""
            val encObj = dict["Encoding"]
            val encName = guarded { f.name(encObj) }
            val vertical = encName == "Identity-V" || encName?.endsWith("-V") == true
            val isType0 = subtype == "Type0"
            val cmapStream = guarded { f.stream(dict["ToUnicode"]) }
            val parsedCmap = cmapStream?.let { guarded { parseToUnicode(f.decoded(it, MAX_CONTENT)) } }
            var ranges = parsedCmap?.first.orEmpty()
            if (ranges.isEmpty() && isType0) {
                val encStream = guarded { f.stream(encObj) }
                if (encStream != null) ranges = guarded { parseToUnicode(f.decoded(encStream, MAX_CONTENT)).first }.orEmpty()
            }
            val twoByte = isType0 && (encName == null || encName.startsWith("Identity-") || ranges.any { it[0] == 2 })
            val encoding = if (!isType0) buildEncoding(f, encObj) else null

            val widths = HashMap<Int, Double>()
            var defW = if (isType0) 1.0 else 0.55
            var asc = 0.78
            var desc = -0.22
            if (isType0) {
                val cid = guarded { f.dict(f.array(dict["DescendantFonts"])?.firstOrNull()) }
                if (cid != null) {
                    guarded { f.number(cid["DW"]) }?.let { defW = it * 0.001 }
                    readCidWidths(f, guarded { f.array(cid["W"]) }, widths)
                    val fd = guarded { f.dict(cid["FontDescriptor"]) }
                    readDescriptorMetrics(f, fd)?.let { asc = it[0]; desc = it[1] }
                }
            } else {
                // A Type 3 font's glyph space is its own (/FontMatrix); every other font's is a thousandth of the text's.
                val scale = if (subtype == "Type3") {
                    guarded { f.array(dict["FontMatrix"]) }?.firstOrNull()?.let { f.number(it) }?.takeIf { it > 0.0 } ?: 0.001
                } else 0.001
                val fd = guarded { f.dict(dict["FontDescriptor"]) }
                guarded { f.number(fd?.get("MissingWidth")) }?.takeIf { it > 0.0 }?.let { defW = it * scale }
                readDescriptorMetrics(f, fd)?.let { asc = it[0]; desc = it[1] }
                val first = guarded { f.number(dict["FirstChar"]) }?.toInt()
                val arr = guarded { f.array(dict["Widths"]) }
                if (first != null && arr != null) {
                    for ((i, item) in arr.withIndex()) {
                        val w = guarded { f.number(item) } ?: continue
                        widths[first + i] = w * scale
                    }
                }
            }
            val toUnicode = parsedCmap?.second?.let { CodeTable(it) }
            return FontSpec(twoByte, ranges, toUnicode, encoding, CodeTable(widths), defW, asc, desc, vertical)
        }

        /** A font descriptor's ascent and descent in em units, kept to sizes letters have. */
        private fun readDescriptorMetrics(f: PdfFile, fd: PdfDict?): DoubleArray? {
            if (fd == null) return null
            val rawAsc = guarded { f.number(fd["Ascent"]) }
            val rawDesc = guarded { f.number(fd["Descent"]) }
            // Given in thousandths, as the specification says, or (in some files) in em units already.
            var a = if (rawAsc != null && rawAsc != 0.0) (if (abs(rawAsc) > 5.0) rawAsc * 0.001 else rawAsc) else 0.78
            var d = if (rawDesc != null && rawDesc != 0.0) (if (abs(rawDesc) > 5.0) rawDesc * 0.001 else rawDesc) else -0.22
            if (d > 0.0) d = -d
            if (a <= 0.1) a = 0.78
            return doubleArrayOf(a.coerceIn(0.3, 1.4), d.coerceIn(-0.6, -0.05))
        }

        /** A CID font's /W: `first [w1 w2 ...]` or `first last w`, into `into` in em units. */
        private fun readCidWidths(f: PdfFile, wArr: List<Any?>?, into: HashMap<Int, Double>) {
            if (wArr == null) return
            var i = 0
            while (i + 1 < wArr.size) {
                val first = guarded { f.number(wArr[i]) }?.toInt() ?: break
                val next = guarded { f.resolve(wArr[i + 1]) }
                if (next is List<*>) {
                    for ((k, item) in next.withIndex()) {
                        val w = guarded { f.number(item) } ?: continue
                        into[first + k] = w * 0.001
                    }
                    i += 2
                } else if (next is Number && i + 2 < wArr.size) {
                    val last = next.toInt()
                    val w = guarded { f.number(wArr[i + 2]) }
                    if (w != null && last >= first && last - first <= 65536) {
                        for (c in first..last) into[c] = w * 0.001
                    }
                    i += 3
                } else {
                    i++
                }
            }
        }

        /** A CMap's code space ranges (length, first, last) and its characters by code (bfchar and bfrange). */
        private fun parseToUnicode(data: ByteArray): Pair<List<IntArray>, Map<Int, String>> {
            val ranges = ArrayList<IntArray>()
            val map = HashMap<Int, String>()
            val lx = PdfLexer(ArrayBytes(data), 0)
            while (true) {
                val t = guarded { lx.next() } ?: break
                if (t === PdfLexer.END) break
                if (t !is PdfWord) continue
                when (t.word) {
                    "begincodespacerange" -> while (true) {
                        val a = guarded { lx.next() } ?: break
                        if (a === PdfLexer.END || (a is PdfWord && a.word == "endcodespacerange")) break
                        val b = guarded { lx.next() } ?: break
                        if (a is PdfString && b is PdfString && a.bytes.isNotEmpty() && a.bytes.size <= 4) {
                            ranges += intArrayOf(a.bytes.size, codeOf(a.bytes), codeOf(b.bytes))
                        }
                    }
                    "beginbfchar" -> while (true) {
                        val src = guarded { lx.next() } ?: break
                        if (src === PdfLexer.END || (src is PdfWord && src.word == "endbfchar")) break
                        val dst = guarded { lx.next() } ?: break
                        if (src is PdfString && dst is PdfString) map[codeOf(src.bytes)] = utf16Be(dst.bytes)
                    }
                    "beginbfrange" -> while (true) {
                        val loObj = guarded { lx.next() } ?: break
                        if (loObj === PdfLexer.END || (loObj is PdfWord && loObj.word == "endbfrange")) break
                        val hiObj = guarded { lx.next() } ?: break
                        val target = guarded { lx.next() } ?: break
                        if (loObj !is PdfString || hiObj !is PdfString) continue
                        val lo = codeOf(loObj.bytes)
                        val hi = min(lo + 4096, codeOf(hiObj.bytes))
                        if (target is PdfString) {
                            // One string: the range's codes count on from it, its last char stepping.
                            val base = utf16Be(target.bytes)
                            if (base.length == 1) {
                                val c0 = base[0].code
                                for (c in lo..hi) map[c] = (c0 + (c - lo)).toChar().toString()
                            } else if (base.isNotEmpty()) {
                                val prefix = base.substring(0, base.length - 1)
                                val last = base[base.length - 1].code
                                for (c in lo..hi) map[c] = prefix + (last + (c - lo)).toChar()
                            }
                        } else if (target is List<*>) {
                            for ((k, item) in target.withIndex()) {
                                if (lo + k > hi) break
                                if (item is PdfString) map[lo + k] = utf16Be(item.bytes)
                            }
                        }
                    }
                }
            }
            return ranges to map
        }

        private fun codeOf(b: ByteArray): Int {
            var v = 0
            for (x in b) v = (v shl 8) or (x.toInt() and 0xFF)
            return v
        }

        /** A CMap's string as chars (UTF-16, high byte first; one byte alone is a char of its own), nulls left out. */
        private fun utf16Be(b: ByteArray): String {
            if (b.isEmpty()) return ""
            if (b.size == 1) return ((b[0].toInt() and 0xFF).toChar()).toString()
            val chars = CharArray(b.size / 2)
            for (i in chars.indices) {
                chars[i] = (((b[i * 2].toInt() and 0xFF) shl 8) or (b[i * 2 + 1].toInt() and 0xFF)).toChar()
            }
            return String(chars).replace("\u0000", "")
        }

        /** A simple font's chars by code: its base encoding (WinAnsi unless MacRoman), its /Differences over it. */
        private fun buildEncoding(f: PdfFile, encObj: Any?): Array<String?> {
            val resolved = guarded { f.resolve(encObj) }
            val baseName = when (resolved) {
                is PdfName -> resolved.name
                is PdfDict -> guarded { f.name(resolved["BaseEncoding"]) }
                else -> null
            }
            val table = Array(256) { code -> if (baseName == "MacRomanEncoding") MAC_ROMAN[code] else WIN_ANSI[code] }
            if (resolved is PdfDict) {
                val diffs = guarded { f.array(resolved["Differences"]) }
                if (diffs != null) {
                    var code = 0
                    for (item in diffs) {
                        when (val v = guarded { f.resolve(item) }) {
                            is Number -> code = v.toInt()
                            is PdfName -> {
                                if (code in 0..255) glyphToUnicode(v.name)?.let { table[code] = it }
                                code++
                            }
                        }
                    }
                }
            }
            return table
        }

        /**
         * A glyph's name as chars: one letter, a known name, uniXXXX (one char or more) or uXXXX to uXXXXXX; a suffix
         * after a dot is dropped.
         */
        private fun glyphToUnicode(raw: String): String? {
            val name = raw.substringBefore('.')
            if (name.length == 1) return name
            GLYPHS[name]?.let { return it }
            if (name.startsWith("uni") && name.length >= 7 && (name.length - 3) % 4 == 0) {
                val sb = StringBuilder()
                var i = 3
                while (i + 4 <= name.length) {
                    val cp = name.substring(i, i + 4).toIntOrNull(16) ?: return null
                    sb.append(cp.toChar())
                    i += 4
                }
                return sb.toString()
            }
            if (name.startsWith("u") && name.length in 5..7) {
                val cp = name.substring(1).toIntOrNull(16)
                if (cp != null && cp in 1..0x10FFFF) return String(Character.toChars(cp))
            }
            return null
        }

        /** Windows-1252 from 0x80 to 0x9F; a zero where it has no char. */
        private val WIN_1252 = charArrayOf(
            '\u20AC', '\u0000', '\u201A', '\u0192', '\u201E', '\u2026', '\u2020', '\u2021',
            '\u02C6', '\u2030', '\u0160', '\u2039', '\u0152', '\u0000', '\u017D', '\u0000',
            '\u0000', '\u2018', '\u2019', '\u201C', '\u201D', '\u2022', '\u2013', '\u2014',
            '\u02DC', '\u2122', '\u0161', '\u203A', '\u0153', '\u0000', '\u017E', '\u0178',
        )

        private val WIN_ANSI: Array<String?> = Array(256) { i ->
            when (i) {
                in 0x20..0x7E, in 0xA0..0xFF -> i.toChar().toString()
                in 0x80..0x9F -> WIN_1252[i - 0x80].takeIf { it != '\u0000' }?.toString()
                else -> null
            }
        }

        /** Mac OS Roman from 0x80 to 0xFF. */
        private val MAC_ROMAN_HIGH = (
            "ÄÅÇÉÑÖÜáàâäãåçéèêëíìîïñóòôöõúùûü†°¢£§•¶ß®©™´¨≠ÆØ∞±≤≥¥µ∂∑∏π∫ªºΩæø" +
                "¿¡¬√ƒ≈∆«»…\u00A0ÀÃÕŒœ–—“”‘’÷◊ÿŸ⁄€‹›ﬁﬂ‡·‚„‰ÂÊÁËÈÍÎÏÌÓÔ\uF8FFÒÚÛÙıˆ˜¯˘˙˚¸˝˛ˇ"
            ).toCharArray()

        private val MAC_ROMAN: Array<String?> = Array(256) { i ->
            when (i) {
                in 0x20..0x7E -> i.toChar().toString()
                in 0x80..0xFF -> MAC_ROMAN_HIGH[i - 0x80].toString()
                else -> null
            }
        }

        /** The glyph names of the standard Latin fonts that are more than one letter, with their chars. */
        private val GLYPHS: Map<String, String> = mapOf(
            "space" to " ", "nbspace" to "\u00A0", "exclam" to "!", "quotedbl" to "\"", "numbersign" to "#",
            "dollar" to "$", "percent" to "%", "ampersand" to "&", "quotesingle" to "'", "parenleft" to "(",
            "parenright" to ")", "asterisk" to "*", "plus" to "+", "comma" to ",", "hyphen" to "-", "minus" to "\u2212",
            "sfthyphen" to "\u00AD", "period" to ".", "slash" to "/", "zero" to "0", "one" to "1", "two" to "2",
            "three" to "3", "four" to "4", "five" to "5", "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9",
            "colon" to ":", "semicolon" to ";", "less" to "<", "equal" to "=", "greater" to ">", "question" to "?",
            "at" to "@", "bracketleft" to "[", "backslash" to "\\", "bracketright" to "]", "asciicircum" to "^",
            "underscore" to "_", "grave" to "`", "braceleft" to "{", "bar" to "|", "braceright" to "}", "asciitilde" to "~",
            "quoteleft" to "\u2018", "quoteright" to "\u2019", "quotedblleft" to "\u201C", "quotedblright" to "\u201D",
            "quotesinglbase" to "\u201A", "quotedblbase" to "\u201E", "endash" to "\u2013", "emdash" to "\u2014",
            "ellipsis" to "\u2026", "bullet" to "\u2022", "dagger" to "\u2020", "daggerdbl" to "\u2021",
            "guillemotleft" to "\u00AB", "guillemotright" to "\u00BB", "guilsinglleft" to "\u2039", "guilsinglright" to "\u203A",
            "fi" to "fi", "fl" to "fl", "ff" to "ff", "ffi" to "ffi", "ffl" to "ffl",
            "Euro" to "\u20AC", "sterling" to "\u00A3", "yen" to "\u00A5", "cent" to "\u00A2", "section" to "\u00A7",
            "paragraph" to "\u00B6", "copyright" to "\u00A9", "registered" to "\u00AE", "trademark" to "\u2122",
            "degree" to "\u00B0", "plusminus" to "\u00B1", "multiply" to "\u00D7", "divide" to "\u00F7",
            "exclamdown" to "\u00A1", "questiondown" to "\u00BF", "germandbls" to "\u00DF",
            "AE" to "\u00C6", "ae" to "\u00E6", "OE" to "\u0152", "oe" to "\u0153", "Oslash" to "\u00D8", "oslash" to "\u00F8",
            "Lslash" to "\u0141", "lslash" to "\u0142", "dotlessi" to "\u0131",
            "agrave" to "\u00E0", "aacute" to "\u00E1", "acircumflex" to "\u00E2", "atilde" to "\u00E3", "adieresis" to "\u00E4", "aring" to "\u00E5",
            "Agrave" to "\u00C0", "Aacute" to "\u00C1", "Acircumflex" to "\u00C2", "Atilde" to "\u00C3", "Adieresis" to "\u00C4", "Aring" to "\u00C5",
            "ccedilla" to "\u00E7", "Ccedilla" to "\u00C7",
            "egrave" to "\u00E8", "eacute" to "\u00E9", "ecircumflex" to "\u00EA", "edieresis" to "\u00EB",
            "Egrave" to "\u00C8", "Eacute" to "\u00C9", "Ecircumflex" to "\u00CA", "Edieresis" to "\u00CB",
            "igrave" to "\u00EC", "iacute" to "\u00ED", "icircumflex" to "\u00EE", "idieresis" to "\u00EF",
            "Igrave" to "\u00CC", "Iacute" to "\u00CD", "Icircumflex" to "\u00CE", "Idieresis" to "\u00CF",
            "ntilde" to "\u00F1", "Ntilde" to "\u00D1",
            "ograve" to "\u00F2", "oacute" to "\u00F3", "ocircumflex" to "\u00F4", "otilde" to "\u00F5", "odieresis" to "\u00F6",
            "Ograve" to "\u00D2", "Oacute" to "\u00D3", "Ocircumflex" to "\u00D4", "Otilde" to "\u00D5", "Odieresis" to "\u00D6",
            "ugrave" to "\u00F9", "uacute" to "\u00FA", "ucircumflex" to "\u00FB", "udieresis" to "\u00FC",
            "Ugrave" to "\u00D9", "Uacute" to "\u00DA", "Ucircumflex" to "\u00DB", "Udieresis" to "\u00DC",
            "yacute" to "\u00FD", "Yacute" to "\u00DD", "ydieresis" to "\u00FF", "Ydieresis" to "\u0178",
            "scaron" to "\u0161", "Scaron" to "\u0160", "zcaron" to "\u017E", "Zcaron" to "\u017D",
        )
    }
}
