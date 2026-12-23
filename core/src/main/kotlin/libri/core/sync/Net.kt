package libri.core.sync

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ln

/**
 * The model in front of the laying (docs/sync/READ-ALONG.md; the reference's model/net.py): twenty band energies a frame in,
 * nine numbers a frame out. A frame is seen with the [CTX] frames each side of it, as log energies with the mean of the
 * [MEAN_F] frames round it taken off each band, then goes through layers of plain sums; between layers what is under 0 is 0.
 * The audiobook's sound and the phone's voice both pass through it. Any thread, and several at once.
 */
class Net private constructor(private val mean: FloatArray, private val scale: FloatArray, private val layers: List<Layer>) {

    /** `w` holds one unbroken row of outputs for each input, so an input that is 0 (half of them, past the first) costs nothing. */
    private class Layer(val ins: Int, val outs: Int, val w: FloatArray, val add: FloatArray)

    val weights: Int = layers.sumOf { it.w.size + it.add.size }

    /** A stretch's band energies to its nine numbers a frame, by itself: its own mean, its own ends. */
    fun through(e: Frames, parallel: SyncParallel = SyncParallel.ONE_BY_ONE): Frames {
        require(e.d == Features.NMEL)
        val out = FloatArray(e.n * Features.NCEP)
        if (e.n == 0) return Frames(0, Features.NCEP, out)
        val lm = leveled(e)
        val blocks = (e.n + BLOCK - 1) / BLOCK
        parallel.run(blocks) { k -> run(lm, e.n, k * BLOCK, minOf(e.n, (k + 1) * BLOCK), out) }
        return Frames(e.n, Features.NCEP, out)
    }

    /** Frames `from` until `to` through the layers, into their rows of `out`. */
    private fun run(lm: FloatArray, n: Int, from: Int, to: Int, out: FloatArray) {
        val rows = Array(layers.size + 1) { FloatArray(if (it == 0) mean.size else layers[it - 1].outs) }
        for (f in from until to) {
            val x = rows[0]
            var at = 0
            for (d in -CTX..CTX) {
                // The first frame and the last stand for what is past the ends.
                val row = (f + d).coerceIn(0, n - 1) * Features.NMEL
                for (b in 0 until Features.NMEL) { x[at] = (lm[row + b] - mean[at]) * scale[at]; at++ }
            }
            for (l in layers.indices) {
                val y = rows[l + 1]
                pass(layers[l], rows[l], y)
                if (l < layers.size - 1) for (o in y.indices) if (y[o] < 0f) y[o] = 0f
            }
            rows[layers.size].copyInto(out, f * Features.NCEP)
        }
    }

    private fun pass(l: Layer, x: FloatArray, y: FloatArray) {
        l.add.copyInto(y)
        val w = l.w
        val outs = l.outs
        for (i in 0 until l.ins) {
            val v = x[i]
            if (v == 0f) continue
            val row = i * outs
            for (o in 0 until outs) y[o] += v * w[row + o]
        }
    }

    companion object {
        /** Frames seen each side of a frame. */
        const val CTX = 4
        /** Frames a band's mean is taken over: half a minute. */
        const val MEAN_F = 1500
        /** Frames one task of [through] takes. */
        private const val BLOCK = 500

        /** Log energies, the floor a thousandth of the energy round a frame, the mean round it taken off (net.py leveled). */
        private fun leveled(e: Frames): FloatArray {
            val n = e.n
            val bands = Features.NMEL
            val round = slide(DoubleArray(n) { f -> var s = 0.0; for (b in 0 until bands) s += e.v[f * bands + b]; s / bands }, n, 1)
            val lm = DoubleArray(n * bands)
            for (f in 0 until n) { val floor = 1e-3 + Features.FLOOR * round[f]; for (b in 0 until bands) lm[f * bands + b] = ln(e.v[f * bands + b] + floor) }
            val mean = slide(lm, n, bands)
            return FloatArray(lm.size) { (lm[it] - mean[it]).toFloat() }
        }

        /** Each row's mean over the [MEAN_F] rows round it, fewer at the ends (net.py slide). */
        private fun slide(a: DoubleArray, n: Int, d: Int): DoubleArray {
            val out = DoubleArray(a.size)
            for (k in 0 until d) {
                val sum = DoubleArray(n + 1)
                for (f in 0 until n) sum[f + 1] = sum[f] + a[f * d + k]
                for (f in 0 until n) {
                    val lo = maxOf(0, f - MEAN_F / 2)
                    val hi = minOf(n, f + MEAN_F / 2)
                    out[f * d + k] = (sum[hi] - sum[lo]) / (hi - lo)
                }
            }
            return out
        }

        /**
         * The model that ships, learned from open recordings alone (docs/sync/READ-ALONG.md, "The model that ships"); its bar
         * is [SYNC_MODEL_BAR]. Read once, at the first pairing or jump (a third of a megabyte).
         */
        val SHIPPED: Net by lazy {
            (Net::class.java.getResourceAsStream("/libri/core/sync/sync-model.bin") ?: throw IOException("the sync's model is not in the app")).use { read(it) }
        }

        /** The model written by net.py's save (its format is told there). Raises [IOException] when it is not one, or cut short. */
        fun read(from: InputStream): Net {
            val all = ByteArrayOutputStream().also { from.copyTo(it) }.toByteArray()
            val b = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN)
            if (all.size < 8 || String(all, 0, 4, Charsets.US_ASCII) != "LNET") throw IOException("not a model")
            b.position(4)
            val count = b.getInt()
            if (count !in 2..8 || b.remaining() < 4 * (count + 2)) throw IOException("not a model")
            val sizes = IntArray(count) { b.getInt() }
            if (sizes.first() != Features.NMEL * (2 * CTX + 1) || sizes.last() != Features.NCEP || sizes.any { it !in 1..4096 }) throw IOException("a model of another shape")
            if (b.getInt() != CTX || b.getInt() != MEAN_F) throw IOException("a model made for another input")
            var need = 2L * sizes.first()
            for (l in 1 until count) need += (sizes[l - 1] + 1L) * sizes[l]
            if (b.remaining().toLong() != 4 * need) throw IOException("a model cut short")
            fun floats(n: Int) = FloatArray(n) { b.getFloat() }
            val mean = floats(sizes.first())
            val scale = floats(sizes.first())
            val layers = (1 until count).map { l ->
                val ins = sizes[l - 1]
                val outs = sizes[l]
                val w = FloatArray(ins * outs)
                for (o in 0 until outs) for (i in 0 until ins) w[i * outs + o] = b.getFloat()
                Layer(ins, outs, w, floats(outs))
            }
            return Net(mean, scale, layers)
        }
    }
}
