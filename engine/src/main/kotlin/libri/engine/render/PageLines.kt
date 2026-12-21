package libri.engine.render

/** A page's lines from its display list; a baseline within half the type's size of another (a superscript) joins it. */
object PageLines {
    /** The x-height as a share of the type's size: near enough for the faces Libri reads in. */
    const val X_HEIGHT = 0.5f

    /** The lines of `list` at `top`, scaled by `scale`, as (x-height top, baseline) pairs in px; null with no glyphs. */
    fun of(list: DisplayList, top: Float, scale: Float): FloatArray? {
        val m = measure(list) ?: return null
        return FloatArray(m.count * 2) { j ->
            val line = j / 2
            top + (if (j % 2 == 0) m.bases[line] - X_HEIGHT * m.sizes[line] else m.bases[line]) * scale
        }
    }

    /**
     * The page's drop caps (glyphs over [CAP] times their line's size), top to bottom, [MOST_CAPS] at most, each as five
     * numbers: the box it alone stands in (left, top, right, bottom), placed and scaled, in px, and how many times its
     * lines' size it is. The box ends short of the words beside it and of the lines over and under it, so what is done
     * to the cap's size inside it touches no other letter. Null for a page with none.
     */
    fun caps(list: DisplayList, left: Float, top: Float, scale: Float): FloatArray? {
        // Most pages are of one size, or near it: told by their few runs, with no glyph read.
        var least = Float.MAX_VALUE
        var most = 0f
        for (r in 0 until list.runCount) { least = minOf(least, list.runSize[r]); most = maxOf(most, list.runSize[r]) }
        if (most <= CAP * least) return null
        val m = measure(list) ?: return null
        // Each cap's line, its first and last glyph's x, its size and its baseline: a cap's letters share their line.
        val lines = IntArray(MOST_CAPS)
        val at = FloatArray(MOST_CAPS * 4)
        var n = 0
        for (r in 0 until list.runCount) {
            val s = list.runSize[r]
            for (g in list.runStart[r] until list.runStart[r] + list.runLength[r]) {
                val y = list.glyphPositions[g * 2 + 1]
                val line = m.lineOf(y)
                if (s <= CAP * m.sizes[line]) continue
                val x = list.glyphPositions[g * 2]
                var i = 0
                while (i < n && lines[i] != line) i++
                if (i == n) {
                    if (n == MOST_CAPS) continue
                    lines[n++] = line
                    at[i * 4] = x; at[i * 4 + 1] = x; at[i * 4 + 2] = s; at[i * 4 + 3] = y
                } else {
                    at[i * 4] = minOf(at[i * 4], x); at[i * 4 + 1] = maxOf(at[i * 4 + 1], x); at[i * 4 + 2] = maxOf(at[i * 4 + 2], s)
                }
            }
        }
        if (n == 0) return null
        val out = FloatArray(n * CAP_NUMBERS)
        for (i in 0 until n) {
            val first = at[i * 4]; val last = at[i * 4 + 1]; val s = at[i * 4 + 2]; val base = at[i * 4 + 3]
            val body = m.sizes[lines[i]]
            val room = BESIDE * body
            // The words beside it begin past its last letter, on a line between its top and its baseline.
            val beside = firstBeside(list, m, last, base - CAPITAL * s, base)
            val right = if (beside == Float.MAX_VALUE) last + s else maxOf(beside - room, last)
            // The nearest line over its top and the one under its baseline.
            var over = lines[i]
            while (over >= 0 && m.bases[over] > base - CAPITAL * s) over--
            val under = lines[i] + 1
            var y0 = base - 0.95f * s
            var y1 = base + 0.3f * s
            if (over >= 0) y0 = maxOf(y0, m.bases[over] + 0.3f * m.sizes[over])
            if (under < m.count) y1 = maxOf(base, minOf(y1, m.bases[under] - 0.8f * m.sizes[under]))
            val o = i * CAP_NUMBERS
            out[o] = left + (first - room) * scale; out[o + 1] = top + y0 * scale
            out[o + 2] = left + right * scale; out[o + 3] = top + y1 * scale
            out[o + 4] = s / body
        }
        return out
    }

    /** The least x past `x` of the glyphs that are no cap's, on the baselines from `y0` to `y1`; MAX_VALUE for none. */
    private fun firstBeside(list: DisplayList, m: Measured, x: Float, y0: Float, y1: Float): Float {
        var least = Float.MAX_VALUE
        for (r in 0 until list.runCount) for (g in list.runStart[r] until list.runStart[r] + list.runLength[r]) {
            val gx = list.glyphPositions[g * 2]
            val gy = list.glyphPositions[g * 2 + 1]
            if (gx > x && gx < least && gy > y0 && gy <= y1 + 1f && list.runSize[r] <= CAP * m.sizes[m.lineOf(gy)]) least = gx
        }
        return least
    }

    /** How many times its line's size a glyph is to be a drop cap. */
    const val CAP = 1.5f

    /** The caps [caps] gives of a page at most, and the numbers it gives for each. */
    const val MOST_CAPS = 4
    const val CAP_NUMBERS = 5

    /** Half the gap the layout leaves between a cap and the words beside it, in em of their size. */
    private const val BESIDE = 0.125f

    /** A capital's height in em, near enough for the faces Libri reads in. */
    private const val CAPITAL = 0.7f

    /** The page's lines: each one's baseline and size, top to bottom. */
    private class Measured(val bases: FloatArray, val sizes: FloatArray, val count: Int) {
        /** The line whose baseline is nearest `y`. */
        fun lineOf(y: Float): Int {
            var lo = 0
            var hi = count - 1
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (bases[mid] < y) lo = mid + 1 else hi = mid
            }
            return if (lo > 0 && y - bases[lo - 1] < bases[lo] - y) lo - 1 else lo
        }
    }

    private fun measure(list: DisplayList): Measured? {
        val n = list.glyphCount
        if (n == 0) return null
        // Each glyph as its baseline to a quarter px (high half) and its size (low half), sorted: a baseline's glyphs together.
        val keys = LongArray(n)
        var at = 0
        for (r in 0 until list.runCount) {
            val bits = list.runSize[r].toRawBits().toLong() and 0xFFFFFFFFL
            for (g in list.runStart[r] until list.runStart[r] + list.runLength[r]) {
                keys[at++] = (Math.round(list.glyphPositions[g * 2 + 1] * 4).toLong() shl 32) or bits
            }
        }
        keys.sort(0, at)
        var bases = FloatArray(16)
        var sizes = FloatArray(16)
        var most = IntArray(16)
        var lines = 0
        var i = 0
        while (i < at) {
            val k = keys[i] shr 32
            // The baseline's glyphs, and the size most of them have.
            var count = 0
            var best = 0f
            var bestRun = 0
            while (i < at && keys[i] shr 32 == k) {
                val s = keys[i] and 0xFFFFFFFFL
                var run = 0
                while (i < at && keys[i] shr 32 == k && keys[i] and 0xFFFFFFFFL == s) { run++; i++ }
                count += run
                if (run > bestRun) { bestRun = run; best = Float.fromBits(s.toInt()) }
            }
            val y = k / 4f
            val last = lines - 1
            if (last >= 0 && y - bases[last] < 0.5f * maxOf(sizes[last], best)) {
                if (count > most[last]) { bases[last] = y; sizes[last] = best; most[last] = count }
            } else {
                if (lines == bases.size) { bases = bases.copyOf(lines * 2); sizes = sizes.copyOf(lines * 2); most = most.copyOf(lines * 2) }
                bases[lines] = y; sizes[lines] = best; most[lines] = count
                lines++
            }
        }
        return Measured(bases, sizes, lines)
    }
}
