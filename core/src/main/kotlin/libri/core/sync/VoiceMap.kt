package libri.core.sync

import kotlin.math.abs

/** A fit through the voice map under this is believed (phone_search MAP_BAR: the bar trial's 2.715, less 0.07). */
const val SYNC_MAP_BAR = 2.645

/** The ridge toward no change, times the frames paired (MAP_L). */
const val SYNC_MAP_L = 0.3

/** Fewer frames paired than this, and no voice map is learned (MAP_PAIRED). */
const val SYNC_MAP_PAIRED = 200

/**
 * The voice map (phone_search's voice_map): a 9 by 9 map from an audiobook's numbers to the phone voice's, learned
 * along pairing's first place's laying so every later laying meets the narrator half way. Ridge regression toward no
 * change. 81 numbers, row by row: a frame's normalized numbers, a row, times the map.
 */
object VoiceMap {
    /**
     * Learned from window `q` laid over the reading `r` along `path`, over the frames neither calls quiet; null from
     * fewer than [SYNC_MAP_PAIRED].
     */
    fun learn(q: Frames, r: Frames, path: IntArray): FloatArray? {
        val d = q.d
        val qq = Features.quiet(q)
        val rq = Features.quiet(r)
        val qn = Features.norm(q)
        val rn = Features.norm(r)
        val a = DoubleArray(d * d)
        val b = DoubleArray(d * d)
        var n = 0
        for (i in 0 until q.n) {
            val j = path[i]
            if (j < 0 || qq[i] || rq[j]) continue
            n++
            for (u in 0 until d) {
                val x = qn.v[i * d + u].toDouble()
                for (w in 0 until d) {
                    a[u * d + w] += x * qn.v[i * d + w]
                    b[u * d + w] += x * rn.v[j * d + w]
                }
            }
        }
        if (n < SYNC_MAP_PAIRED) return null
        val lam = SYNC_MAP_L * n
        for (u in 0 until d) { a[u * d + u] += lam; b[u * d + u] += lam }
        val m = solve(a, b, d)
        return FloatArray(d * d) { m[it].toFloat() }
    }

    fun apply(f: Frames, map: FloatArray): Frames {
        val d = f.d
        val out = FloatArray(f.v.size)
        for (i in 0 until f.n) {
            for (w in 0 until d) {
                var s = 0.0
                for (u in 0 until d) s += f.v[i * d + u].toDouble() * map[u * d + w]
                out[i * d + w] = s.toFloat()
            }
        }
        return Frames(f.n, d, out)
    }

    /**
     * X with A X = B, `d` by `d` row by row (numpy's linalg.solve), by Gaussian elimination with partial pivoting. A is
     * the normal equations plus the ridge, never singular.
     */
    fun solve(a: DoubleArray, b: DoubleArray, d: Int): DoubleArray {
        val m = a.copyOf()
        val x = b.copyOf()
        for (col in 0 until d) {
            var p = col
            for (row in col + 1 until d) if (abs(m[row * d + col]) > abs(m[p * d + col])) p = row
            if (p != col) for (k in 0 until d) {
                val t = m[col * d + k]; m[col * d + k] = m[p * d + k]; m[p * d + k] = t
                val u = x[col * d + k]; x[col * d + k] = x[p * d + k]; x[p * d + k] = u
            }
            val pivot = m[col * d + col]
            for (row in col + 1 until d) {
                val f = m[row * d + col] / pivot
                if (f == 0.0) continue
                for (k in col until d) m[row * d + k] -= f * m[col * d + k]
                for (k in 0 until d) x[row * d + k] -= f * x[col * d + k]
            }
        }
        for (col in d - 1 downTo 0) {
            for (k in 0 until d) {
                var s = x[col * d + k]
                for (j in col + 1 until d) s -= m[col * d + j] * x[j * d + k]
                x[col * d + k] = s / m[col * d + col]
            }
        }
        return x
    }
}
