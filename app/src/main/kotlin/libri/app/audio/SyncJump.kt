package libri.app.audio

import android.os.SystemClock
import libri.app.kit.Strings
import libri.app.platform.AudioDecode
import libri.app.shell.App
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.sync.BesideLandings
import libri.core.sync.Known
import libri.core.sync.Pairing
import libri.core.sync.SYNC_BAR
import libri.core.sync.Search
import libri.core.sync.SyncCancelled
import libri.core.sync.Timeline
import libri.core.sync.VoiceStopped
import libri.core.sync.toAudioBeside
import libri.core.sync.toBookBeside
import libri.engine.place.Place
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/**
 * One jump between a paired book and audiobook, on the sync thread: to the audiobook from a place in the book, or to the
 * book from a second of the audiobook. Only the sections round the place are read, voiced and decoded. Every jump goes
 * to the Sync log, and the places it finds are kept with the pair, so jumps near them are quicker.
 */
class SyncJump(private val app: App, private val pair: Pairing, private val book: BookRecord, private val audio: AudiobookRecord, private val cancelled: () -> Boolean) {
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

    /** The audiobook's files end to end, as AudiobookSound lays them. */
    private val timeline = Timeline(audio.tracks.map { it.durationMs })

    /** The second of the whole audiobook that file `index`, `ms` into it, is. */
    fun secondOf(index: Int, ms: Long): Double = timeline.secondOf(index, ms)

    /** From a place in the book: the page's first sentence (`selection` false) or the sentence the selection begins in. */
    fun toAudio(place: Place, selection: Boolean): Outcome = run(Strings.SyncLog.SYNC_TO_AUDIO) { ctx -> toAudio(ctx, place, selection) }

    /** From a saved place in the book (a CFI): the first sentence that begins there; nothing found when it names no section. */
    fun toAudio(cfi: String): Outcome = run(Strings.SyncLog.SYNC_TO_AUDIO) { ctx ->
        val place = ctx.text.place(cfi)
        if (place == null) ctx.noPlace() else toAudio(ctx, place, false)
    }

    private fun toAudio(ctx: Context, place: Place, selection: Boolean): Outcome? {
        val c = place.chapter
        if (c !in pair.sections.indices) return ctx.noPlace()
        val w = ctx.window(c) ?: return ctx.again()
        val sec = w.sections[c - w.first]
        var k = if (selection) sec.starts.indexOfLast { it <= place }.coerceAtLeast(0) else sec.starts.indexOfFirst { it >= place }
        var before = w.sections.take(c - w.first).sumOf { it.sentences.size }
        if (k < 0) { before += sec.sentences.size; k = 0 }
        val s = before + k
        if (s >= w.sentences.size) return ctx.noPlace()
        // A jump from here landed beside before (the voice not heard here): straight there, with no search.
        val asked = w.base + w.sentences.subList(0, s).sumOf { it.length + 1.0 }
        app.sync.beside.near(landingKey, false, asked)?.let { b ->
            val guessed = Known(totalChars, timeline.ms / 1000.0, pair.places).tOf(asked)
            val away = BesideLandings.awayS(b, asked, 1.0 / pace)
            ctx.log(true, Double.NaN, null, lines(Strings.SyncLog.syncFromBook(asked, 100 * asked / totalChars, guessed), Strings.SyncLog.syncRemembered(away)))
            return Outcome.ToAudio(b.index, b.ms, beside = true, awayS = away)
        }
        val search = ctx.search(w)
        val guess = minOf(maxOf(search.known.tOf(search.c[s]), 15.0), search.dur - 15.0)
        ctx.span = search.known.span(guess)
        // The pair's own guess looked at first: the same place, far less sound decoded where the map is tight.
        // Not found on its own sentence, a sentence of the same stretch or a little before or after it: "About here".
        val b = search.toAudioBeside(s, guessFirst = true)
        val r = b?.found
        val ch = w.base + search.c[s]
        val from = Strings.SyncLog.syncFromBook(ch, 100 * ch / totalChars, guess)
        val how = if (r != null) "${Strings.SyncLog.syncLandedInAudio(r.start)}; ${Strings.SyncLog.syncToAudioNote(r.agree, r.wide, r.mirrored)}"
            else search.missed?.let { Strings.SyncLog.syncMissed(it.why, SYNC_BAR, it.best, it.last) } ?: ""
        val aside = if (b != null && r != null && b.beside) Strings.SyncLog.syncBesideAudio(r.sentence - s, b.minutes) else ""
        ctx.done(search, w, r?.fit, lines(from, how, aside))
        if (b == null || r == null) return null
        val at = timeline.at((r.start * 1000).toLong())
        // How far the landing is from the sentence asked: the reading between them (not from the pair's guess, 1.3).
        val away = (search.c[r.sentence] - search.c[s]) * search.known.pace()
        if (b.beside) app.sync.beside.keep(landingKey, BesideLandings.Landing(false, asked, w.base + search.c[r.sentence], at.index, at.ms, null))
        return Outcome.ToAudio(at.index, at.ms, b.beside, away)
    }

    /** From second `t` of the audiobook: the sentence spoken there. */
    fun toBook(t: Double): Outcome = run(Strings.SyncLog.SYNC_TO_BOOK) { ctx ->
        val guess = Known(totalChars, timeline.ms / 1000.0, pair.places).chOf(t)
        var c = 0
        var at = 0.0
        while (c < pair.sections.size - 1 && at + pair.sections[c] <= guess) { at += pair.sections[c]; c++ }
        val w = ctx.window(c) ?: return@run ctx.again()
        // A jump from here landed beside before: straight there, with no search.
        app.sync.beside.near(landingKey, true, t)?.let { b ->
            b.cfi?.let { cfi ->
                val away = BesideLandings.awayS(b, t, 0.0)
                ctx.log(true, Double.NaN, null, lines(Strings.SyncLog.syncFromAudio(t, guess, 100 * guess / totalChars), Strings.SyncLog.syncRemembered(away)))
                return@run Outcome.ToBook(cfi, null, beside = true, awayS = away)
            }
        }
        val search = ctx.search(w)
        ctx.span = search.known.span(t)
        // Not found at its second, the sentence spoken a little before or after it: "About here", nothing outlined.
        val b = search.toBookBeside(t)
        val r = b?.found
        val from = Strings.SyncLog.syncFromAudio(t, guess, 100 * guess / totalChars)
        val how = if (r != null) (w.base + search.c[r.sentence]).let { ch ->
            "${Strings.SyncLog.syncLandedInBook(ch, 100 * ch / totalChars)}; ${Strings.SyncLog.syncToBookNote(r.agree, r.voiceMinutes)}"
        } else search.missed?.let { Strings.SyncLog.syncMissed(it.why, SYNC_BAR, it.best, it.last) } ?: ""
        val aside = if (b != null && b.beside) Strings.SyncLog.syncBesideBook(b.offS) else ""
        ctx.done(search, w, r?.fit, lines(from, how, aside))
        if (b == null || r == null) return@run null
        var s = r.sentence
        for (sec in w.sections) {
            if (s < sec.sentences.size) {
                val cfi = ctx.text.cfi(sec.starts[s])
                if (b.beside) app.sync.beside.keep(landingKey, BesideLandings.Landing(true, t, t + b.offS, 0, 0L, cfi))
                return@run Outcome.ToBook(cfi, if (b.beside) null else ctx.text.range(sec.starts[s], sec.ends[s]), b.beside, b.offS)
            }
            s -= sec.sentences.size
        }
        null
    }

    /** The pair, for the work its last jump kept ([Pairs.jumpWork]): the book's and audiobook's ids and the voice. */
    private val workKey = "${pair.bookId}|${pair.audioId}|${pair.voice}"

    /** The pair as its landings beside are kept: its files as matched and its making, so a pair made again has none. */
    private val landingKey = "${pair.bookKey}|${pair.audioKey}|${pair.voice}|${pair.made}"

    /** The book's characters, as the pair counted them. */
    private val totalChars = pair.sections.sumOf { it.toLong() }.toDouble()

    /** Characters of the book a second of the audiobook, on the whole. */
    private val pace: Double get() = totalChars / maxOf(1.0, timeline.ms / 1000.0)

    /** The Sync log's lines under a jump's seconds, each indented as the first is. */
    private fun lines(vararg parts: String): String = parts.filter { it.isNotEmpty() }.joinToString("\n  ")

    /** The sections read for a jump, and the characters before the first of them. */
    private class Window(val first: Int, val sections: List<SyncBook.Section>, val base: Double) {
        val sentences: List<String> = sections.flatMap { it.sentences }
    }

    /** What a jump holds while it runs. */
    private inner class Context(val text: SyncBook, val voice: PhoneVoice) {
        val started = SystemClock.elapsedRealtime()
        var span = 0.0
        /** The audiobook's decoding and the sound it kept, closed when the jump is over. */
        val decoder = AudioDecode(app)
        var sound: AudiobookSound? = null

        /** The sections round section `c`, at least [MARGIN] characters each side; null when not as they were matched. */
        fun window(c: Int): Window? {
            var a = c
            var b = c
            var before = 0
            var after = 0
            while (a > 0 && before < MARGIN) { a--; before += pair.sections[a] }
            while (b < pair.sections.size - 1 && after < MARGIN) { b++; after += pair.sections[b] }
            val sections = (a..b).map { i ->
                text.section(i).also { if (it.chars != pair.sections[i]) { differs = Strings.SyncLog.syncDiffersSection(i, pair.sections[i], it.chars); return null } }
            }
            return Window(a, sections, pair.sections.take(a).sumOf { it.toLong() }.toDouble())
        }

        /** Why [window] found the book not as it was matched. */
        private var differs = ""

        /** The book's sections not as they were matched: its line in the Sync log, then Match again. */
        fun again(): Outcome {
            log(false, Double.NaN, null, differs)
            return Outcome.MatchAgain
        }

        fun search(w: Window): Search {
            val sound = AudiobookSound(decoder, audio.tracks, File(app.cacheDir, "sync-sound-jump.pcm"), cancelled).also { this.sound = it }
            val places = pair.places.map { Known.Place(it.ch - w.base, it.t) }
            // The pair's voice map, when its pairing learned one: the jump lays through it, under its bar.
            // What the last jump of this pair read and decoded: a jump near it reads and decodes nothing again.
            return Search(w.sentences, voice, sound, places, alpha = pair.alpha, cps = pair.cps, cancelled = cancelled, parallel = app.sync.parallel,
                wholeChars = totalChars, voiceMap = pair.voiceMap, kept = app.sync.jumpWork(workKey))
        }

        /**
         * The jump over: the places known kept with the pair, and its line in the Sync log. A place found against the order
         * of those known is said and not kept; the jump lands there all the same.
         */
        fun done(s: Search, w: Window, fit: Double?, note: String) {
            app.sync.keepJumpWork(workKey, s.work())
            s.forget()
            // Only a jump that broke an order that held is blamed: places kept out of order before it say nothing of it.
            val ordered = s.known.inOrder() || !Known(1.0, 1.0, pair.places).inOrder()
            if (fit != null && ordered) {
                val places = s.known.a.map { Known.Place(it.ch + w.base, it.t) }
                app.threads.store { app.sync.store.places(pair.audioId, places) }
            }
            log(fit != null, fit ?: Double.NaN, s, if (fit != null && !ordered) lines(note, Strings.SyncLog.SYNC_OUT_OF_ORDER) else note)
        }

        fun log(found: Boolean, fit: Double, s: Search?, note: String) {
            app.sync.log.add(SyncLog.Entry(
                way = way, found = found, fit = fit, wide = if (span > 0) Strings.SyncLog.syncSpan(span) else "",
                voiceMinutes = (s?.voiceS ?: 0.0) / 60, voiceS = (s?.voiceNs ?: 0L) / 1e9, decodingS = (s?.soundNs ?: 0L) / 1e9,
                layingS = (s?.layNs ?: 0L) / 1e9, allS = (SystemClock.elapsedRealtime() - started) / 1000.0, note = note,
            ))
        }

        /** A place that names no section of the book, or no sentence of it: said in the Sync log; nothing found. */
        fun noPlace(): Outcome? {
            log(false, Double.NaN, null, Strings.SyncLog.SYNC_NO_PLACE)
            return null
        }

        var way = ""
    }

    /** The checks every jump makes, then the jump; null from it is "not found". Each check that ends it says why in the Sync log. */
    private fun run(way: String, jump: (Context) -> Outcome?): Outcome {
        // Called off while it waited for the sync thread: nothing begun.
        if (cancelled()) return Outcome.NotFound
        val started = SystemClock.elapsedRealtime()
        fun ended(why: String, outcome: Outcome): Outcome {
            app.sync.log.add(SyncLog.Entry(way = way, found = false, fit = Double.NaN, wide = "", voiceMinutes = 0.0, voiceS = 0.0,
                decodingS = 0.0, layingS = 0.0, allS = (SystemClock.elapsedRealtime() - started) / 1000.0, note = why))
            return outcome
        }
        if (Pairs.bookKey(book) != pair.bookKey) return ended(Strings.SyncLog.SYNC_DIFFERS_BOOK, Outcome.MatchAgain)
        if (Pairs.audioKey(audio) != pair.audioKey) return ended(Strings.SyncLog.SYNC_DIFFERS_AUDIO, Outcome.MatchAgain)
        // A file whose length is not known would put every place after it early by that length.
        if (!timeline.whole) return ended(Strings.SyncLog.syncLengthsUnknown(timeline.unknown.map { it + 1 }), Outcome.MatchAgain)
        // The book's text opened while the voice's engine starts: the two waits side by side, not one after the other.
        val reading = FutureTask<SyncBook?> { SyncBook.open(app, book) }
        Thread(reading, "sync-book-open").start()
        val voice = try { PhoneVoice.open(app, pair.language, pair.voice) } catch (e: Throwable) { letGo(reading); throw e }
            ?: run { letGo(reading); return ended(Strings.SyncLog.syncNoVoice(pair.language), Outcome.NoVoice) }
        if (voice.voice.name != pair.voice) { voice.close(); letGo(reading); return ended(Strings.SyncLog.syncDiffersVoice(pair.voice, voice.voice.name), Outcome.MatchAgain) }
        // SyncBook.open catches every Exception: an Error is what reaches here, and the voice is let go with it, not left open.
        val text = try { opened(reading) } catch (e: Error) {
            voice.close()
            return ended(if (e is OutOfMemoryError) Strings.SyncLog.SYNC_NO_MEMORY else Strings.SyncLog.SYNC_BOOK_UNREAD, Outcome.NotFound)
        }
        if (text == null) { voice.close(); return ended(Strings.SyncLog.SYNC_BOOK_UNREAD, Outcome.MatchAgain) }
        if (text.sections != pair.sections.size) {
            val now = text.sections
            text.close()
            voice.close()
            return ended(Strings.SyncLog.syncDiffersSections(pair.sections.size, now), Outcome.MatchAgain)
        }
        val ctx = Context(text, voice).also { it.way = way }
        current = voice
        return try {
            jump(ctx) ?: Outcome.NotFound
        } catch (e: SyncCancelled) {
            Outcome.NotFound
        } catch (e: AudioDecode.NoSound) {
            ctx.log(false, Double.NaN, null, e.message ?: "")
            Outcome.MatchAgain
        } catch (e: VoiceStopped) {
            ctx.log(false, Double.NaN, null, Strings.SyncLog.SYNC_VOICE_STOPPED)
            Outcome.NotFound
        } catch (e: Exception) {
            // Out of memory in a laying on the looks' pool arrives wrapped (ExecutionException).
            ctx.log(false, Double.NaN, null, if (e.cause is OutOfMemoryError) Strings.SyncLog.SYNC_NO_MEMORY else Strings.SyncLog.syncFailed(e.javaClass.simpleName, e.message ?: ""))
            Outcome.NotFound
        } catch (e: OutOfMemoryError) {
            // The jump's sound lets go below; its search's buffers went with it.
            ctx.log(false, Double.NaN, null, Strings.SyncLog.SYNC_NO_MEMORY)
            Outcome.NotFound
        } finally {
            current = null
            voice.close()
            text.close()
            ctx.sound?.close() ?: ctx.decoder.close()
        }
    }

    /** The book's text opened alongside, once it is; what opening it threw, thrown here as it was. */
    private fun opened(reading: FutureTask<SyncBook?>): SyncBook? {
        var interrupted = false
        try {
            while (true) {
                try { return reading.get() } catch (e: InterruptedException) { interrupted = true }
            }
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    /** The book's text opened alongside for a jump that ends before reading it: closed once it is open. */
    private fun letGo(reading: FutureTask<SyncBook?>) {
        runCatching { opened(reading)?.close() }
    }

    @Volatile private var current: PhoneVoice? = null

    /** Ends the sentence the voice is reading now (a cancel; the search stops at its next laying). */
    fun stop() {
        current?.stop()
    }

    private companion object {
        /** Characters of the book read each side of the place, at least, so the voice and the search's corrections stay in it. */
        const val MARGIN = 20_000
    }
}
