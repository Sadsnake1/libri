package libri.app.platform

import android.graphics.Paint
import android.graphics.text.LineBreaker
import android.graphics.text.MeasuredText
import android.os.Build
import libri.engine.text.Hyphenator
import libri.engine.text.RomanianSyllables
import libri.engine.util.IntList
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Hyphenation from the phone's own patterns, with none shipped (Romanian, which Android has none for, from Libri's own
 * syllable rules, RomanianSyllables): LineBreaker breaks the word at a width too narrow for it,
 * with hyphenation on and the word's language set, and each next width ends just short of the point found before, giving
 * the next one down; a break with no hyphen ends it. Cached per word and language. Called from several layout threads:
 * the cache is shared, the paint and the breaker are each thread's own.
 */
class Hyphens : Hyphenator {
    private val cache = ConcurrentHashMap<Word, IntArray>()

    /**
     * Words asked for so far, those not found in the cache, and the time finding those took (ns): an opening's line in
     * Timings says what its share of them cost, to tell whether keeping a book's points would pay.
     */
    val asked = AtomicLong()
    val fresh = AtomicLong()
    val freshNanos = AtomicLong()

    /** The words asked for since the last [end], in the order first asked: what a book's reading keeps for its next. */
    private var session = ConcurrentHashMap<Word, Asked>()
    private val sessionCount = AtomicInteger()
    private class Asked(val points: IntArray, val order: Int)

    /** Each thread's word to look up with: set over the text in place, so a lookup makes nothing. */
    private val probes = ThreadLocal.withInitial { Word("", NO_CHARS, 0, 0) }

    /**
     * A book opens: the points kept with its made files from its last reading ([end]'s bytes) go into the cache, so its
     * words need no new breaking (854 new words cost 105 ms of a cold opening on the phone, 2026-12-20). The first
     * [FIRST_WORDS], the first page's, are read here; the rest by `later` on another thread. Points kept on another
     * build of the system (its patterns may differ) are not read. Any thread.
     */
    fun begin(kept: ByteArray?, later: (() -> Unit) -> Unit) {
        if (kept == null) return
        val text = String(kept, Charsets.UTF_8)
        if (!text.startsWith(head)) return
        var at = head.length
        var n = 0
        while (at < text.length && n < FIRST_WORDS) { at = read(text, at); n++ }
        if (at < text.length) later { var i = at; while (i < text.length) i = read(text, i) }
    }

    /** One kept line, "language, tab, word, tab, points by commas", into the cache; where the next line starts. */
    private fun read(text: String, from: Int): Int {
        val end = text.indexOf('\n', from).let { if (it < 0) text.length else it }
        val t1 = text.indexOf('\t', from)
        val t2 = if (t1 in from until end) text.indexOf('\t', t1 + 1) else -1
        if (t1 >= from && t2 > t1 + 1 && t2 < end) {
            val points = IntList()
            var v = -1
            for (i in t2 + 1 until end) {
                val c = text[i]
                if (c == ',') { if (v >= 0) points.add(v); v = -1 } else if (c in '0'..'9') v = (if (v < 0) 0 else v * 10) + (c - '0') else return end + 1
            }
            if (v >= 0) points.add(v)
            val word = Word(text.substring(from, t1), text.toCharArray(t1 + 1, t2), 0, t2 - t1 - 1).hashed()
            cache.putIfAbsent(word, IntArray(points.size) { points[it] })
        }
        return end + 1
    }

    /**
     * The words asked since the last call, with their points, as bytes for the made files of the book that asked them
     * (first asked first, at most [MOST_KEPT]); null when none was. Then a new count begins. Any thread.
     */
    fun end(): ByteArray? {
        val s = session
        session = ConcurrentHashMap()
        sessionCount.set(0)
        if (s.isEmpty()) return null
        val out = StringBuilder(head)
        for ((word, a) in s.entries.sortedBy { it.value.order }) {
            out.append(word.language).append('\t').append(word.chars, word.start, word.length).append('\t')
            a.points.forEachIndexed { i, p -> if (i > 0) out.append(','); out.append(p) }
            out.append('\n')
        }
        return out.toString().toByteArray(Charsets.UTF_8)
    }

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
        // Held to a size, or it would keep every word of every book read for the life of the app. Past it, it starts again.
        if (cache.size > MOST_WORDS) cache.clear()
        asked.incrementAndGet()
        val probe = probes.get()!!
        probe.language = language
        probe.chars = text
        probe.start = start
        probe.length = end - start
        probe.hashed()
        val found = cache[probe] ?: run {
            val word = String(text, start, end - start)
            val t0 = System.nanoTime()
            // Romanian from Libri's own syllable rules: Android ships no patterns for it.
            val points = if (language.lowercase().let { it == "ro" || it.startsWith("ro-") || it.startsWith("ro_") }) RomanianSyllables.points(word) else find(word, language)
            fresh.incrementAndGet()
            freshNanos.addAndGet(System.nanoTime() - t0)
            cache.putIfAbsent(probe.kept(), points) ?: points
        }
        val s = session
        if (!s.containsKey(probe)) {
            val order = sessionCount.getAndIncrement()
            if (order < MOST_KEPT) s.putIfAbsent(probe.kept(), Asked(found, order))
        }
        probe.chars = NO_CHARS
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

    /**
     * A word of a language as a key: its letters' own copy when kept in a map, a view over the text being laid out when
     * looked up with. Its hash is worked out by [hashed], after every change.
     */
    private class Word(var language: String, var chars: CharArray, var start: Int, var length: Int) {
        private var hash = 0

        fun hashed(): Word {
            var h = language.hashCode()
            for (i in start until start + length) h = 31 * h + chars[i].code
            hash = h
            return this
        }

        /** A copy that holds its own letters, to keep. */
        fun kept() = Word(language, chars.copyOfRange(start, start + length), 0, length).also { it.hash = hash }

        override fun hashCode() = hash
        override fun equals(other: Any?): Boolean {
            if (other !is Word || other.hash != hash || other.length != length || other.language != language) return false
            for (i in 0 until length) if (chars[start + i] != other.chars[other.start + i]) return false
            return true
        }
    }

    /** What kept points begin with: their format and the system build whose patterns made them. */
    private val head by lazy { "libri hyphens 1 ${Build.FINGERPRINT}\n" }

    private companion object {
        /** The words read at once when a book opens: some pages' worth (an opening asked for 966). */
        const val FIRST_WORDS = 2_000
        /** The most words a book keeps. */
        const val MOST_KEPT = 30_000
        val NO_CHARS = CharArray(0)
        /** The text size the breaks are measured at: large, so widths are fine-grained. */
        const val SIZE = 100f
        /** How far under a width the next try goes, in px at [SIZE]. */
        const val HAIR = 0.01f
        val NONE = IntArray(0)
        /** The words whose breaks are kept, some hundreds of chapters' long words. */
        const val MOST_WORDS = 50_000
    }
}
