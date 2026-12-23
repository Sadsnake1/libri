package libri.app.audio

import android.os.SystemClock
import libri.app.kit.Strings
import libri.app.shell.App
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.sync.Pairing
import libri.core.sync.Timeline
import libri.core.sync.beads.BeadMap
import libri.core.sync.beads.Letters
import libri.core.sync.beads.Spoken
import libri.engine.place.Place

/** A jump between a paired book and audiobook, either way: searched with a voice (SyncJump) or looked up (MapJump). */
interface Jump {
    sealed class Outcome {
        /**
         * The audiobook at file `index`, `ms` into it; `beside`: near the place asked, not on it ("About here"), `awayS`
         * seconds from where the pair guessed it (negative: before).
         */
        class ToAudio(val index: Int, val ms: Long, val beside: Boolean = false, val awayS: Double = 0.0) : Outcome()
        /**
         * The book at the sentence heard: where it begins, and the whole of it as a range (outlined as it arrives); with
         * `beside`, a sentence heard near the second asked, `awayS` from it, not outlined (null).
         */
        class ToBook(val cfi: String, val sentence: String?, val beside: Boolean = false, val awayS: Double = 0.0) : Outcome()
        object NotFound : Outcome()
        /** The book, the audiobook or the voice is not as it was matched: pair them again. */
        object MatchAgain : Outcome()
        /** No offline voice for the book's language on the phone now. */
        object NoVoice : Outcome()
    }

    fun toAudio(place: Place, selection: Boolean): Outcome
    /** From file `index` of the audiobook, `ms` into it. */
    fun toBook(index: Int, ms: Long): Outcome
    fun stop()
}

/** A pair's map with its book's text: what the jumps and the page that follows the voice look up. Sync thread; closed when done with. */
class MapText(private val app: App, private val pair: Pairing, private val opened: BeadMap, private val text: SyncBook, audio: AudiobookRecord) {
    private val letters = Letters.of(pair.language)
    /** Whether it is this pairing's: another of the same book has its own map and its own audiobook. */
    fun serves(other: Pairing): Boolean = other.made == pair.made && other.audioId == pair.audioId
    /** The audiobook's files as long as they were matched: every second of the map counts by it. */
    val timeline = Timeline(audio.tracks.map { it.durationMs })

    /** The pair's map as it is now: one made from part of the sound grows as the rest is heard (Filling). */
    val map: BeadMap get() = app.sync.maps.ready(pair) ?: opened

    /** The last section asked for is kept: each place looked up would read its file and cut its sentences anew. Sync thread. */
    fun spoken(c: Int): Spoken? {
        if (c !in 0 until text.sections) return null
        val s = last?.takeIf { it.first == c }?.second ?: text.spoken(c, letters).also { last = c to it }
        return s.takeIf { it.sentences.size == map.sentencesOf(c) }
    }
    private var last: Pair<Int, Spoken>? = null

    /**
     * Where the reading of the book goes on from `place`: the sentence there (`exact`), or the first that begins there or
     * after it, looked for in the next sections too. Null when the audiobook has nothing near it. Its sound is heard for it
     * when it is not yet: some seconds, which `cancelled` ends.
     */
    fun startAt(place: Place, exact: Boolean, cancelled: () -> Boolean): BeadMap.Start? {
        var c = place.chapter
        while (c < minOf(text.sections, place.chapter + SECTIONS_ON)) {
            val s = spoken(c) ?: return null
            val k = if (c > place.chapter) (if (s.sentences.isEmpty()) -1 else 0) else if (exact) s.at(place) else s.from(place)
            if (k >= 0) return start(map.sentence(c, k), cancelled)
            c++
        }
        return null
    }

    private fun start(sentence: Int, cancelled: () -> Boolean): BeadMap.Start? {
        val known = map.start(sentence)
        if (map.whole || known != null && !known.beside) return known
        return app.sync.filling.start(pair, sentence, cancelled) ?: map.start(sentence)
    }

    /** What is read nearest `second`, within `within` of it, and how far that is; heard for it when it is not yet. */
    fun near(second: Double, within: Double, cancelled: () -> Boolean): Pair<BeadMap.Reading, Double>? {
        if (!map.whole && map.at(second) == null) app.sync.filling.hear(pair, second, cancelled)
        return map.near(second, within)
    }

    /** The voice is at `second`: the sound after it is heard ahead of it. */
    fun voiceAt(second: Double) { if (!map.whole) app.sync.filling.towards(pair, second) }

    fun close() = text.close()
    fun cfi(place: Place) = text.cfi(place)
    fun range(from: Place, to: Place) = text.range(from, to)

    companion object {
        private const val SECTIONS_ON = 6

        /**
         * Opened when the pair's files are the ones matched and its map is there, or can be made again from what was heard for
         * it, some seconds that `cancelled` ends; null: match again, and `why` is told what it was.
         */
        fun open(app: App, pair: Pairing, book: BookRecord, audio: AudiobookRecord, cancelled: () -> Boolean = { false }, why: (Loose) -> Unit): MapText? {
            if (!app.sync.matched(pair, book)) { why(Loose.BOOK); return null }
            val matched = app.sync.matched(pair, audio)
            if (matched == null) { why(Loose.AUDIO); return null }
            val map = app.sync.maps.of(pair) ?: app.sync.filling.again(pair, cancelled)
            if (map == null) { why(if (app.sync.maps.kept(pair)) Loose.OTHER_MAP else Loose.NO_MAP); return null }
            val text = SyncBook.open(app, book)
            if (text == null) { why(Loose.UNREAD); return null }
            if (text.sections != pair.sections.size) { text.close(); why(Loose.SECTIONS); return null }
            return MapText(app, pair, map, text, matched)
        }
    }
}

/** A jump of a pair matched by the sound: looked up in its map, nothing voiced. Each goes to the Sync log. */
class MapJump(private val app: App, private val pair: Pairing, private val book: BookRecord, private val audio: AudiobookRecord) : Jump {
    @Volatile private var stopped = false
    override fun stop() { stopped = true }

    override fun toAudio(place: Place, selection: Boolean) = looked(Strings.SyncLog.SYNC_TO_AUDIO) { toAudio(it, place, selection) }

    private fun toAudio(t: MapText, place: Place, selection: Boolean): Jump.Outcome? {
        val start = t.startAt(place, selection) { stopped } ?: return null
        val at = t.timeline.at((start.second * 1000).toLong())
        return Jump.Outcome.ToAudio(at.index, at.ms, start.beside, start.awayS)
    }

    override fun toBook(index: Int, ms: Long) = looked(Strings.SyncLog.SYNC_TO_BOOK) { text ->
        val (reading, away) = text.near(text.timeline.secondOf(index, ms), WITHIN_S) { stopped } ?: return@looked null
        val (c, k) = text.map.placeOf(reading.sentence)
        val s = text.spoken(c)?.sentences?.getOrNull(k) ?: return@looked null
        Jump.Outcome.ToBook(text.cfi(s.from), if (away == 0.0) text.range(s.from, s.to) else null, away != 0.0, away)
    }

    private fun looked(way: String, jump: (MapText) -> Jump.Outcome?): Jump.Outcome {
        val started = SystemClock.elapsedRealtime()
        var note = ""
        val outcome = try {
            val t = MapText.open(app, pair, book, audio, { stopped }) { note = Strings.SyncLog.syncLoose(it) }
            if (t == null) Jump.Outcome.MatchAgain
            else try { jump(t) ?: Jump.Outcome.NotFound } finally { t.close() }
        } catch (e: Exception) {
            note = Strings.SyncLog.syncFailed(e.javaClass.simpleName, e.message ?: "")
            Jump.Outcome.NotFound
        }
        app.sync.log.add(SyncLog.Entry(way = way, found = outcome is Jump.Outcome.ToAudio || outcome is Jump.Outcome.ToBook, fit = Double.NaN,
            wide = Strings.SyncLog.SYNC_LOOKED_UP, voiceMinutes = 0.0, voiceS = 0.0, decodingS = 0.0, layingS = 0.0,
            allS = (SystemClock.elapsedRealtime() - started) / 1000.0, note = note))
        return outcome
    }

    private companion object {
        /** In music or credits, what is read within this many seconds is gone to: "About here". */
        const val WITHIN_S = 90.0
    }
}
