package libri.core.reader

/** What the ink reads of a paper's height (renderHeight). */
object Heights {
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
}
