package libri.core

import libri.core.sync.Features
import libri.core.sync.Laying
import libri.core.sync.SyncParallel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * The voice trial's port_check (docs/sync/reference/port_check.py, its expected
 * output in port_check.txt): the features and one laying-over on a sound made in code, a row of tones.
 */
class SyncPortTest {
    /** Syllables k0 until k1 at `tempo`, made exactly as port_check.py's sound(). */
    private fun sound(k0: Int, k1: Int, tempo: Double, other: Boolean = false): ShortArray {
        val out = ArrayList<Short>()
        for (k in k0 until k1) {
            val f = 150 + 37 * ((if (other) 11 * k + 5 else 7 * k) % 23)
            val n = Math.rint(16000 * (0.12 + 0.02 * (((if (other) 3 else 5) * k) % 7)) / tempo).toInt()
            val w = 2 * PI * f / 16000
            for (i in 0 until n) {
                val x = i.toDouble()
                out += Math.rint(6000 * sin(PI * x / n) * (sin(w * x) + 0.5 * sin(2 * w * x) + 0.25 * sin(3 * w * x))).toInt().toShort()
            }
            val silence = Math.rint(16000 * (0.04 + (if (k % 9 == 8) 0.4 else 0.0)) / tempo).toInt()
            repeat(silence) { out += 0 }
        }
        return out.toShortArray()
    }

    private fun mfcc(x: ShortArray) = Features.feats(Features.energies(x, Features.bank(1.0)))

    @Test fun matchesTheReferencesFeaturesAndLaying() {
        val a = sound(0, 200, 1.0)
        val q = sound(60, 140, 1.15)
        val r = mfcc(a)
        val w = mfcc(q)
        assertEquals(843840, a.size)
        assertEquals(2635, r.n)
        assertEquals(295834, q.size)
        assertEquals(922, w.n)
        val laid = Laying().lay(w, r)
        assertEquals(0.232, laid.fit, 0.02)
        val path = laid.path
        assertEquals(777.0, path[0].toDouble(), 2.0)
        assertEquals(1307.0, path[path.size / 2].toDouble(), 2.0)
        assertEquals(1836.0, path[path.size - 1].toDouble(), 2.0)
        val frame60 = doubleArrayOf(18.753, 6.489, -30.301, 0.824, -6.175, -19.850, 1.480, 9.228, 16.487)
        for (k in 0 until 9) assertEquals("frame 60, number $k", frame60[k], r.v[60 * 9 + k].toDouble(), 0.02)
        val far = mfcc(sound(60, 140, 1.15, other = true))
        assertEquals(2.721, Laying().lay(far, r).fit, 0.02)
    }

    /**
     * A sound's band energies by the six band numbers at once, each frame transformed once for them all, are bit for bit
     * those by each band number alone: pairing makes a sentence's six sets of features so.
     */
    @Test fun everyBandNumberFromOneTransform() {
        val x = sound(60, 140, 1.15)
        val banks = listOf(1.0, 1.1, 0.9, 1.2, 1.3, 0.8).map { Features.bank(it) }
        val together = Features.energies(x, banks)
        assertEquals(6, together.size)
        for ((k, bank) in banks.withIndex()) {
            val alone = Features.energies(x, bank)
            assertEquals(922, alone.n)
            assertEquals(alone.n, together[k].n)
            assertTrue("band number $k", alone.v.map { it.toRawBits() } == together[k].v.map { it.toRawBits() })
        }
        assertTrue("fewer than a frame gives none", Features.energies(ShortArray(799), banks).all { it.n == 0 })
    }

    /** The model in front of the laying: port_check.txt's THE MODEL, side by side and one by one the same bits. */
    @Test fun matchesTheReferencesModel() {
        val net = MadeNet.net()
        assertEquals(80393, net.weights)
        val e = Features.energies(sound(0, 200, 1.0), Features.bank(1.0))
        val m = net.through(e)
        assertEquals(2635, m.n)
        assertEquals(9, m.d)
        fun row(name: String, want: DoubleArray, got: (Int) -> Double) { for (k in 0 until 9) assertEquals("$name, number $k", want[k], got(k), 0.0001) }
        row("frame 0", doubleArrayOf(-0.30700, 20.96476, 28.26445, 11.79607, 5.36382, -4.05602, -6.46691, -4.16078, 2.71107)) { m.v[it].toDouble() }
        row("frame 60", doubleArrayOf(1.01137, 1.53521, -17.71393, 3.24490, -1.23666, -18.41215, 0.33960, 8.11020, 18.07585)) { m.v[60 * 9 + it].toDouble() }
        row("the last frame", doubleArrayOf(0.09734, -3.48524, -9.39055, 3.52754, -2.06218, -5.52967, 4.36188, 4.91350, 15.39130)) { m.v[(m.n - 1) * 9 + it].toDouble() }
        row("the mean", doubleArrayOf(0.01648, -0.02046, -0.03967, -0.00253, 0.02791, -0.00336, -0.00363, -0.00141, 0.01918)) { k -> (0 until m.n).sumOf { m.v[it * 9 + k].toDouble() } / m.n }
        row("the root mean square", doubleArrayOf(0.89861, 12.77202, 11.31939, 5.55414, 4.97869, 8.27915, 6.46063, 6.85074, 10.06128)) { k ->
            sqrt((0 until m.n).sumOf { val x = m.v[it * 9 + k].toDouble(); x * x } / m.n)
        }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val side = net.through(e, SyncParallel { count, task -> (0 until count).map { i -> pool.submit { task(i) } }.forEach { it.get() } })
        pool.shutdown()
        assertTrue("side by side the same", m.v.map { it.toRawBits() } == side.v.map { it.toRawBits() })
        assertEquals("no frame, none out", 0, net.through(Features.energies(ShortArray(10), Features.bank(1.0))).n)
    }

    /** The app's own weights, read from its resources: port_check.txt's THE MODEL THAT SHIPS. */
    @Test fun theModelThatShipsIsTheReferences() {
        val net = libri.core.sync.Net.SHIPPED
        assertEquals(80393, net.weights)
        val m = net.through(Features.energies(sound(0, 200, 1.0), Features.bank(1.0)))
        assertEquals(2635, m.n)
        fun row(name: String, want: DoubleArray, got: (Int) -> Double) { for (k in 0 until 9) assertEquals("$name, number $k", want[k], got(k), 0.0001) }
        row("frame 0", doubleArrayOf(-0.03028, -0.28052, 1.47575, 0.71745, 0.11908, 0.59027, -0.44767, -0.81805, 0.16220)) { m.v[it].toDouble() }
        row("frame 60", doubleArrayOf(0.12867, 0.58315, -0.73328, 0.24634, 0.34496, -1.39608, 0.15458, 0.61793, 0.20060)) { m.v[60 * 9 + it].toDouble() }
        row("the last frame", doubleArrayOf(-0.33866, 0.07914, -0.41771, 0.21403, 0.11445, -0.41219, 0.43603, 0.12373, 0.04980)) { m.v[(m.n - 1) * 9 + it].toDouble() }
        row("the root mean square", doubleArrayOf(0.46074, 0.48726, 0.67566, 0.44403, 0.34039, 0.41538, 0.37759, 0.41331, 0.62918)) { k ->
            sqrt((0 until m.n).sumOf { val x = m.v[it * 9 + k].toDouble(); x * x } / m.n)
        }
    }

    /** A file that is no model, a model cut short or one with a byte too many is refused, never half read. */
    @Test fun aModelNotWholeIsRefused() {
        val whole = MadeNet.bytes()
        assertEquals(323044, whole.size)
        val other = whole.copyOf().also { it[4 + 4 + 4 * 4] = 5 }
        for ((name, b) in listOf("empty" to ByteArray(0), "not one" to ByteArray(400) { 7 }, "cut short" to whole.copyOf(whole.size - 4), "cut in its head" to whole.copyOf(10),
            "too long" to whole.copyOf(whole.size + 4), "another input" to other)) {
            val failed = try { libri.core.sync.Net.read(b.inputStream()); false } catch (e: java.io.IOException) { true }
            assertTrue(name, failed)
        }
    }
}
