package libri.core.reader

/**
 * A paper's height worked out from its tile, the height lit from the top left. The tile repeats, so the height is solved
 * over it at once in frequencies; where the light says nothing (a ridge along it) [SMOOTH] holds it from wandering.
 */
object Heights {
    /** How firmly the height is held where the light says nothing. */
    private const val SMOOTH = 2e-3

    /** The standardized height of a tile (side a power of 2) lit as `lit × (h − h(x − dx, y − dy)) + flat × h`. */
    fun fromLit(tile: FloatArray, side: Int, dx: Double, dy: Double, lit: Double, flat: Double): FloatArray {
        require(side > 0 && side and (side - 1) == 0) { "the side must be a power of 2" }
        val re = DoubleArray(side * side)
        val im = DoubleArray(side * side)
        var mean = 0.0
        for (v in tile) mean += v
        mean /= tile.size
        for (i in tile.indices) re[i] = tile[i] - mean
        fft2(re, im, side, false)
        for (ky in 0 until side) {
            val wy = 2 * Math.PI * (if (ky <= side / 2) ky else ky - side) / side
            for (kx in 0 until side) {
                val wx = 2 * Math.PI * (if (kx <= side / 2) kx else kx - side) / side
                val i = ky * side + kx
                if (kx == 0 && ky == 0) { re[i] = 0.0; im[i] = 0.0; continue }
                // The operator in frequencies: lit × (1 − e^(−i(wx·dx + wy·dy))) + flat.
                val phase = wx * dx + wy * dy
                val gr = lit * (1 - Math.cos(phase)) + flat
                val gi = lit * Math.sin(phase)
                // H = conj(G) M / (|G|² + SMOOTH × |w|²): the light's answer, held smooth where it gives none.
                val den = gr * gr + gi * gi + SMOOTH * (wx * wx + wy * wy)
                val mr = re[i]
                val mi = im[i]
                re[i] = (gr * mr + gi * mi) / den
                im[i] = (gr * mi - gi * mr) / den
            }
        }
        fft2(re, im, side, true)
        return standardized(re)
    }

    /**
     * How wide a height's ridges are in px: its spread over its mean slope, wrapping, scaled so ribs `p` px apart give
     * `p / 2`; 0 when flat. `at` gives the gray (0..255) at an index, row by row.
     */
    fun grain(width: Int, height: Int, at: (Int) -> Int): Double {
        val n = width * height
        if (n == 0) return 0.0
        var sum = 0.0
        var squares = 0.0
        var steep = 0.0
        for (y in 0 until height) for (x in 0 until width) {
            val v = at(y * width + x).toDouble()
            sum += v
            squares += v * v
            val dx = at(y * width + (x + 1) % width) - v
            val dy = at(((y + 1) % height) * width + x) - v
            steep += Math.sqrt(dx * dx + dy * dy)
        }
        val mean = sum / n
        val spread = Math.sqrt(maxOf(squares / n - mean * mean, 0.0))
        if (steep <= 0.0) return 0.0
        return 2 * Math.sqrt(2.0) * spread / (steep / n)
    }

    /** The same lighting applied to a height, to compare with the tile by eye. */
    fun light(h: FloatArray, side: Int, dx: Double, dy: Double, lit: Double, flat: Double): FloatArray {
        val re = DoubleArray(side * side) { h[it].toDouble() }
        val im = DoubleArray(side * side)
        fft2(re, im, side, false)
        for (ky in 0 until side) {
            val wy = 2 * Math.PI * (if (ky <= side / 2) ky else ky - side) / side
            for (kx in 0 until side) {
                val wx = 2 * Math.PI * (if (kx <= side / 2) kx else kx - side) / side
                val i = ky * side + kx
                val phase = wx * dx + wy * dy
                val gr = lit * (1 - Math.cos(phase)) + flat
                val gi = lit * Math.sin(phase)
                val mr = re[i]
                val mi = im[i]
                re[i] = gr * mr - gi * mi
                im[i] = gr * mi + gi * mr
            }
        }
        fft2(re, im, side, true)
        return standardized(re)
    }

    private fun standardized(v: DoubleArray): FloatArray {
        var mean = 0.0
        for (x in v) mean += x
        mean /= v.size
        var spread = 0.0
        for (x in v) spread += (x - mean) * (x - mean)
        spread = Math.sqrt(spread / v.size).takeIf { it > 0 } ?: 1.0
        return FloatArray(v.size) { ((v[it] - mean) / spread).toFloat() }
    }

    /** A 2-D FFT in place over rows then columns (`inverse` scales by 1 / n²). */
    private fun fft2(re: DoubleArray, im: DoubleArray, side: Int, inverse: Boolean) {
        val rr = DoubleArray(side)
        val ri = DoubleArray(side)
        for (y in 0 until side) {
            for (x in 0 until side) { rr[x] = re[y * side + x]; ri[x] = im[y * side + x] }
            fft(rr, ri, inverse)
            for (x in 0 until side) { re[y * side + x] = rr[x]; im[y * side + x] = ri[x] }
        }
        for (x in 0 until side) {
            for (y in 0 until side) { rr[y] = re[y * side + x]; ri[y] = im[y * side + x] }
            fft(rr, ri, inverse)
            for (y in 0 until side) { re[y * side + x] = rr[y]; im[y * side + x] = ri[y] }
        }
        if (inverse) {
            val n = (side * side).toDouble()
            for (i in re.indices) { re[i] /= n; im[i] /= n }
        }
    }

    /** An iterative radix-2 FFT of one row, in place. */
    private fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val angle = 2 * Math.PI / len * (if (inverse) 1 else -1)
            val wr = Math.cos(angle)
            val wi = Math.sin(angle)
            var i = 0
            while (i < n) {
                var cr = 1.0
                var ci = 0.0
                for (k in 0 until len / 2) {
                    val ar = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val ai = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k + len / 2] = re[i + k] - ar
                    im[i + k + len / 2] = im[i + k] - ai
                    re[i + k] += ar
                    im[i + k] += ai
                    val nr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
