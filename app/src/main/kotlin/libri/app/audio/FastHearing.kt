package libri.app.audio

import libri.core.sync.SyncParallel
import libri.core.sync.beads.Hearing
import libri.core.sync.beads.HearingLoops
import libri.core.sync.beads.PlainHearing
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** The hearing's inner loops in this project's own C (cpp/hearing.c): the scores of [PlainHearing], several times sooner. */
object FastHearing : HearingLoops {
    external override fun bands(x: ShortArray, a: Int, b: Int, weights: FloatArray, from: IntArray, to: IntArray, out: FloatArray)
    external override fun even(e: FloatArray, n: Int, band: Int, floor: Double, round: Int)
    external override fun model(g: FloatArray, n: Int, from: Int, a: Int, b: Int, model: FloatArray, sizes: IntArray, out: ByteArray)

    /** These where the library loads and hears a small made sound as the plain ones do, to a step of a score; else the plain ones. */
    val orPlain: HearingLoops by lazy {
        try { System.loadLibrary("beads"); if (agrees()) this else PlainHearing } catch (e: UnsatisfiedLinkError) { PlainHearing }
    }

    /** Both on three seconds of tones and hiss that come and go, and of nothing. */
    private fun agrees(): Boolean {
        val made = Random(1)
        val x = ShortArray(48_000) { i ->
            val on = if (i / 4000 % 3 == 0) 0.0 else 1.0
            (on * (5000 * sin(2 * PI * (200 + i / 100) * i / 16_000) + 2000 * made.nextGaussian())).toInt().toShort()
        }
        val alone = SyncParallel { n, task -> for (i in 0 until n) task(i) }
        val count = Hearing.framesOf(x.size.toLong())
        fun of(loops: HearingLoops) = Hearing.SHIPPED.scores(x, 0, count, alone, loops)
        val plain = of(PlainHearing)
        return of(this).withIndex().all { (i, b) -> abs((b.toInt() and Hearing.ONE) - (plain[i].toInt() and Hearing.ONE)) <= 1 }
    }
}
