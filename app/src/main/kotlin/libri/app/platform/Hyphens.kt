package libri.app.platform

import android.graphics.Paint
import android.graphics.text.LineBreaker
import android.graphics.text.MeasuredText
import libri.engine.text.Hyphenator
import libri.engine.text.RomanianSyllables
import libri.engine.util.IntList
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Hyphenation from the phone's own patterns, with none shipped (Romanian, which Android has none for, from Libri's own
 * syllable rules, RomanianSyllables): LineBreaker breaks the word at a width too narrow for it,
 * with hyphenation on and the word's language set, and each next width ends just short of the point found before, giving
 * the next one down; a break with no hyphen ends it. Cached per word and language. Called from several layout threads:
 * the cache is shared, the paint and the breaker are each thread's own.
 */
class Hyphens : Hyphenator {
    private val cache = ConcurrentHashMap<String, IntArray>()

    /**
     * Words asked for so far, those not found in the cache, and the time finding those took (ns): an opening's line in
     * Timings says what its share of them cost, to tell whether keeping a book's points would pay.
     */
    val asked = AtomicLong()
    val fresh = AtomicLong()
    val freshNanos = AtomicLong()
    private val locales = ConcurrentHashMap<String, Locale>()
    private val tools = ThreadLocal.withInitial { Tools() }

    private class Tools {
        val paint = Paint().apply { textSize = SIZE }
        val breaker: LineBreaker = LineBreaker.Builder()
            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(LineBreaker.HYPHENATION_FREQUENCY_FULL)
            .build()
        val width = LineBreaker.ParagraphConstraints()
        var hyphen = 0f
        var hyphenFor: Locale? = null
    }

    override fun points(text: CharArray, start: Int, end: Int, language: String, into: IntList) {
        if (end - start < 2) return
        val word = String(text, start, end - start)
        // Held to a size, or it would keep every word of every book read for the life of the app. Past it, it starts again.
        if (cache.size > MOST_WORDS) cache.clear()
        asked.incrementAndGet()
        // Romanian from Libri's own syllable rules: Android ships no patterns for it.
        val found = cache.getOrPut("$language|$word") {
            val t0 = System.nanoTime()
            val points = if (language.lowercase().let { it == "ro" || it.startsWith("ro-") || it.startsWith("ro_") }) RomanianSyllables.points(word) else find(word, language)
            fresh.incrementAndGet()
            freshNanos.addAndGet(System.nanoTime() - t0)
            points
        }
        for (p in found) into.add(p)
    }

    private fun find(word: String, language: String): IntArray {
        val t = tools.get()!!
        val locale = locales.getOrPut(language) { if (language.isEmpty()) Locale.getDefault() else Locale.forLanguageTag(language) }
        t.paint.textLocale = locale
        if (t.hyphenFor != locale) { t.hyphen = t.paint.measureText("-"); t.hyphenFor = locale }
        val chars = word.toCharArray()
        val n = chars.size
        return try {
            val measured = MeasuredText.Builder(chars)
                .appendStyleRun(t.paint, n, false)
                .setComputeHyphenation(MeasuredText.Builder.HYPHENATION_MODE_NORMAL)
                .build()
            var limit = measured.getWidth(0, n)
            val points = ArrayList<Int>()
            while (points.size < n) {
                t.width.width = limit - HAIR
                val result = t.breaker.computeLineBreaks(measured, t.width, 0)
                if (result.lineCount < 2) break
                val at = result.getLineBreakOffset(0)
                if (at <= 0 || at >= n || result.getEndLineHyphenEdit(0) == Paint.END_HYPHEN_EDIT_NO_EDIT) break
                if (points.isNotEmpty() && at >= points.last()) break
                points.add(at)
                limit = measured.getWidth(0, at) + t.hyphen
            }
            IntArray(points.size) { points[points.size - 1 - it] }
        } catch (e: RuntimeException) {
            NONE
        }
    }

    private companion object {
        /** The text size the breaks are measured at: large, so widths are fine-grained. */
        const val SIZE = 100f
        /** How far under a width the next try goes, in px at [SIZE]. */
        const val HAIR = 0.01f
        val NONE = IntArray(0)
        /** The words whose breaks are kept, some hundreds of chapters' long words. */
        const val MOST_WORDS = 50_000
    }
}
