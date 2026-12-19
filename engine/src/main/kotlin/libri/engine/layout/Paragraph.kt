package libri.engine.layout

import libri.engine.css.Key
import libri.engine.css.Style
import libri.engine.text.BreakFinder
import libri.engine.text.Hyphenator
import libri.engine.text.WordCache
import libri.engine.util.FloatList
import libri.engine.util.IntList
import libri.engine.util.grown
import libri.engine.xml.Dom

/**
 * One paragraph: text gathered from a run of inline content, cut into words, set in lines. The engine's hot path: it
 * allocates nothing once its buffers have grown. Breaks are chosen together ([TotalFit]) in up to three tries (no
 * hyphens; hyphens; extra stretch); a paragraph too long for that, or one the tries cannot set, is set by first fit.
 *
 * Use: [begin], then [text] and [lineBreak] for the content in order, then [layout].
 */
class Paragraph(private val words: WordCache, private val breaks: BreakFinder, private val hyphenator: Hyphenator = Hyphenator.None) {
    private var buf = CharArray(2048)
    private var src = IntArray(2048)
    private var length = 0
    private var softHyphens = false

    // Spans: runs of the gathered text set alike (one face, size, color, node, letter spacing, baseline shift, lines and hyphens).
    private var spanCount = 0
    private var spanStart = IntArray(16)
    private var spanFace = IntArray(16)
    private var spanColor = IntArray(16)
    private var spanNode = IntArray(16)
    private var spanDecor = IntArray(16)
    private var spanHyphens = IntArray(16)
    private var spanLang = arrayOfNulls<String>(16)
    /** A picture's span ([picture]): its width and height in px; 0 for text. */
    private var spanPictureWidth = FloatArray(16)
    private var spanPictureHeight = FloatArray(16)
    private var spanSize = FloatArray(16)
    private var spanSpacing = FloatArray(16)
    private var spanShift = FloatArray(16)

    private val breakAt = IntList(256)
    private val breakKind = IntList(256)
    private var spaceWord = IntArray(8) { -1 }
    private var hyphenWord = IntArray(8) { -1 }
    private val one = CharArray(1)
    private var cut = CharArray(64)

    // The paragraph's segments, from its first: where each one's word lies in buf, its `hyphens`, the width before it.
    private var segPos = IntArray(256)
    private var segEnd = IntArray(256)
    private var segHyphens = IntArray(256)
    /** A segment whose letters take no spacing: [spaceable]. */
    private var segFixed = BooleanArray(256)
    /** A gap before a line number at the paragraph's end ([numberAfter]): it takes the last line's room. */
    private var segFill = BooleanArray(256)
    /** A segment's passage language (null: the book's). */
    private var segLang = arrayOfNulls<String>(256)
    /** The paragraph's first segment in the layout being made: where segPos and the like start. */
    private var firstSeg = 0
    private var segX = DoubleArray(256)

    private val fit = TotalFit()

    // The lines chosen: each ends after segment lineSeg or, when lineChar is 0 or more, inside it before that char.
    private val lineSeg = IntList(64)
    private val lineChar = IntList(64)
    /** The lines (by number) that end inside a word too wide for a line, cut with no hyphen. */
    private val bareLines = IntList(4)
    /** Where [cutWhereFull]'s cut falls, in the paragraph's px from its first segment. */
    private var cutX = 0.0

    // Hyphenation points by word, kept for the session: pointsAt[word] is where its count and points start in pool (-1 not
    // asked yet), poolEm the width in em before each point, pointsLang[word] the language asked in.
    private var pointsAt = IntArray(0)
    private var pointsLang = arrayOfNulls<String>(0)
    private val pool = IntList(1024)
    private val poolEm = FloatList(1024)

    // The points of one word ([pointsOf]): where its second part starts, and in em the width before there and kept.
    private val points = IntList(16)
    private val pointCut = FloatList(16)
    private val pointKeep = FloatList(16)
    private val asked = IntList(16)

    /** For measuring only: every paragraph set by first fit. The reader never sets it. */
    var firstFitOnly = false

    /** Whether the paragraph runs right to left, its words placed by [Bidi]. Set before [layout]. */
    var rtl = false

    /** Whether a tree its text came from may hold a right-to-left letter ([Dom.mayHoldRtl]); if none does, [layout] looks for none. */
    private var mayHoldRtl = false

    /** A float beside the first lines: that many are `floatCut` px narrower, `floatShift` px further right. Cleared by [layout]. */
    var floatLines = 0
    var floatCut = 0f
    var floatShift = 0f

    /** The book's language tag, which the hyphenator is told. A new one forgets the points found so far. */
    var language = ""
        set(value) {
            if (value == field) return
            field = value
            pointsAt.fill(-1)
            pool.clear()
            poolEm.clear()
        }

    val isEmpty: Boolean get() = length == 0

    val isBlank: Boolean get() { for (i in 0 until length) if (buf[i] != ' ') return false; return true }

    /** Nothing in it but spaces and line breaks, which draw nothing. */
    val drawsNothing: Boolean get() { for (i in 0 until length) if (buf[i] != ' ' && buf[i] != '\n') return false; return true }

    /** The last (so highest) node gathered into it, or -1. */
    val lastNode: Int get() = if (spanCount == 0) -1 else spanNode[spanCount - 1]

    /** Time spent in [layout] since this was last set to 0, in ns. */
    var nanos = 0L

    /** Paragraphs total fit could not set, since this was last set to 0. */
    var fellBack = 0

    /** Paragraphs total fit set at its first try (no hyphens), its second (hyphens) and its third (looser limits), since last cleared. */
    @JvmField val settledBy = IntArray(3)

    fun begin() {
        length = 0
        spanCount = 0
        softHyphens = false
        mayHoldRtl = false
    }

    /**
     * Adds the chars `from` to `to` of text node `node`, set in `face` as `st` says, white space folded as CSS says.
     * `caps` is how small capitals are made: [PLAIN], [LOWER], [SMALL] or [ALL_SMALL].
     */
    fun text(dom: Dom, node: Int, face: Int, st: Style, caps: Int, from: Int, to: Int) {
        val base = dom.a0[node]
        if (to <= from) return
        if (dom.mayHoldRtl) mayHoldRtl = true
        val size = st.size
        val color = if (st.colorSet) st.color else 0
        val transform = st.transform
        span(face, size, color, node, st.letterSpacing, st.shift, st.decoration, st.hyphens, st.lang)
        buf = buf.grown(length + (to - from))
        src = src.grown(length + (to - from))
        val chars = dom.chars
        val keepLines = st.whiteSpace == Key.PRE || st.whiteSpace == Key.PRE_WRAP
        var small = false
        var n = length
        for (i in from until to) {
            var c = chars[i]
            if (keepLines && (c == '\n' || c == '\r')) {
                // CR LF is one break; a break opening the paragraph (the one after "<pre>") is none.
                if (c == '\r' && i + 1 < to && chars[i + 1] == '\n') continue
                while (n > length && buf[n - 1] == ' ') n--
                if (n == 0) continue
                c = '\n'
            } else if (c == ' ' || c == '\n' || c == '\t' || c == '\r') {
                if (n == 0 || buf[n - 1] == ' ' || buf[n - 1] == '\n') continue
                c = ' '
            } else if (transform != Key.NONE) {
                c = when (transform) {
                    Key.UPPERCASE -> c.uppercaseChar()
                    Key.LOWERCASE -> c.lowercaseChar()
                    Key.CAPITALIZE -> if (n == 0 || buf[n - 1] == ' ') c.uppercaseChar() else c
                    else -> c
                }
            }
            if (c == SOFT_HYPHEN) softHyphens = true
            if (caps != PLAIN) {
                if (caps == LOWER) c = c.lowercaseChar()
                else {
                    val makeSmall = if (caps == ALL_SMALL) c.isLetter() else c.isLowerCase()
                    if (makeSmall) c = c.uppercaseChar()
                    if (makeSmall != small) {
                        small = makeSmall
                        length = n
                        span(face, if (small) size * SMALL_CAPS else size, color, node, st.letterSpacing, st.shift, st.decoration, st.hyphens, st.lang)
                    }
                }
            }
            buf[n] = c
            src[n] = i - base
            n++
        }
        length = n
    }

    /** Text node `node` of a paragraph walked past: at most its first kept char is gathered, for [drawsNothing] and [lastNode]. */
    fun pass(dom: Dom, node: Int, start: Int, end: Int) {
        span(-1, 0f, 0, node, 0f, 0f, 0, Key.NONE)
        if (dom.mayHoldRtl) mayHoldRtl = true
        if (length > 0 && !drawsNothing) return
        val chars = dom.chars
        for (i in start until end) {
            val c = chars[i]
            if (c == ' ' || c == '\n' || c == '\t' || c == '\r') continue
            buf = buf.grown(length + 1)
            src = src.grown(length + 1)
            buf[length] = c
            src[length] = i - dom.a0[node]
            length++
            return
        }
    }

    /** A `<br>`: the line ends here. One opening the paragraph opens a span of its own, so every segment names a node of this tree. */
    fun lineBreak(node: Int, face: Int, st: Style) {
        while (length > 0 && buf[length - 1] == ' ') length--
        if (spanCount == 0) span(face, st.size, if (st.colorSet) st.color else 0, node, st.letterSpacing, st.shift, st.decoration, st.hyphens, st.lang)
        buf = buf.grown(length + 1)
        src = src.grown(length + 1)
        buf[length] = '\n'
        src[length] = if (length > 0) src[length - 1] + 1 else 0
        length++
    }

    /** The word for chars[0, n) in `face` (a list marker): shaped once, like any word. */
    fun word(face: Int, chars: CharArray, n: Int): Int = words.word(face, chars, 0, n)

    /** A word's width in px at `size`. */
    fun width(word: Int, size: Float): Float = words.advance[word] * size

    /** A space's width in px in `face` at `size`. */
    fun spaceWidth(face: Int, size: Float): Float = spaceOf(face) * size

    /** Sets the paragraph `width` px wide at (`x`, `y`) into `out`; returns the y below its last row. */
    fun layout(
        out: ChapterLayout, x: Float, y: Float, width: Float, lineHeight: Float, baseline: Float, size: Float,
        indent: Float, align: Int, wordSpacing: Float, paragraph: Int, block: Int, breakBefore: Boolean, balance: Boolean = false,
    ): Float {
        while (length > 0 && buf[length - 1] == ' ') length--
        if (length == 0) return y
        val started = System.nanoTime()
        val seg0 = out.segCount
        firstSeg = seg0
        pieces(out, wordSpacing)
        val n = out.segCount - seg0
        val justify = align == Key.JUSTIFY
        val book = !firstFitOnly
        val bidi = rtl || (mayHoldRtl && Bidi.hasRtl(buf, 0, length))
        // Letters spaced to fill a justified line: never in right-to-left text, whose joined letters must not part.
        val letters = justify && book && !bidi
        val firstRoom = width - indent
        // Total fit unless too long for it; its hyphenation points are found up front (first fit asks only when needed).
        var words = 1
        for (s in seg0 until out.segCount - 1) if (out.segBreak[s].toInt() != 0) words++
        // A word wider than a line is cut by first fit; total fit would leave it running past the line's end.
        val total = book && words <= MOST_WORDS && floatLines == 0 && !overlong(out, seg0, n, minOf(firstRoom, width))
        val hasPoints = candidates(out, seg0, n, justify, letters, total && mayHyphenate())
        lineSeg.clear(); lineChar.clear(); bareLines.clear()
        var set = false
        // Balanced: the narrowest width that keeps the number of lines, placed as the whole width's would be.
        var setX = x
        var setWidth = width
        if (balance && floatLines == 0) {
            firstFit(out, seg0, n, firstRoom, width)
            val lines = lineSeg.size
            if (lines >= 2) {
                var lo = width / lines
                var hi = width
                repeat(BALANCE_STEPS) {
                    val mid = (lo + hi) / 2f
                    firstFit(out, seg0, n, mid - indent, mid)
                    if (lineSeg.size <= lines) hi = mid else lo = mid
                }
                setWidth = hi
                setX = when (align) { Key.CENTER -> x + (width - hi) / 2f; Key.RIGHT -> x + width - hi; else -> x }
                firstFit(out, seg0, n, hi - indent, hi)
            }
            set = true
        }
        if (total && !set) {
            val em = spanSize[0]
            val ragged = if (justify) 0f else RAGGED * em
            // The second try only when there are hyphens to try.
            var tried = 0
            set = fit.run(firstRoom, width, ragged, LIMIT, 0f, false)
            if (!set && hasPoints) { tried = 1; set = fit.run(firstRoom, width, ragged, LIMIT, 0f, true) }
            if (!set) { tried = 2; set = fit.run(firstRoom, width, ragged, if (hasPoints) LAST_LIMIT_HYPHENATED else LAST_LIMIT, EXTRA * em, hasPoints) }
            if (set) {
                settledBy[tried]++
                for (i in 0 until fit.chosen.size) {
                    val c = fit.chosen[i]
                    lineSeg.add(fit.seg[c]); lineChar.add(fit.char[c])
                }
            }
        }
        if (!set && book) fellBack++
        if (!set) firstFit(out, seg0, n, firstRoom, width)
        if (bidi) Bidi.levels(out, seg0, out.segCount, buf, length, segPos, segEnd, rtl)
        val top = rows(out, seg0, setX, y, setWidth, lineHeight, baseline, size, indent, align, paragraph, block, breakBefore, bidi, letters)
        floatLines = 0
        nanos += System.nanoTime() - started
        return top
    }

    /** The break candidates of the n segments from seg0, hyphenation points too with `withPoints`; returns whether any was added. */
    private fun candidates(out: ChapterLayout, seg0: Int, n: Int, justify: Boolean, letters: Boolean, withPoints: Boolean): Boolean {
        fit.clear()
        segX = segX.grown(n)
        var w = 0.0
        var y = 0.0
        var z = 0.0
        var any = false
        for (j in 0 until n) {
            val s = seg0 + j
            segX[j] = w
            if (withPoints && pointsOf(out, seg0, n, j) > 0) {
                any = true
                val hw = hyphenWidth(out, s)
                val size = out.segSize[s]
                val spacing = out.segSpacing[s]
                val p = segPos[j]
                for (i in 0 until points.size) {
                    val k = points[i]
                    val keep = if (buf[p + k - 1] == SOFT_HYPHEN) k - 1 else k
                    val first = pointKeep[i] * size + spacing * keep + hw
                    val cut = pointCut[i] * size + spacing * k
                    val give = if (letters) LETTERS * pointKeep[i] * size else 0.0
                    fit.add(j, k, w + first, y + give, z + give, w + cut, y + give, z + give, TotalFit.HYPHEN)
                }
            }
            w += segWidth(out, s)
            if (letters) { val give = LETTERS * letterWidth(out, s); y += give; z += give }
            val kind = out.segBreak[s].toInt()
            val space = out.segSpace[s]
            if (kind != 0 || j == n - 1) {
                var info = 0
                if (kind == BreakFinder.MUST || j == n - 1) info = info or TotalFit.FORCED
                if (j == n - 1) info = info or TotalFit.FINAL
                if (space == 0f && endsInHyphen(j)) info = info or TotalFit.HYPHEN
                val ew = w; val ey = y; val ez = z
                w += space
                if (justify) { y += space * STRETCH; z += space * SHRINK }
                fit.add(j, -1, ew, ey, ez, w, y, z, info)
            } else {
                w += space
                if (justify) { y += space * STRETCH; z += space * SHRINK }
            }
        }
        return any
    }

    /** First fit: each line takes all it can, splitting a word that does not fit at its last point that does. */
    private fun firstFit(out: ChapterLayout, seg0: Int, n: Int, firstRoom: Float, room: Float) {
        lineSeg.clear(); lineChar.clear(); bareLines.clear()
        val count = fit.count
        var startW = 0.0
        var startSeg = 0
        var startChar = 0
        var run = 0
        var lineRoom = firstRoom - (if (floatLines > 0) floatCut else 0f)
        var b = 0
        val hyphens = mayHyphenate()
        while (b < count) {
            if ((++haltAsks and ASK_EVERY) == 0) halted()
            var best = -1
            var any = -1
            var c = b
            while (c < count) {
                if (fit.endW[c] - startW > lineRoom + FIT) break
                any = c
                if (fit.info[c] and TotalFit.HYPHEN == 0 || run < TotalFit.MOST_HYPHENS || (fit.char[c] >= 0 && startSeg == fit.seg[c] && startChar > 0)) best = c
                if (fit.info[c] and TotalFit.FORCED != 0) break
                c++
            }
            if (best < 0) best = any
            if (c < count && best != c && hyphens) {
                // Split the word ending at c if it is one segment; a line inside one word may be a third hyphen in a row.
                val j = fit.seg[c]
                val wordStart = if (best >= 0) fit.seg[best] + 1 else startSeg
                val s = seg0 + j
                val inside = startSeg == j && startChar > 0
                if ((run < TotalFit.MOST_HYPHENS || inside) && wordStart == j && fit.char[c] < 0 && pointsOf(out, seg0, n, j) > 0) {
                    val hw = hyphenWidth(out, s)
                    val size = out.segSize[s]
                    val spacing = out.segSpacing[s]
                    var split = -1
                    for (i in points.size - 1 downTo 0) {
                        val k = points[i]
                        if (startSeg == j && k <= startChar) break
                        val keep = if (buf[segPos[j] + k - 1] == SOFT_HYPHEN) k - 1 else k
                        val first = pointKeep[i] * size + spacing * keep + hw
                        if (segX[j] + first - startW <= lineRoom + FIT) { split = i; break }
                    }
                    if (split >= 0) {
                        val k = points[split]
                        lineSeg.add(j); lineChar.add(k)
                        startW = segX[j] + pointCut[split] * size + spacing * k
                        startSeg = j; startChar = k
                        run++
                        lineRoom = room - (if (lineSeg.size < floatLines) floatCut else 0f)
                        b = c
                        continue
                    }
                }
            }
            if (best < 0 && c < count && fit.seg[c] >= startSeg) {
                // Nothing of the word fits: cut where the line is full, with no hyphen.
                var j = startSeg
                while (j < fit.seg[c] && segX[j + 1] - startW <= lineRoom + FIT) j++
                val from = if (j == startSeg) startChar else 0
                val k = cutWhereFull(out, seg0, j, from, startW, lineRoom)
                if (k > from) {
                    lineSeg.add(j); lineChar.add(k); bareLines.add(lineSeg.size - 1)
                    startW = cutX
                    startSeg = j
                    startChar = k
                    run = 0
                    lineRoom = room - (if (lineSeg.size < floatLines) floatCut else 0f)
                    b = c
                    continue
                }
                // A run of short pieces with no break between them (a row of dashes or of marks, pieces too short to cut
                // inside): the line ends after the last piece that fits whole, rather than the run going past the edge.
                if (j > startSeg) {
                    lineSeg.add(j - 1); lineChar.add(-1)
                    startW = segX[j]
                    startSeg = j
                    startChar = 0
                    run = 0
                    lineRoom = room - (if (lineSeg.size < floatLines) floatCut else 0f)
                    b = c
                    continue
                }
            }
            if (best < 0) best = c // nothing fits: a word wider than the line, set alone
            val inWord = fit.char[best]
            lineSeg.add(fit.seg[best]); lineChar.add(inWord)
            run = if (fit.info[best] and TotalFit.HYPHEN != 0) run + 1 else 0
            startW = fit.nextW[best]
            if (inWord >= 0) { startSeg = fit.seg[best]; startChar = inWord } else { startSeg = fit.seg[best] + 1; startChar = 0 }
            lineRoom = room - (if (lineSeg.size < floatLines) floatCut else 0f)
            b = best + 1
        }
    }

    /** Adds the rows of the lines chosen, splitting words broken at a hyphen; a line with larger text grows by as much. */
    private fun rows(
        out: ChapterLayout, seg0: Int, x: Float, y: Float, width: Float, lineHeight: Float, baseline: Float, size: Float,
        indent: Float, align: Int, paragraph: Int, block: Int, breakBefore: Boolean, bidi: Boolean, letters: Boolean,
    ): Float {
        var top = y
        var s = seg0
        var added = 0
        var lastSplitSeg = -1
        var lastSplitChar = 0
        val lines = lineSeg.size
        for (i in 0 until lines) {
            val j = lineSeg[i]
            val k = lineChar[i]
            val e = seg0 + j + added
            val bare = k >= 0 && isBare(i)
            if (k >= 0) {
                split(out, e, j, if (j == lastSplitSeg) lastSplitChar else 0, k, hyphen = !bare)
                added++
                lastSplitSeg = j; lastSplitChar = k
            }
            val first = i == 0
            val last = i == lines - 1
            val forced = last || (k < 0 && out.segBreak[e].toInt() == BreakFinder.MUST)
            val lead = if (first) indent else 0f
            val beside = i < floatLines
            val room = width - lead - (if (beside) floatCut else 0f)
            var sum = 0f
            var spaces = 0
            var tallest = size
            for (q in s until e) {
                val space = out.segSpace[q]
                sum += segWidth(out, q) + space
                if (space > 0f) spaces++
                if (out.segWord[q] >= 0 && out.segSize[q] > tallest) tallest = out.segSize[q]
                if (out.segPicture[q] > 0f) tallest = maxOf(tallest, pictureTall(out.segPicture[q], size, baseline))
            }
            sum += segWidth(out, e)
            if (out.segWord[e] >= 0 && out.segSize[e] > tallest) tallest = out.segSize[e]
            if (out.segPicture[e] > 0f) tallest = maxOf(tallest, pictureTall(out.segPicture[e], size, baseline))
            val grow = if (size > 0f) tallest / size else 1f
            var free = room - sum
            // A verse's line number at the paragraph's end: the gap before it takes the last line's room.
            val gapSeg = e - 1
            if (last && !rtl && free > 0f && align != Key.RIGHT && align != Key.CENTER && gapSeg >= s && segFill[gapSeg - seg0 - added]) {
                out.segSpace[gapSeg] += free
                sum += free
                free = 0f
            }
            // The indent is on the start side.
            var rowX = x + (if (rtl) 0f else lead) + (if (beside) floatShift else 0f)
            var stretch = 0f
            when (align) {
                Key.RIGHT -> rowX += free
                Key.CENTER -> rowX += (room - sum) / 2f
                // Below 0 when total fit closed the line up a little, its spaces and, where they may be spaced, its letters. A
                // last line keeps to the start; one the fit closed up (a paragraph's last, or one before a forced break) is
                // closed up as any other, or its end runs past the edge (a line with no space, as Japanese, by all of it).
                Key.JUSTIFY -> if (!forced || free < 0f) {
                    // The parts that splits before this line's own end added: a segment's word is its index less them.
                    val spread = if (letters) spreadLetters(out, s, e, free, added - (if (k >= 0) 1 else 0)) else 0f
                    if (spaces > 0) stretch = (free - spread) / spaces
                } else if (rtl) rowX += free
            }
            var flags = 0
            if (first) flags = flags or ChapterLayout.FIRST
            if (last) flags = flags or ChapterLayout.LAST
            if (first && breakBefore) flags = flags or ChapterLayout.BREAK_BEFORE
            if (k >= 0 && !bare) flags = flags or ChapterLayout.HYPHEN
            if (rtl) flags = flags or ChapterLayout.RTL
            if (bidi) flags = flags or ChapterLayout.BIDI
            out.addRow(top, lineHeight * grow, top + baseline * grow, rowX, stretch, s, e + 1, flags, paragraph, block, sum)
            top += lineHeight * grow
            s = e + 1
        }
        return top
    }

    /** Splits segment `e` (the paragraph's j, from char `from`) before char k: the first part, hyphened when `hyphen`, stays at e. */
    private fun split(out: ChapterLayout, e: Int, j: Int, from: Int, k: Int, hyphen: Boolean) {
        val p = segPos[j]
        val at = p + k
        val keep = if (hyphen && buf[at - 1] == SOFT_HYPHEN) at - 1 else at
        val n = keep - (p + from)
        cut = cut.grown(n + 1)
        System.arraycopy(buf, p + from, cut, 0, n)
        if (hyphen) cut[n] = '-'
        val face = out.segFace[e]
        val firstPart = words.word(face, cut, 0, if (hyphen) n + 1 else n)
        val secondPart = words.word(face, buf, at, segEnd[j])
        out.splitSeg(e)
        out.segWord[e] = firstPart; out.segSpace[e] = 0f; out.segTo[e] = src[at - 1] + 1; out.segBreak[e] = BreakFinder.ALLOWED.toByte()
        out.segWord[e + 1] = secondPart; out.segFrom[e + 1] = src[at]
    }

    /** The text size a line must grow to for a picture `height` px tall to stand on its baseline under the line's top. */
    private fun pictureTall(height: Float, size: Float, baseline: Float): Float = if (baseline > 0f) height * size / baseline else size

    private fun isBare(i: Int): Boolean {
        for (q in 0 until bareLines.size) if (bareLines[q] == i) return true
        return false
    }

    /** Whether a word of the paragraph's n segments is wider than `room`: its spans up to the next space or break together. */
    private fun overlong(out: ChapterLayout, seg0: Int, n: Int, room: Float): Boolean {
        var w = 0f
        for (s in seg0 until seg0 + n) {
            w += segWidth(out, s)
            if (w > room + FIT) return true
            if (out.segSpace[s] > 0f || out.segBreak[s].toInt() != 0) w = 0f
        }
        return false
    }

    /** The char of segment j before which a line from `startW`, `room` wide, is full (`from` when none); its x left in [cutX]. */
    private fun cutWhereFull(out: ChapterLayout, seg0: Int, j: Int, from: Int, startW: Double, room: Float): Int {
        val s = seg0 + j
        val word = out.segWord[s]
        if (word < 0) return from
        val n = segEnd[j] - segPos[j]
        val c0 = words.c0[word]
        if (words.c0[word + 1] - c0 != n || n - from < 2) return from
        val size = out.segSize[s]
        val spacing = out.segSpacing[s]
        var at = segX[j]
        var best = from
        var bestX = at
        for (i in 0 until n - 1) {
            at += words.charAdvance[c0 + i] * size + spacing
            if (i + 1 <= from) continue
            if (best > from && at - startW > room + FIT) break
            best = i + 1
            bestX = at
        }
        cutX = bestX
        return best
    }

    /** Whether any of the paragraph may be hyphenated: soft hyphens in it, or `hyphens: auto` and a hyphenator. */
    private fun mayHyphenate(): Boolean {
        if (softHyphens) return true
        if (hyphenator === Hyphenator.None) return false
        for (k in 0 until spanCount) if (spanHyphens[k] == Key.AUTO) return true
        return false
    }

    /** Fills [points] with where segment j, a whole word, may be split: its soft hyphens, else the hyphenator's; returns how many. */
    private fun pointsOf(out: ChapterLayout, seg0: Int, n: Int, j: Int): Int {
        points.clear(); pointCut.clear(); pointKeep.clear()
        val mode = segHyphens[j]
        if (mode == Key.NONE) return 0
        val p = segPos[j]
        val end = segEnd[j]
        if (end - p < (if (softHyphens) 3 else MIN_BEFORE + MIN_AFTER)) return 0 // most words, and quickly
        val s = seg0 + j
        val word = out.segWord[s]
        if (word < 0) return 0
        if (j > 0 && out.segBreak[s - 1].toInt() == 0) return 0
        if (j < n - 1 && out.segBreak[s].toInt() == 0) return 0
        val c0 = words.c0[word]
        if (words.c0[word + 1] - c0 != end - p) return 0
        if (softHyphens) {
            var em = 0f
            for (i in p until end - 1) {
                val advance = words.charAdvance[c0 + i - p]
                if (i > p && buf[i] == SOFT_HYPHEN) { points.add(i + 1 - p); pointKeep.add(em); pointCut.add(em + advance) }
                em += advance
            }
            if (points.size > 0) return points.size
        }
        if (mode != Key.AUTO || hyphenator === Hyphenator.None) return 0
        // In the passage's own language, else the book's; with none known, not at all.
        val lang = segLang[j] ?: language
        if (lang.isEmpty()) return 0
        if (word >= pointsAt.size) {
            val old = pointsAt.size
            pointsAt = pointsAt.copyOf(maxOf(word + 1, old * 2, 1024))
            pointsAt.fill(-1, old, pointsAt.size)
            pointsLang = pointsLang.copyOf(pointsAt.size)
        }
        var at = pointsAt[word]
        if (at >= 0 && pointsLang[word] != segLang[j]) at = -1
        if (at < 0) {
            // First time: a word of letters only (its punctuation either side left out) is asked; any other has none.
            at = pool.size
            pool.add(0); poolEm.add(0f)
            var a = p
            var b = end
            while (a < b && !letter(buf[a])) a++
            while (b > a && !letter(buf[b - 1])) b--
            var letters = b - a >= MIN_BEFORE + MIN_AFTER
            if (letters) for (i in a until b) if (!letter(buf[i])) { letters = false; break }
            if (letters) {
                asked.clear()
                hyphenator.points(buf, a, b, lang, asked)
                var last = 0
                var c = 0
                var em = 0f
                for (i in 0 until asked.size) {
                    val q = asked[i]
                    if (q <= last || q < MIN_BEFORE || q > b - a - MIN_AFTER) continue
                    val k = a - p + q
                    while (c < k) { em += words.charAdvance[c0 + c]; c++ }
                    pool.add(k); poolEm.add(em)
                    last = q
                }
            }
            pool.data[at] = pool.size - at - 1
            pointsAt[word] = at
            pointsLang[word] = segLang[j]
        }
        val count = pool[at]
        for (i in 1..count) { points.add(pool[at + i]); val em = poolEm[at + i]; pointCut.add(em); pointKeep.add(em) }
        return count
    }

    /** Whether segment j's word ends in a hyphen of its own (a line may break after "well-"). */
    private fun endsInHyphen(j: Int): Boolean {
        val end = segEnd[j]
        if (end == segPos[j]) return false
        val c = buf[end - 1]
        return c == '-' || c == '‐'
    }

    /**
     * Gives the letters of a justified line (segments s to e) their share of `free` px; returns the px they took, less the
     * spacing after the last letter, which would only move its ink off the edge.
     */
    private fun spreadLetters(out: ChapterLayout, s: Int, e: Int, free: Float, split: Int): Float {
        var spaces = 0.0
        var give = 0.0
        // The last word with letters to space, and its share.
        var lastSeg = -1
        var lastShare = 0.0
        for (q in s..e) {
            val share = LETTERS * letterWidth(out, q, split)
            give += share
            if (share > 0.0) { lastSeg = q; lastShare = share }
            if (q < e && out.segSpace[q] > 0f) spaces += out.segSpace[q] * (if (free > 0f) STRETCH else SHRINK)
        }
        if (give <= 0.0 || free == 0f) return 0f
        val part = if (spaces > 0.0) (free / (spaces + give)).coerceIn(-1.0, 1.0) else {
            // With no space to take the rest, the letters take all of `free` between them, the spacing after the last
            // letter (its share over its word's letters) left out, as it moves no ink; they may close up as far as the fit
            // counted on them (all of `give`), so a line the fit closed up ends at its edge.
            val word = out.segWord[lastSeg]
            val inner = give - lastShare / maxOf(1, words.g1[word] - words.g0[word])
            if (inner > 0.0) (free / inner).coerceIn(-give / inner, 1.0) else 0.0
        }
        var took = 0f
        var last = 0f
        for (q in s..e) {
            val word = out.segWord[q]
            if (word < 0) continue
            val glyphs = words.g1[word] - words.g0[word]
            if (glyphs == 0) continue
            val each = (part * LETTERS * letterWidth(out, q, split) / glyphs).toFloat()
            out.segSpacing[q] += each
            took += each * glyphs
            last = each
        }
        return took - last
    }

    /** A segment's word in px, without letter spacing. `split`: the parts that hyphen splits added before segment `s`. */
    private fun letterWidth(out: ChapterLayout, s: Int, split: Int = 0): Double {
        val word = out.segWord[s]
        return if (word < 0 || segFixed[s - firstSeg - split]) 0.0 else words.advance[word].toDouble() * out.segSize[s]
    }

    /** Whether c is a letter: a to z and A to Z, and the rest of ASCII, answered without the letter tables. */
    private fun letter(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || (c >= '\u0080' && c.isLetter())

    /** Whether a word's letters may be spaced apart: not with marks on them, nor right to left (joined letters would part). */
    private fun spaceable(from: Int, to: Int): Boolean {
        for (i in from until to) {
            val c = buf[i]
            // No mark and no right-to-left letter comes before U+0300, so most words ask no table at all.
            if (c < '\u0300') continue
            if (Bidi.isRtl(c)) return false
            when (Character.getType(c).toByte()) {
                Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK -> return false
            }
        }
        return true
    }

    /** The width of the hyphen added to a word of segment s, in px. */
    private fun hyphenWidth(out: ChapterLayout, s: Int): Float {
        val face = out.segFace[s]
        if (face >= hyphenWord.size) hyphenWord = hyphenWord.copyOf(maxOf(face + 1, hyphenWord.size * 2)).also { for (k in hyphenWord.size until it.size) it[k] = -1 }
        var w = hyphenWord[face]
        if (w < 0) {
            one[0] = '-'
            w = words.word(face, one, 0, 1)
            hyphenWord[face] = w
        }
        return words.advance[w] * out.segSize[s] + out.segSpacing[s]
    }

    /** A segment's word in px, letter spacing included; 0 for a segment that is only a space. */
    private fun segWidth(out: ChapterLayout, i: Int): Float {
        val word = out.segWord[i]
        if (word < 0) return 0f
        val w = words.advance[word] * out.segSize[i]
        val spacing = out.segSpacing[i]
        return if (spacing == 0f) w else w + spacing * (words.g1[word] - words.g0[word])
    }

    /** Starts a span at the current end unless the last one is set the same way; an empty last span is reused. */
    private fun span(
        face: Int, size: Float, color: Int, node: Int, spacing: Float, shift: Float, decor: Int, hyphens: Int, lang: String? = null,
        pictureWidth: Float = 0f, pictureHeight: Float = 0f,
    ) {
        var k = spanCount
        if (k > 0) {
            val last = k - 1
            if (spanFace[last] == face && spanSize[last] == size && spanColor[last] == color && spanNode[last] == node &&
                spanSpacing[last] == spacing && spanShift[last] == shift && spanDecor[last] == decor && spanHyphens[last] == hyphens && spanLang[last] == lang &&
                spanPictureWidth[last] == pictureWidth && spanPictureHeight[last] == pictureHeight) return
            if (spanStart[last] == length) k = last
        }
        if (k == spanStart.size) {
            val m = k * 2
            spanStart = spanStart.copyOf(m); spanFace = spanFace.copyOf(m); spanColor = spanColor.copyOf(m); spanNode = spanNode.copyOf(m)
            spanDecor = spanDecor.copyOf(m); spanHyphens = spanHyphens.copyOf(m); spanSize = spanSize.copyOf(m)
            spanSpacing = spanSpacing.copyOf(m); spanShift = spanShift.copyOf(m); spanLang = spanLang.copyOf(m)
            spanPictureWidth = spanPictureWidth.copyOf(m); spanPictureHeight = spanPictureHeight.copyOf(m)
        }
        spanStart[k] = length; spanFace[k] = face; spanSize[k] = size; spanColor[k] = color; spanNode[k] = node; spanLang[k] = lang
        spanSpacing[k] = spacing; spanShift[k] = shift; spanDecor[k] = decor; spanHyphens[k] = hyphens
        spanPictureWidth[k] = pictureWidth; spanPictureHeight[k] = pictureHeight
        spanCount = k + 1
    }

    /** A picture set in the line, `width` × `height` px, standing on the baseline. */
    fun picture(node: Int, face: Int, st: Style, width: Float, height: Float) = blankChar(node, face, st, width, height)

    /** Blank room in the line, `width` px: an inline element's padding and margin at a side. */
    fun gap(node: Int, face: Int, st: Style, width: Float) = blankChar(node, face, st, width, 0f)

    /** One char of the text standing for a word of `width` with no glyphs; its segment's place is empty, so a selection copies nothing. */
    private fun blankChar(node: Int, face: Int, st: Style, width: Float, height: Float) {
        span(face, st.size, if (st.colorSet) st.color else 0, node, 0f, st.shift, 0, Key.NONE, st.lang, width, height)
        buf = buf.grown(length + 1)
        src = src.grown(length + 1)
        buf[length] = OBJECT
        src[length] = 0
        length++
    }

    /** Cuts the gathered text at every place a line may break and every change of span, shaping each piece once. */
    private fun pieces(out: ChapterLayout, wordSpacing: Float) {
        breakAt.clear(); breakKind.clear()
        breaks.find(buf, length, breakAt, breakKind)
        val seg0 = out.segCount
        val spans = spanCount
        var bi = 0
        var si = 0
        var pos = 0
        while (pos < length) {
            if ((++haltAsks and ASK_EVERY) == 0) halted()
            while (si + 1 < spans && spanStart[si + 1] <= pos) si++
            val nextBreak = if (bi < breakAt.size) breakAt[bi] else length
            val nextSpan = if (si + 1 < spans) spanStart[si + 1] else Int.MAX_VALUE
            var end = minOf(nextBreak, nextSpan, length)
            if (end <= pos) { bi++; continue }
            // A run with no break longer than any line is taken in pieces, or cutting it at each full line would shape the
            // rest again (quadratic). No line holds MOST_RUN letters, so a real word is never cut.
            if (end - pos > MOST_RUN) {
                var cut = pos + MOST_RUN
                while (cut > pos + MOST_RUN / 2 && joined(buf[cut])) cut--
                end = cut
            }
            var wordEnd = end
            while (wordEnd > pos && (buf[wordEnd - 1] == ' ' || buf[wordEnd - 1] == '\n')) wordEnd--
            val face = spanFace[si]
            val size = spanSize[si]
            val fixed = wordEnd > pos && !spaceable(pos, wordEnd)
            val spacing = if (fixed) 0f else spanSpacing[si]
            val picture = spanPictureHeight[si]
            // A picture, or a gap (a width and no height): a blank word of its width.
            val blank = spanPictureWidth[si] > 0f
            // A gap before a verse's line number counts as a space while lines are broken; [rows] gives it the line's room.
            val fill = blank && picture == 0f && numberAfter(pos + 1)
            val word = if (fill && size > 0f) words.blank(spaceOf(face)) else if (blank && size > 0f) words.blank(spanPictureWidth[si] / size) else if (wordEnd > pos) words.word(face, buf, pos, wordEnd) else -1
            // Letter spacing follows every character, the space too.
            val space = if (wordEnd < end && buf[wordEnd] == ' ') spaceOf(face) * size + wordSpacing + spacing else 0f
            var kind = 0
            if (end == nextBreak && bi < breakAt.size) kind = breakKind[bi]
            else if (wordEnd < end && buf[end - 1] == '\n') kind = BreakFinder.MUST
            val from = src[pos]
            val to = if (wordEnd > pos && !blank) src[wordEnd - 1] + 1 else from
            val j = out.addSeg(word, face, size, space, spanColor[si], spanNode[si], from, to, kind, spacing, spanShift[si], spanDecor[si]) - seg0
            if (picture > 0f) out.segPicture[seg0 + j] = picture
            if (j == segPos.size) { val m = j * 2; segPos = segPos.copyOf(m); segEnd = segEnd.copyOf(m); segHyphens = segHyphens.copyOf(m); segFixed = segFixed.copyOf(m); segFill = segFill.copyOf(m); segLang = segLang.copyOf(m) }
            segPos[j] = pos; segEnd[j] = wordEnd; segHyphens[j] = spanHyphens[si]; segFixed[j] = fixed; segFill[j] = fill; segLang[j] = spanLang[si]
            if (end == nextBreak) bi++
            pos = end
        }
    }

    /** Asked every [ASK_EVERY] + 1 lines or runs whether to stop ([Halt]); never, unless the session is given one. */
    @JvmField var halt: Halt = Halt.NEVER
    private var haltAsks = 0

    private fun halted() {
        val why = halt.why()
        if (why != Halt.GO) throw LayoutStopped(why == Halt.TOO_LONG)
    }

    /** Whether `c` belongs with the character before it: a low surrogate, a mark, a joiner. */
    private fun joined(c: Char): Boolean = Character.isLowSurrogate(c) || when (Character.getType(c).toByte()) {
        Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK, Character.FORMAT -> true
        else -> false
    }

    /** Whether the paragraph's text from `from` to its end is one number and nothing else (white space aside): a verse's line number. */
    private fun numberAfter(from: Int): Boolean {
        var digits = 0
        for (i in from until length) {
            val c = buf[i]
            if (c in '0'..'9') { if (digits >= 0) digits++ else return false }
            else if (c == ' ' || c == '\n') { if (digits > 0) digits = -1 }
            else return false
        }
        return digits != 0
    }

    /** A space's advance in `face`, in em. */
    private fun spaceOf(face: Int): Float {
        if (face >= spaceWord.size) spaceWord = spaceWord.copyOf(maxOf(face + 1, spaceWord.size * 2)).also { for (k in spaceWord.size until it.size) it[k] = -1 }
        var w = spaceWord[face]
        if (w < 0) {
            one[0] = ' '
            w = words.word(face, one, 0, 1)
            spaceWord[face] = w
        }
        return words.advance[w]
    }

    companion object {
        /** How small capitals are made: not at all, by the face itself, or by setting capitals smaller. */
        const val PLAIN = 0
        const val LOWER = 1
        const val SMALL = 2
        const val ALL_SMALL = 3

        /** A made small capital's size, as a part of the text's. */
        const val SMALL_CAPS = 0.7f

        /** A paragraph of more words than this is set by first fit: total fit's time grows with it. */
        const val MOST_WORDS = 3000
        /** The longest run with no place to break shaped as one piece: longer than any line. */
        const val MOST_RUN = 512
        /** How often a paragraph asks its [Halt]: every 256 lines or runs (a mask). */
        private const val ASK_EVERY = 255
        /** The halvings that find a balanced heading's width: to a 4096th of the line. */
        const val BALANCE_STEPS = 12

        /** How far a word's letters may stretch or squeeze in justified text, as a part of its width, beside the spaces. */
        private const val LETTERS = 0.02

        /** How far a space may stretch and shrink in justified text, as parts of its width. */
        private const val STRETCH = 0.5
        private const val SHRINK = 1.0 / 3.0

        /** The loosest a line may be in the first two tries: its spaces stretched by all their stretch. */
        private const val LIMIT = 1f

        /** The loosest in the last try, its extra stretch counted; this bound keeps it quick. */
        private const val LAST_LIMIT = 2f

        /** The same with hyphenation points to break at, which leave the breaker less need of loose lines. */
        private const val LAST_LIMIT_HYPHENATED = 1.5f

        /** The room a ragged edge gives each line, and the extra stretch of the last try, in em of the paragraph's text. */
        private const val RAGGED = 3f
        private const val EXTRA = 1.5f

        /** How much a line may be over its room and still count as full, in px. */
        private const val FIT = 0.01

        /** A hyphen is never put nearer a word's start or end than this many letters. */
        private const val MIN_BEFORE = 2
        private const val MIN_AFTER = 3

        private const val SOFT_HYPHEN = '­'
        /** What stands in the text for a picture set in the line: Unicode's object replacement character. */
        private const val OBJECT = '￼'

        /** A quote mark that can open a word (»German«, ”Swedish”, 'tis): a drop cap takes it with its letter. */
        fun opensWithQuote(c: Char): Boolean = when (c) {
            '“', '‘', '„', '‚', '«', '‹', '»', '›', '"', '\'', '”', '’' -> true
            else -> false
        }
    }
}
