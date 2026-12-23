package libri.app.audio

import android.os.SystemClock
import libri.app.kit.Strings
import libri.app.platform.AudioDecode
import libri.app.shell.App
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.sync.Pairing
import libri.core.sync.SyncCancelled
import libri.core.sync.Timeline
import libri.core.sync.beads.BeadMap
import libri.core.sync.beads.BeadPath
import libri.core.sync.beads.BeadSearch
import libri.core.sync.beads.Beads
import libri.core.sync.beads.Hearing
import libri.core.sync.beads.Letters
import libri.core.sync.beads.PartSearch
import libri.core.sync.filesKey
import libri.core.sync.readsWholeBook

/**
 * Pairs a book with its audiobook by the sound alone, laid on the book's letters (core's beads); where every sentence is
 * read is kept as a map ([Maps]), so nothing is searched after. No voice of the phone's is asked. Some samples of
 * the sound make the pair (PartSearch), and [Filling] hears the rest after; where the samples do not tell, all of it is heard
 * first. What was heard is kept as it comes ([SoundHeard]): one called off, or ended by Android, has that for nothing, and is
 * judged by the same samples as if there were none; the rest of what was kept is laid by [Filling] too.
 * On the sync thread; [along] hears how far along it is, 0 to 1.
 */
class MapPairing(private val app: App, private val book: BookRecord, private val audio: AudiobookRecord, private val stop: () -> Boolean,
    private val along: (Doing, Float) -> Unit) {
    enum class Doing { BOOK, HEARING, MATCHING }

    sealed class Outcome {
        class Paired(val pairing: Pairing) : Outcome()
        /** A book in another alphabet, or one the general letters' rules could not place: the phone's voice tries it (PairingCard). */
        object OtherLanguage : Outcome()
        object CalledOff : Outcome()
        object PartOfBook : Outcome()
        object NoMatch : Outcome()
        object WentWrong : Outcome()
    }

    private val started = SystemClock.elapsedRealtime()
    private var matchS = 0.0
    private var heard: SoundHeard? = null
    private var search: PartSearch? = null
    /** Once paired from part of the sound, the rest is heard behind the reader's back (Filling), which this ends. */
    private val after = Filling.Stop()
    @Volatile private var handedOver = false

    fun run(): Outcome = try {
        // One at a time: another pair's rest waits till its book is next opened, or listened to.
        app.sync.filling.hold()
        paired()
    } catch (e: SyncCancelled) {
        ended(false, Strings.SyncLog.SYNC_CALLED_OFF); Outcome.CalledOff
    } catch (e: AudioDecode.NoSound) {
        wrong(e.message ?: "")
    } catch (e: OutOfMemoryError) {
        wrong(Strings.SyncLog.SYNC_NO_MEMORY)
    } catch (e: Exception) {
        // What a task on the pool threw arrives wrapped (ExecutionException).
        when (val from = e.cause) {
            is SyncCancelled -> { ended(false, Strings.SyncLog.SYNC_CALLED_OFF); Outcome.CalledOff }
            is OutOfMemoryError -> wrong(Strings.SyncLog.SYNC_NO_MEMORY)
            is AudioDecode.NoSound -> wrong(from.message ?: "")
            else -> if (stop()) { ended(false, Strings.SyncLog.SYNC_CALLED_OFF); Outcome.CalledOff } else wrong(Strings.SyncLog.syncFailed(e.javaClass.simpleName, e.message ?: ""))
        }
    } finally {
        app.sync.filling.letGo()
    }

    private fun wrong(why: String): Outcome { ended(false, why); return Outcome.WentWrong }

    private fun paired(): Outcome {
        along(Doing.BOOK, 0f)
        val text = BookText.read(app, book, stop) ?: return wrong(Strings.SyncLog.SYNC_BOOK_UNREAD)
        if (!text.beads.readable) return Outcome.OtherLanguage
        val record = measured() ?: return wrong(Strings.SyncLog.SYNC_BOOK_UNREAD)
        val timeline = Timeline(record.tracks.map { it.durationMs })
        if (!timeline.whole) return wrong(Strings.SyncLog.syncLengthsUnmeasured(timeline.unknown.map { it + 1 }))
        val seconds = timeline.ms / 1000.0
        val perSecond = text.chars.sumOf { it.toLong() } / seconds
        if (!readsWholeBook(text.chars.sumOf { it.toLong() }, seconds)) { ended(false, Strings.SyncLog.syncPartOfBook(perSecond)); return Outcome.PartOfBook }
        // Kept under the audiobook's key alone: the sound is the same whichever book it is laid on.
        val sound = SoundHeard(app, record, timeline) { if (handedOver) after.now else stop() }
        heard = sound
        try {
            val part = PartSearch(sound.scores, text.beads, app.sync.parallelAll, FastRows.orPlain,
                // The first sample is where the page is: that part will be asked for first.
                (text.beads.starts[maxOf(0, text.page)].toLong() * (sound.scores.size / Beads.KINDS) / maxOf(1, text.beads.size)).toInt()) { if (handedOver) after.now else stop() }
            search = part
            for (r in sound.before) part.keep(r)
            fun pairing(made: Long) = Pairing(audio.id, book.id, made, 1.0, "", text.language, perSecond, emptyList(), text.chars, Pairs.bookKey(book), filesKey(record), mapped = true,
                lengths = record.tracks.map { it.durationMs })
            if (part.worth) fromPart(sound, part, text, seconds)?.let { (path, note) ->
                val made = System.currentTimeMillis()
                save(BeadMap.of(made, path, text.beads, text.counts, whole = false), pairing(made))?.let { return it }
                val pair = pairing(made)
                app.sync.filling.keepFound(pair, part)
                ended(true, note)
                handedOver = true
                app.sync.filling.begin(Filling.Parts(pair, text, sound, part), after)
                return Outcome.Paired(pair)
            }
            // The samples do not tell (or are all there is): the whole is heard, then searched.
            hear(sound, part, { part.nextUnheard(0, Hearing.BLOCK) }, seconds)
            val t = SystemClock.elapsedRealtime()
            val search = BeadSearch(sound.scores, text.beads, app.sync.parallelAll, FastRows.orPlain, stop) { along(Doing.MATCHING, HEARING_SHARE + (1 - HEARING_SHARE) * it) }
            val path = search.run()
            matchS += (SystemClock.elapsedRealtime() - t) / 1000.0
            val found = Strings.SyncLog.syncMap(seconds, text.beads.size, search.sureScouts, search.scouts, search.sureClips, search.clipCount, search.overWhole, search.islands, path?.share ?: 0.0)
            if (path == null || path.share < LEAST_SHARE) { ended(false, found); sound.drop(); return if (Letters.of(text.language) == Letters.GENERAL && !voiced()) Outcome.OtherLanguage else Outcome.NoMatch }
            val made = System.currentTimeMillis()
            save(BeadMap.of(made, path, text.beads, text.counts), pairing(made))?.let { return it }
            sound.drop()
            ended(true, found)
            return Outcome.Paired(pairing(made))
        } finally {
            if (!handedOver) sound.close()
        }
    }

    /** The two are a pair by the phone's voice: matched again by the sound for nothing, it stands, and the voice is not begun by itself. */
    private fun voiced(): Boolean = app.sync.stored { app.sync.store.of(audio.id)?.let { !it.mapped && it.bookId == book.id } } == true

    /** From some samples (PartSearch): the first map and what the Sync log says; null when they do not tell. */
    private fun fromPart(sound: SoundHeard, part: PartSearch, text: BookText, seconds: Double): Pair<BeadPath, String>? {
        hear(sound, part, part::nextSample, PartSearch.USUAL_S)
        along(Doing.MATCHING, HEARING_SHARE)
        val t = SystemClock.elapsedRealtime()
        val path = if (part.told) part.lay() else null
        matchS += (SystemClock.elapsedRealtime() - t) / 1000.0
        return path?.let { it to Strings.SyncLog.syncPart(seconds, text.beads.size, part.usedS / 60, part.sureSamples, part.samples) }
    }

    /** Hears what `next` names; `of`: the seconds there are at the most, for the bar. */
    private fun hear(sound: SoundHeard, part: PartSearch, next: () -> IntRange?, of: Double) {
        fun far() = along(Doing.HEARING, (HEARING_SHARE * part.usedS / of).toFloat().coerceAtMost(HEARING_SHARE))
        far()
        // Whether the samples heard tell is asked with the next: that is searching.
        val asked = { val t = SystemClock.elapsedRealtime(); next().also { matchS += (SystemClock.elapsedRealtime() - t) / 1000.0 } }
        sound.hear(app.sync.parallelAll, asked, { r -> part.hear(r); far() })
        if (stop()) throw SyncCancelled()
    }

    /** The map and its pair kept; what went wrong, or null. */
    private fun save(map: BeadMap, pairing: Pairing): Outcome? {
        // Removed from Libri while it was paired.
        if (app.sync.stored { app.audiobooks.get(audio.id) != null } != true) throw SyncCancelled()
        return if (app.sync.maps.keep(pairing, map) { app.sync.stored { app.sync.store.save(pairing); true } == true }) null else wrong(Strings.SyncLog.SYNC_ANSWER_UNSAVED)
    }

    /**
     * The audiobook's record with every file's length, those not known measured and saved first; null when unreadable. The
     * lengths its pair was matched with, or an earlier try heard it with, stand before what the player has learned since:
     * what was heard is by those.
     */
    private fun measured(): AudiobookRecord? {
        app.sync.stored { app.sync.store.of(audio.id) }?.let { pair -> app.sync.matched(pair, audio)?.let { return it } }
        HeardFile.lengths(app.sync.maps.heardFile(audio.id), filesKey(audio))?.takeIf { it.size == audio.tracks.size }?.let { return audio.withLengths(it) }
        if (audio.tracks.all { it.durationMs > 0 }) return audio
        val lengths = audio.tracks.associate { t ->
            if (stop()) throw SyncCancelled()
            t.uri to (if (t.durationMs > 0) t.durationMs else app.audioFacts.durationOf(t.uri))
        }
        return app.sync.stored {
            app.audiobooks.learnDurations(audio.id) { lengths[it] ?: -1L }
            app.audiobooks.get(audio.id)
        }
    }

    private fun ended(found: Boolean, note: String) = app.sync.log.add(SyncLog.Entry(
        way = Strings.SyncLog.SYNC_MAPPING, found = found, fit = Double.NaN, wide = "", voiceMinutes = 0.0, voiceS = 0.0,
        decodingS = heard?.unpackS ?: 0.0, layingS = matchS, allS = (SystemClock.elapsedRealtime() - started) / 1000.0, note = note,
        lines = listOfNotNull(search?.let { Strings.SyncLog.syncSound(it.keptS / 60, (it.heardS - it.keptS) / 60) }, Strings.SyncLog.syncMapTimes(heard?.unpackS ?: 0.0, heard?.hearS ?: 0.0, matchS, heard?.decoders ?: 0, FastRows.orPlain === FastRows)),
    ))

    companion object {
        /** The share of the bar the hearing fills; the matching has the rest. */
        private const val HEARING_SHARE = 0.85f
        /** Less of the audiobook than this found in the book's text, and the two are not one book. */
        private const val LEAST_SHARE = 0.3
    }
}
