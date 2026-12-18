package libri.engine.pages

import libri.engine.io.ByteSource
import java.io.ByteArrayOutputStream
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * A search match or text selection on a PDF page, read from the file's content streams: where it starts in [PdfText.text],
 * its rectangles in shown page points (`left, top, right, bottom`), and for a selection its words.
 */
class PdfPageHit(val start: Int, val boxes: FloatArray, val text: String = "")

/**
 * A PDF's page text, search, selection and plain-text web links, read directly from the file's content streams and font
 * dictionaries (ISO 32000-1, sections 8.3 and 9.2 to 9.10) for Android versions without PDFium's text APIs. Broken parts
 * are passed over, never an error. One thread at a time.
 */
class PdfText(private val source: ByteSource) {
    private var file: PdfFile? = null
    private var shut = false
    private val fonts = IdentityHashMap<PdfDict, FontSpec>()
    private var lastIndex = -1
    private var lastLayout: PageLayout? = null

    fun text(page: Int): String = layoutOf(page).text

    fun matches(page: Int, query: String): List<PdfPageHit> {
        if (query.isEmpty()) return emptyList()
        return layoutOf(page).matches(query)
    }

    fun select(page: Int, x0: Float, y0: Float, x1: Float, y1: Float): PdfPageHit? =
        layoutOf(page).select(x0, y0, x1, y1)

    fun links(page: Int): List<PdfPageLink> = layoutOf(page).webLinks()

    private fun open(): PdfFile? {
        file?.let { return it }
        if (shut) return null
        val f = try { PdfFile(source).takeIf { !it.encrypted } } catch (_: Throwable) { null }
        if (f == null) { shut = true; return null }
        file = f
        return f
    }

    private fun layoutOf(index: Int): PageLayout {
        if (index == lastIndex) lastLayout?.let { return it }
        val f = open() ?: return EMPTY_LAYOUT
        if (f.objectsKept > PdfFile.MOST_OBJECTS) {
            f.trim()
            fonts.clear()
        }
        val built = try {
            readPage(f, index)
        } catch (_: Throwable) {
            EMPTY_LAYOUT
        }
        lastIndex = index
        lastLayout = built
        return built
    }

    private fun readPage(f: PdfFile, index: Int): PageLayout {
        val page = f.page(index)
        val box = pageBox(f, page) ?: return EMPTY_LAYOUT
        val unit = f.number(page.dict["UserUnit"])?.takeIf { it > 0.0 } ?: 1.0
        val turn = ((page.rotate % 360) + 360) % 360 / 90 * 90
        val content = contentBytes(f, page.dict["Contents"]) ?: return EMPTY_LAYOUT
        if (content.isEmpty()) return EMPTY_LAYOUT
        val collector = GlyphCollector(box, turn, unit)
        StreamWalker(f, fonts, collector).walk(content, page.resources, IDENTITY, 0)
        return collector.build()
    }

    private fun pageBox(f: PdfFile, page: PdfFile.Page): DoubleArray? {
        val media = rectOf(f, page.mediaBox) ?: return null
        val crop = rectOf(f, page.cropBox) ?: return media
        val out = doubleArrayOf(maxOf(media[0], crop[0]), maxOf(media[1], crop[1]), minOf(media[2], crop[2]), minOf(media[3], crop[3]))
        return if (out[2] > out[0] && out[3] > out[1]) out else null
    }

    private fun rectOf(f: PdfFile, a: List<Any?>?): DoubleArray? {
        if (a == null || a.size != 4) return null
        val v = DoubleArray(4) { f.number(a[it]) ?: return null }
        return doubleArrayOf(minOf(v[0], v[2]), minOf(v[1], v[3]), maxOf(v[0], v[2]), maxOf(v[1], v[3]))
    }

    companion object {
        private val IDENTITY = doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
        private val EMPTY_LAYOUT = PageLayout("", FloatArray(0), IntArray(0), emptyList())
        internal const val MAX_CONTENT = 8 * 1024 * 1024
        internal const val MAX_OPERATORS = 300_000
        internal const val MAX_CHARS = 250_000

        internal fun contentBytes(f: PdfFile, contents: Any?): ByteArray? {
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

        /** `m` then `n` (row-vector affine 3x3 matrix `[a b c d e f]`). */
        internal fun mul(m: DoubleArray, n: DoubleArray): DoubleArray = doubleArrayOf(
            m[0] * n[0] + m[1] * n[2],
            m[0] * n[1] + m[1] * n[3],
            m[2] * n[0] + m[3] * n[2],
            m[2] * n[1] + m[3] * n[3],
            m[4] * n[0] + m[5] * n[2] + n[4],
            m[4] * n[1] + m[5] * n[3] + n[5],
        )
    }
}

private class LineSpan(val start: Int, val end: Int, val left: Float, val top: Float, val right: Float, val bottom: Float)

private class PageLayout(
    val text: String,
    private val boxes: FloatArray,
    private val linesOf: IntArray,
    private val lines: List<LineSpan>,
) {
    fun matches(query: String): List<PdfPageHit> {
        val qLen = query.length
        if (qLen == 0 || text.length < qLen) return emptyList()
        val out = ArrayList<PdfPageHit>()
        var i = 0
        val limit = text.length - qLen
        while (i <= limit) {
            if (matchesAt(i, query)) {
                out += PdfPageHit(i, boxesOf(i, i + qLen))
                i += qLen
            } else {
                i++
            }
        }
        return out
    }

    private fun matchesAt(at: Int, query: String): Boolean {
        for (k in query.indices) {
            val a = text[at + k]
            val b = query[k]
            if (a.equals(b, ignoreCase = true)) continue
            if ((b == ' ' || b == '\n') && (a == ' ' || a == '\n')) continue
            return false
        }
        return true
    }

    fun select(x0: Float, y0: Float, x1: Float, y1: Float): PdfPageHit? {
        if (text.isEmpty() || lines.isEmpty()) return null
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
        for (m in WEB_URL.findAll(text)) {
            var end = m.range.last + 1
            while (end > m.range.first && text[end - 1] in ".,;:!?)']\"") end--
            val url = text.substring(m.range.first, end)
            if (url.length <= 8) continue
            val rects = boxesOf(m.range.first, end)
            var k = 0
            while (k + 3 < rects.size) {
                out += PdfPageLink(floatArrayOf(rects[k], rects[k + 1], rects[k + 2], rects[k + 3]), -1, url)
                k += 4
            }
        }
        return out
    }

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

    private fun continuesWord(i: Int): Boolean {
        val c = text[i]
        if (isWord(c)) return true
        if (c != '\'' && c != '\u2019' && c != '-') return false
        return i > 0 && i + 1 < text.length && isWord(text[i - 1]) && isWord(text[i + 1])
    }

    fun boxesOf(from: Int, to: Int): FloatArray {
        val rects = ArrayList<FloatArray>()
        var curLine = -1
        var cur: FloatArray? = null
        for (k in from until to) {
            if (text[k] == '\n') continue
            val l = boxes[k * 4]
            val t = boxes[k * 4 + 1]
            val r = boxes[k * 4 + 2]
            val b = boxes[k * 4 + 3]
            if (r <= l && b <= t) continue
            val line = linesOf[k]
            if (cur == null || line != curLine) {
                cur = floatArrayOf(l, t, max(r, l + 0.5f), max(b, t + 0.5f))
                rects += cur
                curLine = line
            } else {
                cur[0] = min(cur[0], l)
                cur[1] = min(cur[1], t)
                cur[2] = max(cur[2], r)
                cur[3] = max(cur[3], b)
            }
        }
        val out = FloatArray(rects.size * 4)
        for ((i, r) in rects.withIndex()) {
            out[i * 4] = r[0]
            out[i * 4 + 1] = r[1]
            out[i * 4 + 2] = r[2]
            out[i * 4 + 3] = r[3]
        }
        return out
    }

    private companion object {
        val WEB_URL = Regex("""(?:https?://|mailto:)[^\s<>()"'\[\]]+""", RegexOption.IGNORE_CASE)
    }
}

private class GlyphCollector(private val crop: DoubleArray, private val turn: Int, private val unit: Double) {
    private val sb = StringBuilder()
    private var boxes = FloatArray(1024)
    private var linesOf = IntArray(256)
    private var lineId = 0
    private var hasPrev = false
    private var prevEndX = 0f
    private var prevEndY = 0f
    private var prevDirX = 1f
    private var prevDirY = 0f
    private var prevH = 12f
    private var prevT = 0f
    private var prevR = 0f
    private var prevB = 0f

    fun emit(str: String, x0: Double, y0: Double, x1: Double, y1: Double, m: DoubleArray) {
        if (str.isEmpty() || sb.length >= PdfText.MAX_CHARS) return
        val quad = shownQuad(x0, y0, x1, y1, m) ?: return
        val midY = (y0 + y1) * 0.5
        val p0 = shownPoint(x0, midY, m) ?: return
        val p1 = shownPoint(x1, midY, m) ?: return
        val q0 = shownPoint((x0 + x1) * 0.5, y0, m) ?: return
        val q1 = shownPoint((x0 + x1) * 0.5, y1, m) ?: return
        val h = max(1f, hypot(q1[0] - q0[0], q1[1] - q0[1]))
        var dx = p1[0] - p0[0]
        var dy = p1[1] - p0[1]
        var advLen = hypot(dx, dy)
        val dirX: Float
        val dirY: Float
        if (advLen > 1e-3f) {
            dirX = dx / advLen
            dirY = dy / advLen
        } else {
            val b0 = shownPoint(0.0, 0.0, m) ?: return
            val b1 = shownPoint(1.0, 0.0, m) ?: return
            val bl = hypot(b1[0] - b0[0], b1[1] - b0[1]).coerceAtLeast(1e-4f)
            dirX = (b1[0] - b0[0]) / bl
            dirY = (b1[1] - b0[1]) / bl
            advLen = 0f
        }
        if (hasPrev) {
            val refH = min(h, prevH)
            val vx = p0[0] - prevEndX
            val vy = p0[1] - prevEndY
            val along = vx * dirX + vy * dirY
            val across = abs(-vx * dirY + vy * dirX)
            val sameDir = dirX * prevDirX + dirY * prevDirY > 0.7f
            val sameLine = sameDir && across <= 0.55f * refH && along >= -0.65f * refH
            if (!sameLine) {
                if (sb.isNotEmpty() && sb[sb.length - 1] != '\n') {
                    while (sb.isNotEmpty() && sb[sb.length - 1] == ' ') popChar()
                    if (sb.isNotEmpty() && sb[sb.length - 1] != '\n') {
                        pushChar('\n', prevR, prevT, prevR, prevB, lineId)
                        lineId++
                    }
                }
            } else if (along > 0.16f * refH && sb.isNotEmpty() && !sb[sb.length - 1].isWhitespace() && !str[0].isWhitespace()) {
                val span = min(along, 0.55f * refH)
                val sx1 = prevEndX + dirX * span
                val sy1 = prevEndY + dirY * span
                val half = 0.5f * refH
                val nx = -dirY * half
                val ny = dirX * half
                val sl = min(min(prevEndX + nx, prevEndX - nx), min(sx1 + nx, sx1 - nx))
                val sr = max(max(prevEndX + nx, prevEndX - nx), max(sx1 + nx, sx1 - nx))
                val st = min(min(prevEndY + ny, prevEndY - ny), min(sy1 + ny, sy1 - ny))
                val sb0 = max(max(prevEndY + ny, prevEndY - ny), max(sy1 + ny, sy1 - ny))
                pushChar(' ', sl, st, max(sl + 0.2f, sr), max(st + 0.2f, sb0), lineId)
            }
        }
        val count = str.length
        val stepX = (x1 - x0) / count
        for (i in 0 until count) {
            if (sb.length >= PdfText.MAX_CHARS) break
            val ch = str[i]
            val sub = if (count == 1) quad else shownQuad(x0 + stepX * i, y0, x0 + stepX * (i + 1), y1, m) ?: quad
            val cl = sub[0]
            val ct = sub[1]
            val cr = max(cl + 0.2f, sub[2])
            val cb = max(ct + 0.2f, sub[3])
            if (ch == '\r' || ch == '\n') {
                if (sb.isNotEmpty() && sb[sb.length - 1] != '\n') {
                    pushChar('\n', cl, ct, cl, cb, lineId)
                    lineId++
                }
                continue
            }
            val norm = if (ch < ' ' || ch == '\u00A0') ' ' else ch
            val endFrac = (i + 1).toFloat() / count
            val cxEnd = p0[0] + dx * endFrac
            val cyEnd = p0[1] + dy * endFrac
            if (norm == ' ' && sb.isNotEmpty() && (sb[sb.length - 1] == ' ' || sb[sb.length - 1] == '\n')) {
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
        val idx = sb.length
        if (idx >= linesOf.size) {
            linesOf = linesOf.copyOf(linesOf.size * 2)
            boxes = boxes.copyOf(linesOf.size * 4)
        }
        sb.append(ch)
        linesOf[idx] = line
        boxes[idx * 4] = l
        boxes[idx * 4 + 1] = t
        boxes[idx * 4 + 2] = r
        boxes[idx * 4 + 3] = b
    }

    private fun popChar() {
        if (sb.isNotEmpty()) sb.setLength(sb.length - 1)
    }

    private fun shownPoint(x: Double, y: Double, m: DoubleArray): FloatArray? {
        val ux = x * m[0] + y * m[2] + m[4]
        val uy = x * m[1] + y * m[3] + m[5]
        if (!ux.isFinite() || !uy.isFinite()) return null
        val bx0 = crop[0]
        val by0 = crop[1]
        val bx1 = crop[2]
        val by1 = crop[3]
        val u = unit.toFloat()
        return when (turn) {
            90 -> floatArrayOf(((uy - by0) * u).toFloat(), ((ux - bx0) * u).toFloat())
            180 -> floatArrayOf(((bx1 - ux) * u).toFloat(), ((uy - by0) * u).toFloat())
            270 -> floatArrayOf(((by1 - uy) * u).toFloat(), ((bx1 - ux) * u).toFloat())
            else -> floatArrayOf(((ux - bx0) * u).toFloat(), ((by1 - uy) * u).toFloat())
        }
    }

    private fun shownQuad(x0: Double, y0: Double, x1: Double, y1: Double, m: DoubleArray): FloatArray? {
        var uxMin = Double.POSITIVE_INFINITY
        var uyMin = Double.POSITIVE_INFINITY
        var uxMax = Double.NEGATIVE_INFINITY
        var uyMax = Double.NEGATIVE_INFINITY
        val xs = doubleArrayOf(x0, x1, x1, x0)
        val ys = doubleArrayOf(y0, y0, y1, y1)
        for (i in 0..3) {
            val ux = xs[i] * m[0] + ys[i] * m[2] + m[4]
            val uy = xs[i] * m[1] + ys[i] * m[3] + m[5]
            if (!ux.isFinite() || !uy.isFinite()) return null
            if (ux < uxMin) uxMin = ux
            if (uy < uyMin) uyMin = uy
            if (ux > uxMax) uxMax = ux
            if (uy > uyMax) uyMax = uy
        }
        val cx = (uxMin + uxMax) * 0.5
        val cy = (uyMin + uyMax) * 0.5
        if (cx < crop[0] - 4.0 || cx > crop[2] + 4.0 || cy < crop[1] - 4.0 || cy > crop[3] + 4.0) return null
        val bx0 = crop[0]
        val by0 = crop[1]
        val bx1 = crop[2]
        val by1 = crop[3]
        val u = unit.toFloat()
        return when (turn) {
            90 -> floatArrayOf(((uyMin - by0) * u).toFloat(), ((uxMin - bx0) * u).toFloat(), ((uyMax - by0) * u).toFloat(), ((uxMax - bx0) * u).toFloat())
            180 -> floatArrayOf(((bx1 - uxMax) * u).toFloat(), ((uyMin - by0) * u).toFloat(), ((bx1 - uxMin) * u).toFloat(), ((uyMax - by0) * u).toFloat())
            270 -> floatArrayOf(((by1 - uyMax) * u).toFloat(), ((bx1 - uxMax) * u).toFloat(), ((by1 - uyMin) * u).toFloat(), ((bx1 - uxMin) * u).toFloat())
            else -> floatArrayOf(((uxMin - bx0) * u).toFloat(), ((by1 - uyMax) * u).toFloat(), ((uxMax - bx0) * u).toFloat(), ((by1 - uyMin) * u).toFloat())
        }
    }

    fun build(): PageLayout {
        while (sb.isNotEmpty() && sb[sb.length - 1].isWhitespace()) popChar()
        val n = sb.length
        if (n == 0) return PageLayout("", FloatArray(0), IntArray(0), emptyList())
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
                if (sb[end] != '\n') {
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
        return PageLayout(sb.toString(), finalBoxes, finalLines, spans)
    }
}

private class StreamWalker(
    private val f: PdfFile,
    private val fontCache: IdentityHashMap<PdfDict, FontSpec>,
    private val out: GlyphCollector,
) {
    private var steps = 0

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

    fun walk(content: ByteArray, resources: PdfDict?, initialCtm: DoubleArray, formDepth: Int) {
        if (formDepth > 6) return
        val fontsDict = guarded { f.dict(resources?.get("Font")) }
        val xobjects = guarded { f.dict(resources?.get("XObject")) }
        val bytes = ArrayBytes(content)
        val lx = PdfLexer(bytes, 0)
        val ops = ArrayList<Any?>()
        var state = State(initialCtm)
        val stack = ArrayList<State>()
        var tm = doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
        var tlm = doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
        while (++steps <= PdfText.MAX_OPERATORS) {
            val token = guarded { lx.next() } ?: break
            if (token === PdfLexer.END) break
            if (token !is PdfWord) {
                ops.add(token)
                if (ops.size > 128) ops.removeAt(0)
                continue
            }
            when (token.word) {
                "q" -> if (stack.size < 48) stack.add(state.copy())
                "Q" -> if (stack.isNotEmpty()) state = stack.removeAt(stack.size - 1)
                "cm" -> if (ops.size >= 6) {
                    val m = mat6(ops)
                    if (m != null) state.ctm = PdfText.mul(m, state.ctm)
                }
                "BT" -> {
                    tm = doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
                    tlm = doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
                }
                "Tf" -> if (ops.size >= 2) {
                    val name = (ops[ops.size - 2] as? PdfName)?.name
                    val sz = (ops[ops.size - 1] as? Number)?.toDouble()
                    if (sz != null) state.fontSize = sz
                    if (name != null) {
                        val fd = guarded { f.dict(fontsDict?.get(name)) }
                        state.font = if (fd != null) fontCache.getOrPut(fd) { FontSpec.from(f, fd) } else null
                    }
                }
                "Tc" -> num1(ops)?.let { state.charSpace = it }
                "Tw" -> num1(ops)?.let { state.wordSpace = it }
                "Tz" -> num1(ops)?.let { state.hScale = it / 100.0 }
                "TL" -> num1(ops)?.let { state.leading = it }
                "Ts" -> num1(ops)?.let { state.rise = it }
                "Tm" -> if (ops.size >= 6) {
                    val m = mat6(ops)
                    if (m != null) {
                        tlm = m
                        tm = m.copyOf()
                    }
                }
                "Td" -> if (ops.size >= 2) {
                    val tx = (ops[ops.size - 2] as? Number)?.toDouble()
                    val ty = (ops[ops.size - 1] as? Number)?.toDouble()
                    if (tx != null && ty != null) {
                        tlm = PdfText.mul(doubleArrayOf(1.0, 0.0, 0.0, 1.0, tx, ty), tlm)
                        tm = tlm.copyOf()
                    }
                }
                "TD" -> if (ops.size >= 2) {
                    val tx = (ops[ops.size - 2] as? Number)?.toDouble()
                    val ty = (ops[ops.size - 1] as? Number)?.toDouble()
                    if (tx != null && ty != null) {
                        state.leading = -ty
                        tlm = PdfText.mul(doubleArrayOf(1.0, 0.0, 0.0, 1.0, tx, ty), tlm)
                        tm = tlm.copyOf()
                    }
                }
                "T*" -> {
                    tlm = PdfText.mul(doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, -state.leading), tlm)
                    tm = tlm.copyOf()
                }
                "Tj" -> (ops.lastOrNull() as? PdfString)?.let { tm = showString(it.bytes, state, tm) }
                "'" -> (ops.lastOrNull() as? PdfString)?.let {
                    tlm = PdfText.mul(doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, -state.leading), tlm)
                    tm = showString(it.bytes, state, tlm.copyOf())
                }
                "\"" -> if (ops.size >= 3) {
                    (ops[ops.size - 3] as? Number)?.toDouble()?.let { state.wordSpace = it }
                    (ops[ops.size - 2] as? Number)?.toDouble()?.let { state.charSpace = it }
                    (ops[ops.size - 1] as? PdfString)?.let {
                        tlm = PdfText.mul(doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, -state.leading), tlm)
                        tm = showString(it.bytes, state, tlm.copyOf())
                    }
                }
                "TJ" -> (ops.lastOrNull() as? List<*>)?.let { arr ->
                    var cur = tm
                    for (item in arr) {
                        when (item) {
                            is PdfString -> cur = showString(item.bytes, state, cur)
                            is Number -> {
                                val shift = -item.toDouble() * 0.001 * state.fontSize
                                val dx = if (state.font?.vertical == true) 0.0 else shift * state.hScale
                                val dy = if (state.font?.vertical == true) shift else 0.0
                                cur = PdfText.mul(doubleArrayOf(1.0, 0.0, 0.0, 1.0, dx, dy), cur)
                            }
                        }
                    }
                    tm = cur
                }
                "Do" -> {
                    val name = (ops.lastOrNull() as? PdfName)?.name
                    val xo = if (name != null) guarded { f.stream(xobjects?.get(name)) } else null
                    if (xo != null && guarded { f.name(xo.dict["Subtype"]) } == "Form") {
                        val formBytes = guarded { f.decoded(xo, PdfText.MAX_CONTENT) }
                        if (formBytes != null && formBytes.isNotEmpty()) {
                            val formMat = guarded { f.array(xo.dict["Matrix"]) }?.let { matList(it) } ?: doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
                            val formRes = guarded { f.dict(xo.dict["Resources"]) } ?: resources
                            walk(formBytes, formRes, PdfText.mul(formMat, state.ctm), formDepth + 1)
                        }
                    }
                }
                "BI" -> skipInlineImage(bytes, lx)
            }
            ops.clear()
        }
    }

    private fun showString(raw: ByteArray, state: State, tm0: DoubleArray): DoubleArray {
        val font = state.font ?: FontSpec.DEFAULT
        var cur = tm0
        var p = 0
        val total = PdfText.mul(cur, state.ctm)
        if (!total[0].isFinite()) return cur
        while (p < raw.size) {
            val step = font.readCode(raw, p)
            val code = step ushr 8
            val len = step and 0xFF
            p += len
            val unicode = font.decode(code)
            val w0 = font.widthOf(code)
            val fs = state.fontSize
            if (font.vertical) {
                val dy = w0 * fs + state.charSpace + (if (code == 32 && len == 1) state.wordSpace else 0.0)
                if (unicode.isNotEmpty()) {
                    val m = PdfText.mul(cur, state.ctm)
                    out.emit(unicode, -0.5 * fs, w0 * fs, 0.5 * fs, 0.0, m)
                }
                cur = PdfText.mul(doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, dy), cur)
            } else {
                val glyphW = w0 * fs * state.hScale
                val adv = (w0 * fs + state.charSpace + (if (code == 32 && len == 1) state.wordSpace else 0.0)) * state.hScale
                if (unicode.isNotEmpty()) {
                    val m = PdfText.mul(cur, state.ctm)
                    val y0 = state.rise + font.descent * fs
                    val y1 = state.rise + font.ascent * fs
                    out.emit(unicode, 0.0, y0, glyphW, y1, m)
                }
                cur = PdfText.mul(doubleArrayOf(1.0, 0.0, 0.0, 1.0, adv, 0.0), cur)
            }
        }
        return cur
    }

    /** Skips from `BI` past `ID <image bytes> EI` so binary image data cannot confuse the content lexer. */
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

    private fun num1(ops: List<Any?>): Double? = (ops.lastOrNull() as? Number)?.toDouble()

    private fun mat6(ops: List<Any?>): DoubleArray? {
        val base = ops.size - 6
        val m = DoubleArray(6)
        for (i in 0..5) m[i] = (ops[base + i] as? Number)?.toDouble() ?: return null
        return m
    }

    private fun matList(list: List<Any?>): DoubleArray? {
        if (list.size != 6) return null
        val m = DoubleArray(6)
        for (i in 0..5) m[i] = (f.resolve(list[i]) as? Number)?.toDouble() ?: return null
        return m
    }
}

/** A PDF font's code lengths, character mapping (/ToUnicode or /Encoding) and glyph metrics in em units. */
private class FontSpec(
    private val twoByte: Boolean,
    private val ranges: List<IntArray>,
    private val toUnicode: Map<Int, String>?,
    private val encoding: Array<String?>?,
    private val widths: Map<Int, Double>,
    private val defaultWidth: Double,
    val ascent: Double,
    val descent: Double,
    val vertical: Boolean,
) {
    /** Packed `(code shl 8) or byteLength`. */
    fun readCode(b: ByteArray, at: Int): Int {
        val b0 = b[at].toInt() and 0xFF
        if (ranges.isNotEmpty()) {
            var acc = 0
            for (len in 1..min(4, b.size - at)) {
                acc = (acc shl 8) or (b[at + len - 1].toInt() and 0xFF)
                if (ranges.any { it[0] == len && acc in it[1]..it[2] }) return (acc shl 8) or len
            }
        }
        if (twoByte && at + 1 < b.size) {
            val c = (b0 shl 8) or (b[at + 1].toInt() and 0xFF)
            return (c shl 8) or 2
        }
        return (b0 shl 8) or 1
    }

    fun decode(code: Int): String {
        toUnicode?.get(code)?.let { return it }
        if (code in 0..255) encoding?.get(code)?.let { return it }
        if (!twoByte && code in 0..255) return WIN_ANSI[code] ?: code.toChar().toString()
        return if (code in 0x20..0xD7FF || code in 0xE000..0xFFFD) code.toChar().toString() else ""
    }

    fun widthOf(code: Int): Double = widths[code] ?: if (vertical) -1.0 else defaultWidth

    companion object {
        val DEFAULT = FontSpec(false, emptyList(), null, null, emptyMap(), 0.55, 0.78, -0.22, false)

        fun from(f: PdfFile, dict: PdfDict): FontSpec {
            val subtype = guarded { f.name(dict["Subtype"]) } ?: ""
            val encObj = dict["Encoding"]
            val encName = guarded { f.name(encObj) }
            val vertical = encName == "Identity-V" || encName?.endsWith("-V") == true
            val isType0 = subtype == "Type0"
            val cmapStream = guarded { f.stream(dict["ToUnicode"]) }
            val parsedCmap = cmapStream?.let { guarded { parseToUnicode(f.decoded(it, PdfText.MAX_CONTENT)) } }
            var ranges = parsedCmap?.first.orEmpty()
            if (ranges.isEmpty() && isType0) {
                val encStream = guarded { f.stream(encObj) }
                if (encStream != null) ranges = guarded { parseCodespace(f.decoded(encStream, PdfText.MAX_CONTENT)) }.orEmpty()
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
            return FontSpec(twoByte, ranges, parsedCmap?.second, encoding, widths, defW, asc, desc, vertical)
        }

        private fun readDescriptorMetrics(f: PdfFile, fd: PdfDict?): DoubleArray? {
            if (fd == null) return null
            val rawAsc = guarded { f.number(fd["Ascent"]) }
            val rawDesc = guarded { f.number(fd["Descent"]) }
            var a = if (rawAsc != null && rawAsc != 0.0) (if (abs(rawAsc) > 5.0) rawAsc * 0.001 else rawAsc) else 0.78
            var d = if (rawDesc != null && rawDesc != 0.0) (if (abs(rawDesc) > 5.0) rawDesc * 0.001 else rawDesc) else -0.22
            if (d > 0.0) d = -d
            if (a <= 0.1) a = 0.78
            return doubleArrayOf(a.coerceIn(0.3, 1.4), d.coerceIn(-0.6, -0.05))
        }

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

        private fun parseCodespace(data: ByteArray): List<IntArray> = parseToUnicode(data).first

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

        private fun utf16Be(b: ByteArray): String {
            if (b.isEmpty()) return ""
            if (b.size == 1) return ((b[0].toInt() and 0xFF).toChar()).toString()
            val chars = CharArray(b.size / 2)
            for (i in chars.indices) {
                chars[i] = (((b[i * 2].toInt() and 0xFF) shl 8) or (b[i * 2 + 1].toInt() and 0xFF)).toChar()
            }
            return String(chars).replace("\u0000", "")
        }

        private fun buildEncoding(f: PdfFile, encObj: Any?): Array<String?> {
            val resolved = guarded { f.resolve(encObj) }
            val baseName = when (resolved) {
                is PdfName -> resolved.name
                is PdfDict -> guarded { f.name(resolved["BaseEncoding"]) }
                else -> null
            }
            val table = Array<String?>(256) { code ->
                when (baseName) {
                    "MacRomanEncoding" -> MAC_ROMAN[code]
                    else -> WIN_ANSI[code]
                }
            }
            if (resolved is PdfDict) {
                val diffs = guarded { f.array(resolved["Differences"]) }
                if (diffs != null) {
                    var code = 0
                    for (item in diffs) {
                        val v = guarded { f.resolve(item) }
                        when (v) {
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
