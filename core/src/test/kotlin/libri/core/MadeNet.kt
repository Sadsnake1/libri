package libri.core

import libri.core.sync.Features
import libri.core.sync.Net
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

/**
 * The model of the reference's model_check.py, made in code and written as net.py's file: the real one's sizes, today's nine
 * numbers of a frame's log bands averaged over nine frames, and a little of everything else. It says nothing of how well
 * the real one hears, only that every number goes where it should.
 */
internal object MadeNet {
    private val sizes = intArrayOf(Features.NMEL * (2 * Net.CTX + 1), 256, 128, 9)

    private fun h(i: Long): Long {
        val mask = 0xFFFFFFFFL
        var x = (i * 2654435761L) and mask
        x = x xor (x ushr 15)
        x = (x * 2246822519L) and mask
        return x xor (x ushr 13)
    }

    private fun u(n: Long) = (h(n) % 65536) / 65536.0

    fun bytes(): ByteArray {
        val weights = (1 until sizes.size).sumOf { (sizes[it - 1] + 1) * sizes[it] }
        val b = ByteBuffer.allocate(4 + 4 * (1 + sizes.size + 2) + 4 * (2 * sizes[0] + weights)).order(ByteOrder.LITTLE_ENDIAN)
        b.put("LNET".toByteArray(Charsets.US_ASCII)).putInt(sizes.size)
        for (s in sizes) b.putInt(s)
        b.putInt(Net.CTX).putInt(Net.MEAN_F)
        repeat(sizes[0]) { b.putFloat(0f) }
        repeat(sizes[0]) { b.putFloat(1f) }
        for (l in 1 until sizes.size) {
            for (o in 0 until sizes[l]) for (i in 0 until sizes[l - 1]) b.putFloat((own(l, i, o) + 0.002 * (u(50000000L * l + 1000L * o + i) - 0.5)).toFloat())
            for (o in 0 until sizes[l]) b.putFloat((0.02 * (u(50000000L * l + 1000L * o + 999) - 0.5)).toFloat())
        }
        return b.array()
    }

    /** The weight from input i to output o of layer l that makes today's numbers. */
    private fun own(l: Int, i: Int, o: Int): Double = when (l) {
        1 -> if (o >= 18) 0.0 else {
            val d = i / Features.NMEL - Net.CTX
            val m = o / 2
            val c = if (m == 0) 1 / 20.0 else cos(PI * m * (2 * (i % Features.NMEL) + 1) / 40.0)
            (if (o % 2 == 0) 1 else -1) * (5 - abs(d)) / 25.0 * c
        }
        2 -> if (i == o && o < 18) 1.0 else 0.0
        else -> if (i == 2 * o) 1.0 else if (i == 2 * o + 1) -1.0 else 0.0
    }

    fun net(): Net = Net.read(bytes().inputStream())
}
