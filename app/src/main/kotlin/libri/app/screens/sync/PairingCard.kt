package libri.app.screens.sync

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import libri.app.audio.AudiobookSound
import libri.app.audio.LaterVoice
import libri.app.audio.Pairs
import libri.app.audio.PhoneVoice
import libri.app.audio.SyncBook
import libri.app.audio.SyncLog
import libri.app.audio.languageOf
import libri.app.kit.Confirm
import libri.app.kit.Icon
import libri.app.kit.Key
import libri.app.kit.Label
import libri.app.kit.LoadBar
import libri.app.kit.Panel
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.app.platform.AudioDecode
import libri.app.screens.player.PlayerScreen
import libri.app.screens.reader.ReaderScreen
import libri.app.shell.MainActivity
import libri.core.audio.chapterSeconds
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.sync.NextTry
import libri.core.sync.Pairing
import libri.core.sync.PairingAnswer
import libri.core.sync.PairingMinute
import libri.core.sync.SYNC_PLACES
import libri.core.sync.Search
import libri.core.sync.SyncCancelled
import libri.core.sync.SyncOutOfTime
import libri.core.sync.SyncPart
import libri.core.sync.SYNC_MAP_BAR
import libri.core.sync.Timeline
import libri.core.sync.VoiceStopped
import libri.core.sync.readsWholeBook
import java.io.File
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.exp

/**
 * Pairs a book with its audiobook in a card docked over the screens (MainActivity.dock), so the reader can go on
 * meanwhile. Core's Search.pair looks for five places of the book in the sound with the phone's offline voice: at the
 * third the pair is kept (PairingAnswer says what the card shows) and the search goes on for the rest, all within
 * [minute]; with fewer places by then, what it found is held for the next try. One pairing at a time ([start]), and no
 * jump until it ends ([busyLine]). At the first place up to [OTHERS] other voices read the same minute (LaterVoice) and
 * the pairing goes on with the best fit, whose name the pair keeps for its jumps.
 */
internal class PairingCard private constructor(private val host: MainActivity, private val book: BookRecord, private val audio: AudiobookRecord) {
    @Volatile private var cancelled = false
    @Volatile private var voice: PhoneVoice? = null
    /** The other voices tried at the first place; every voice's name in the search's order, the given one first. */
    @Volatile private var laters: List<LaterVoice> = emptyList()
    @Volatile private var voiceNames: List<String> = emptyList()
    /** Three minutes of Libri running, counted by [tick]; once over, the search, sound and decoder stop at their next step. */
    private val minute = PairingMinute(TICK_MS, SystemClock.elapsedRealtime())
    /** What the search is doing, the place it is at (0 before the first), and when matching and that place began. */
    @Volatile private var part: SyncPart? = null
    @Volatile private var placeAt = 0
    private var matchingSince = 0L
    private var placeSince = 0L
    private var over = false
    /** The pair as kept at the third place, and when, in seconds since the start. Written on the sync thread. */
    @Volatile private var answered: Pairing? = null
    private var answeredS = 0.0
    private val answer = PairingAnswer()
    /** The card says Paired while the last places are found. Main thread. */
    private var finishing = false
    private val app = host.app

    private val card = Panel(host, Tokens.LIFT_CARD, Tokens.CARD).apply { orientation = LinearLayout.VERTICAL }
    private val title = Label(host, Tokens.KEY_TEXT, 600).apply {
        text = book.title
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val line = Label(host, Tokens.SMALL, muted = true).apply { text = Strings.Sync.READING_BOOK }
    private val bar = LoadBar(host)
    private val key = Key(host, Icon.Close, Strings.Sync.CANCEL).apply { quiet = true }
    private val words = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }

    private val tick = object : Runnable {
        override fun run() {
            if (over) return
            // The app closed under it: called off, and a window made again says so (cutOff) unless the pair was answered.
            if (host.isDestroyed || !card.isAttachedToWindow) {
                val had = callOff()
                if (host.isDestroyed && !had) lostAt = SystemClock.elapsedRealtime()
                close()
                return
            }
            // The minute is over: the voice's sentence ends now; the others read the flag at their next step.
            if (minute.tick(SystemClock.elapsedRealtime())) { voice?.stop(); for (l in laters) l.stop() }
            while (hiddenSeen < app.timesHidden) { hiddenSeen++; leftAt += minute.seconds }
            show()
            card.postDelayed(this, TICK_MS)
        }
    }

    /** For the log: Libri's leaves of the screen seen so far, and the minute's seconds at each. Main thread. */
    private var hiddenSeen = app.timesHidden
    private val leftAt = Collections.synchronizedList(ArrayList<Double>())

    init {
        val c: Context = host
        val pad = Tokens.dp(c, Tokens.S4)
        card.setPadding(Tokens.dp(c, Tokens.S5), pad, pad, pad)
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        words.addView(title)
        words.addView(line)
        row.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val side = Tokens.dp(c, Tokens.KEY)
        row.addView(key, LinearLayout.LayoutParams(side, side).apply { leftMargin = Tokens.dp(c, Tokens.S3) })
        card.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Tokens.dp(c, LoadBar.HEIGHT)).apply {
            topMargin = Tokens.dp(c, Tokens.S3)
        })
        // With the result shown the key closes the card; before the answer it calls the pairing off, after it only the
        // rest of the search.
        key.onTap { if (over) close() else { callOff(); follow() } }
        swallowTouches(card)
        card.keepScreenOn = true
    }

    private var short = false

    /**
     * The card's form as the shell places it (MainActivity.dock): short over the player's chapter frame, the bar under
     * the line, about as tall as the frame; else full, in the middle. No title on the pair's own player, whose top row
     * names the book; on another audiobook's player it stays, or that one would read as being matched.
     */
    private fun form(isShort: Boolean) {
        if (host.isDestroyed) return
        val named = if (isShort && (host.screens.top as? PlayerScreen)?.id == audio.id) View.GONE else View.VISIBLE
        if (title.visibility != named) title.visibility = named
        if (isShort != short) {
            short = isShort
            val c: Context = host
            val v = Tokens.dp(c, if (short) Tokens.S3 else Tokens.S4)
            card.setPadding(Tokens.dp(c, Tokens.S5), v, Tokens.dp(c, Tokens.S4), v)
            (bar.parent as? ViewGroup)?.removeView(bar)
            val tall = Tokens.dp(c, LoadBar.HEIGHT)
            if (short) words.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, tall).apply { topMargin = Tokens.dp(c, Tokens.S2) })
            else card.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, tall).apply { topMargin = Tokens.dp(c, Tokens.S3) })
        }
    }

    private fun begin() {
        host.dock(card) { isShort -> form(isShort) }
        card.alpha = 0f
        card.animate().alpha(1f).setDuration(Tokens.ms(Tokens.LAMP))
        card.announceForAccessibility(Strings.Sync.MATCHING)
        matchingSince = SystemClock.elapsedRealtime()
        card.postDelayed(tick, TICK_MS)
        app.threads.sync { run() }
    }

    private fun show() {
        val n = placeAt
        val p = part ?: return
        if (Tokens.still) { showStill(n); return }
        val what = when (p) {
            SyncPart.VOICE -> Strings.Sync.DOING_VOICE
            SyncPart.SOUND -> Strings.Sync.DOING_SOUND
            SyncPart.LAYING -> Strings.Sync.DOING_LAYING
        }
        val now = SystemClock.elapsedRealtime()
        line.text = if (finishing) Strings.Sync.doing(Strings.Sync.PAIRED_FINISHING, (now - matchingSince) / 1000)
        else Strings.Sync.cardLine(maxOf(1, n), SYNC_PLACES, Strings.Sync.doing(what, (now - matchingSince) / 1000))
        bar.moveTo(along(n, now), TICK_MS)
    }

    /**
     * With E-ink on the card changes only when a place is begun or the pairing's state changes, about seven times: the
     * line has no seconds and the bar a fifth for each place before this one, with no creep. The tick runs all the same,
     * for the three minutes; told the same again, the line and the bar draw nothing.
     */
    private fun showStill(n: Int) {
        val next = if (finishing) Strings.Sync.PAIRED_FINISHING else Strings.Sync.cardLine(maxOf(1, n), SYNC_PLACES, Strings.Sync.DOING_STILL)
        if (!TextUtils.equals(line.text, next)) line.text = next
        bar.done = maxOf(0, n - 1).toFloat() / SYNC_PLACES
    }

    /**
     * How far along to show: a fifth of the bar per place, done when the next begins. Within a place it creeps toward
     * nine tenths of its fifth (slower on the first, the long one), so it moves while the work does and never goes back.
     */
    private fun along(n: Int, now: Long): Float {
        if (n <= 0) return 0f
        val span = 1f / SYNC_PLACES
        val t = (now - placeSince) / 1000.0
        val pace = if (n == 1) FIRST_PLACE_S else PLACE_S
        return ((n - 1) * span + span * 0.9 * (1 - exp(-t / pace))).toFloat()
    }

    /** For the log: every look, the places found out of order, the earlier try gone on from, the sound, the book. */
    private val tries = Collections.synchronizedList(ArrayList<Search.Try>())
    private var unordered: List<Search.Unordered> = emptyList()
    private var wentOn: Search.Kept? = null
    private var lastBand: Double? = null
    private var heard: AudiobookSound? = null
    private var chaptersLine: String? = null
    private var bookLine: String? = null
    private var hiddenAtStart = 0

    /** The pairing, on the sync thread. */
    private fun run() {
        val started = SystemClock.elapsedRealtime()
        hiddenAtStart = app.timesHidden
        var search: Search? = null
        var sound: AudiobookSound? = null
        val text = try { SyncBook.open(app, book) } catch (e: OutOfMemoryError) { failed(null, started, Strings.SyncLog.SYNC_NO_MEMORY); return }
        if (text == null) { failed(null, started, Strings.SyncLog.SYNC_BOOK_UNREAD); return }
        try {
            val sections = (0 until text.sections).map { checkStop(); text.section(it) }
            // The text's own language first: the shelf's may be one its package named wrongly.
            val language = languageOf(text.language.ifEmpty { book.language }).ifEmpty { Locale.getDefault().language }
            val phone = PhoneVoice.open(app, language)
            if (phone == null) { log(null, started, false, Strings.SyncLog.syncNoVoice(language)); main { noVoice(language) }; return }
            voice = phone
            if (cancelled) { log(null, started, false, Strings.SyncLog.syncCancelled(0, SYNC_PLACES, 1.0)); return }
            // Every file's length must be known: a missing one would put every place after it early by that length.
            val record = measured()
            if (record == null || !Timeline(record.tracks.map { it.durationMs }).whole) {
                val unknown = (record ?: audio).tracks.withIndex().filter { it.value.durationMs <= 0 }.map { it.index + 1 }
                failed(null, started, Strings.SyncLog.syncLengthsUnmeasured(unknown)); return
            }
            val heard = AudiobookSound(AudioDecode(app), record.tracks, File(app.cacheDir, "sync-sound-pairing.pcm")) { cancelled || minute.over }
            sound = heard
            this.heard = heard
            try { heard.check() } catch (e: AudioDecode.NoSound) { failed(null, started, e.message ?: ""); return }
            val sentences = sections.flatMap { it.sentences }
            val chars = sections.sumOf { it.chars.toLong() }
            val seconds = heard.samples / 16000.0
            bookLine = Strings.SyncLog.syncBookLine(sentences.size, chars, sections.sumOf { it.notes.toLong() }, if (seconds > 0) chars / seconds else 0.0)
            if (!readsWholeBook(chars, seconds)) {
                app.sync.nextTry.drop()
                log(null, started, false, Strings.SyncLog.syncPartOfBook(chars / seconds))
                main { close(); Confirm.tell(host, Strings.Sync.PART_OF_BOOK) {} }
                return
            }
            if (sentences.size < MIN_SENTENCES) {
                app.sync.nextTry.drop()
                refused(null, started, Strings.SyncLog.syncFewSentences(sentences.size))
                return
            }
            val bookKey = Pairs.bookKey(book)
            val audioKey = Pairs.audioKey(record)
            val earlier = app.sync.nextTry.of(bookKey, audioKey, phone.voice.name)
            wentOn = earlier
            // An earlier try that ran out of time is gone on from. It is keyed by the voice begun with; one that went on
            // with another voice goes on with that one.
            val began = phone.voice.name
            var given = phone
            val goOn = if (earlier != null) app.sync.nextTry.goesOnWith(bookKey, audioKey, began) else null
            if (goOn != null && goOn != began) {
                val other = PhoneVoice.open(app, language, goOn)
                if (other != null && other.voice.name == goOn) { phone.close(); given = other; voice = other } else other?.close()
            }
            // Other voices are tried at the first place only: none when an earlier try found it.
            laters = if (earlier != null && earlier.places.isNotEmpty()) emptyList()
                else given.otherNames(language, OTHERS).mapIndexed { k, name -> LaterVoice(app, language, name, "sync-voice-${k + 1}") }
            val names = listOf(given.voice.name) + laters.map { it.name }
            voiceNames = names
            // The band number of this voice's last pair is tried first, unless going on from an earlier try.
            val last = if (earlier == null) stored { app.sync.store.lastBand(given.voice.name) ?: Double.NaN }?.takeIf { !it.isNaN() } else null
            lastBand = last
            val s = Search(sentences, given, heard, cancelled = { cancelled }, parallel = app.sync.parallel, others = laters,
                doing = { p -> val first = part == null; part = p; if (first) main { show() } }, tried = { tries += it }, outOfTime = { minute.over })
            search = s
            // The audiobook's chapters (one file's marks, else its files) aim the guesses where trusted (core's Chapters).
            val marks = chapterSeconds(record.tracks, record.marks)
            // Elsewhere the guesses lay the book's body over the sound, skipping its front matter.
            val front = try { text.frontChars(sections) } catch (e: Exception) { 0.0 }
            val paired = s.pair(sections.map { it.chars }, earlier, marks, front = front, third = {
                // The third place: nothing later refuses the pair, so it is kept now, as a pairing stopped here by its
                // minute would keep it, and the card stays while the search goes on. Called off before, it is not answered.
                if (answer.answer()) {
                    val now = Pairing(audio.id, book.id, System.currentTimeMillis(), s.alpha, names[s.chosen], language, s.cps,
                        s.known.a, sections.map { it.chars }, bookKey, audioKey, s.voiceMap)
                    answeredS = (SystemClock.elapsedRealtime() - started) / 1000.0
                    answered = now
                    behind = this
                    // Paired: an earlier try is not gone on from again, whatever ends the search.
                    app.sync.nextTry.drop()
                    app.threads.store {
                        var ok = false
                        try {
                            app.sync.store.save(now)
                            ok = true
                        } finally {
                            // Not kept (storage full): no pair, so the search stops and the pairing ends as failed.
                            answer.saved(ok)
                            if (answer.stops) callOff()
                            app.threads.main { if (ok) tellBook(); follow() }
                        }
                    }
                }
            }, last = last) { n ->
                placeAt = n
                main {
                    if (!over) {
                        placeSince = SystemClock.elapsedRealtime()
                        show()
                        card.announceForAccessibility(Strings.Sync.place(n, SYNC_PLACES))
                    }
                }
            }
            unordered = paired.unordered
            chaptersLine = Strings.SyncLog.syncChapters(paired.aimed, marks.size, sections.size)
            val note = when {
                !paired.outOfTime -> Strings.SyncLog.syncPairingNote(paired.found, SYNC_PLACES, paired.alpha, sentences.size)
                paired.accepted -> Strings.SyncLog.syncPairedAtMinute(paired.found, SYNC_PLACES, paired.alpha, sentences.size)
                else -> Strings.SyncLog.syncOutOfTime(paired.found, SYNC_PLACES, paired.alpha, paired.kept?.looks ?: 0, sentences.size)
            }
            // One answered at its third place is accepted here, so it comes through as paired.
            when (app.sync.nextTry.after(bookKey, audioKey, began, earlier, paired, goesOnWith = names[s.chosen])) {
                NextTry.Ending.OUT_OF_TIME -> { outOfTime(s, started, note); return }
                NextTry.Ending.CANT_MATCH -> { refused(s, started, if (paired.outOfTime) Strings.SyncLog.syncNoFurther(note) else note, paired.found); return }
                NextTry.Ending.PAIRED -> {}
            }
            val pairing = Pairing(audio.id, book.id, System.currentTimeMillis(), paired.alpha, names[s.chosen], language, s.cps,
                s.known.a, sections.map { it.chars }, bookKey, audioKey, paired.voiceMap)
            val first = answered
            if (first != null) {
                // Answered at its third place: the pair kept then becomes the search's final one, unless unpaired or
                // matched anew since. The store's word is waited for, so the log and the card say what was kept.
                val kept = stored { app.sync.store.ended(first.made, pairing) }
                when {
                    !answer.kept -> endedBehind(s, started, null, false, Strings.SyncLog.SYNC_ANSWER_UNSAVED)
                    kept == true -> endedBehind(s, started, PairingAnswer.End.KEPT, true, Strings.SyncLog.syncAnswered(answeredS, first.alpha, note))
                    kept == false -> endedBehind(s, started, PairingAnswer.End.UNPAIRED, false, Strings.SyncLog.syncAnsweredThenUnpaired(answeredS, first.alpha, note))
                    else -> endedBehind(s, started, PairingAnswer.End.STANDS, true,
                        Strings.SyncLog.syncAnsweredThenStopped(answeredS, first.alpha, first.places.size, SYNC_PLACES, Strings.SyncLog.SYNC_END_UNSAVED))
                }
                return
            }
            log(s, started, true, note)
            app.threads.store {
                app.sync.store.save(pairing)
                main { tellBook(); finish(Strings.Sync.PAIRED, done = true) }
            }
        } catch (e: SyncCancelled) {
            // Called off: nothing kept or said, only logged. After the answer, the pair kept then stands.
            if (!stoppedBehind(search, started, Strings.SyncLog.SYNC_BEHIND_CALLED_OFF))
                log(search, started, false, Strings.SyncLog.syncCancelled(placeAt, SYNC_PLACES, search?.alpha ?: 1.0))
        } catch (e: SyncOutOfTime) {
            // The minute came before the search began (the search catches its own).
            outOfTime(search, started, Strings.SyncLog.SYNC_OUT_OF_TIME_EARLY)
        } catch (e: VoiceStopped) {
            // The engine failed or did not answer three sentences in a row (VoiceQueue).
            failed(search, started, Strings.SyncLog.SYNC_VOICE_STOPPED)
        } catch (e: Exception) {
            // Out of memory in a laying on the looks' pool arrives wrapped (ExecutionException).
            if (e.cause is OutOfMemoryError) { search?.forget(); failed(search, started, Strings.SyncLog.SYNC_NO_MEMORY) }
            else failed(search, started, Strings.SyncLog.syncFailed(e.javaClass.simpleName, e.message ?: ""))
        } catch (e: OutOfMemoryError) {
            // The pairing's buffers let go before anything else is made; the sound and the voice close below.
            search?.forget()
            failed(search, started, Strings.SyncLog.SYNC_NO_MEMORY)
        } finally {
            // First, so nothing thrown below leaves jumps refused; on the store's thread, which runs tasks in order, so a
            // jump let in from then on reads the pair after its last save.
            if (behind === this) app.threads.store { behind = null }
            voice?.close()
            voice = null
            for (l in laters) l.close()
            laters = emptyList()
            sound?.close()
            text.close()
        }
    }

    /** Tells an open reader of this book that it is paired. Main thread. */
    private fun tellBook() {
        if (host.isDestroyed) return
        for (screen in host.screens.all()) if (screen is ReaderScreen && screen.book.id == book.id) screen.paired = true
    }

    /** Brings the card to what PairingAnswer says now: after the answer's save, the key, the search's end. Main thread. */
    private fun follow() {
        if (over || host.isDestroyed) return
        when (answer.card) {
            PairingAnswer.Card.MATCHING -> {}
            PairingAnswer.Card.FINISHING -> if (!finishing) {
                finishing = true
                // From here the key calls off only the rest of the search, so it is not named Cancel.
                key.contentDescription = Strings.Sync.CLOSE
                card.announceForAccessibility(Strings.Sync.PAIRED_FINISHING)
                show()
            }
            PairingAnswer.Card.PAIRED -> finish(Strings.Sync.PAIRED, done = true)
            PairingAnswer.Card.WENT_WRONG -> finish(Strings.Sync.WENT_WRONG, done = false)
            PairingAnswer.Card.GONE -> close()
        }
    }

    /**
     * The search after an answer stopped early (called off, an error, no memory): the answered pair stands, the card
     * says Paired and the log why. False when this pairing was not answered. Sync thread.
     */
    private fun stoppedBehind(s: Search?, started: Long, why: String): Boolean {
        val first = answered ?: return false
        // The store's thread runs tasks in order: by this one's turn the answer's save has said whether it kept the pair.
        val there = stored { app.sync.store.of(audio.id)?.made == first.made }
        when {
            !answer.kept -> endedBehind(s, started, null, false, Strings.SyncLog.SYNC_ANSWER_UNSAVED)
            there == false -> endedBehind(s, started, PairingAnswer.End.UNPAIRED, false, Strings.SyncLog.syncAnsweredThenUnpaired(answeredS, first.alpha, why))
            else -> endedBehind(s, started, PairingAnswer.End.STANDS, true,
                Strings.SyncLog.syncAnsweredThenStopped(answeredS, first.alpha, first.places.size, SYNC_PLACES, why))
        }
        return true
    }

    /**
     * The one end of an answered pairing: logged and the card told. `how` is null when the pair was not kept at the
     * answer (a store that did not answer in time counts as not kept). Sync thread.
     */
    private fun endedBehind(s: Search?, started: Long, how: PairingAnswer.End?, found: Boolean, note: String) {
        if (how == null) answer.saved(false) else answer.ended(how)
        log(s, started, found, note)
        app.threads.main { follow() }
    }

    /** Runs `work` on the store's thread and waits: its result, or null when it threw or took over SAVE_WAIT_MS. Sync thread. */
    private fun <T> stored(work: () -> T): T? {
        val got = AtomicReference<T?>(null)
        val done = CountDownLatch(1)
        app.threads.store { try { got.set(work()) } finally { done.countDown() } }
        done.await(SAVE_WAIT_MS, TimeUnit.MILLISECONDS)
        return got.get()
    }

    private fun main(task: () -> Unit) = app.threads.main { if (!cancelled && !host.isDestroyed) task() }

    private fun checkStop() {
        if (cancelled) throw SyncCancelled()
        if (minute.over) throw SyncOutOfTime()
    }

    /** The audiobook's record with every file's length, those not known measured and saved first; null when unreadable. Sync thread. */
    private fun measured(): AudiobookRecord? {
        if (audio.tracks.all { it.durationMs > 0 }) return audio
        val lengths = audio.tracks.associate { t ->
            checkStop()
            t.uri to (if (t.durationMs > 0) t.durationMs else app.audioFacts.durationOf(t.uri))
        }
        return stored {
            app.audiobooks.learnDurations(audio.id) { lengths[it] ?: -1L }
            app.audiobooks.get(audio.id)
        }
    }

    /** Something went wrong (thrown, unreadable, unmeasured): said as that, not as a mismatch. */
    private fun failed(s: Search?, started: Long, why: String) {
        if (stoppedBehind(s, started, why)) return
        log(s, started, false, why)
        main { finish(Strings.Sync.WENT_WRONG, done = false) }
    }

    /**
     * Fewer than three places found (`found`), no further than the try before, or a book too short to match (no
     * `found`). The search's refusals swap the card for one that says the likely reason by the places found.
     */
    private fun refused(s: Search?, started: Long, why: String, found: Int? = null) {
        log(s, started, false, why)
        if (found == null) { main { finish(Strings.Sync.REFUSED, done = false) }; return }
        main {
            close()
            val words = if (found == 0) Strings.Sync.REFUSED_NONE else Strings.Sync.refusedSome(found)
            Confirm.tell(host, words) {}
        }
    }

    /** The minute came with fewer than three places found: said as that, not as a mismatch. */
    private fun outOfTime(s: Search?, started: Long, why: String) {
        log(s, started, false, why)
        main { finish(Strings.Sync.OUT_OF_TIME, done = false) }
    }

    /** The result on the card for a few seconds of Libri on the screen (the key closes it sooner), the bar full when paired. */
    private fun finish(words: String, done: Boolean) {
        over = true
        card.removeCallbacks(tick)
        card.keepScreenOn = false
        line.text = words
        line.tone(false)
        line.maxLines = 3
        if (done) bar.moveTo(1f, TICK_MS / 2)
        key.contentDescription = Strings.Sync.CLOSE
        card.announceForAccessibility(words)
        closeWhenSeen(Tokens.readingTime(host, RESULT_MS))
    }

    /**
     * Closes the card once its window has been shown (Libri in front, the screen on) for `ms`, counted in steps of two
     * steps' worth at most. Main thread.
     */
    private fun closeWhenSeen(ms: Long) {
        var seen = 0L
        var last = SystemClock.elapsedRealtime()
        val step = object : Runnable {
            override fun run() {
                if (running !== this@PairingCard) return
                val now = SystemClock.elapsedRealtime()
                if (card.windowVisibility == View.VISIBLE) seen += minOf(now - last, 2 * SEEN_STEP_MS)
                last = now
                if (seen >= ms || host.isDestroyed) close() else app.threads.later(SEEN_STEP_MS, this)
            }
        }
        app.threads.later(SEEN_STEP_MS, step)
    }

    /** The search stops at its next check. True when answered before: that pair stands and only the rest is called off. */
    private fun callOff(): Boolean {
        val had = answer.callOff()
        cancelled = true
        voice?.stop()
        for (l in laters) l.stop()
        return had
    }

    /** The card goes, and another pairing may begin. */
    private fun close() {
        over = true
        card.removeCallbacks(tick)
        if (running === this) running = null
        // The player open on this audiobook shows or drops its seal at once.
        (host.screens.top as? PlayerScreen)?.takeIf { it.id == audio.id }?.pairChanged()
        if (!card.isAttachedToWindow) { host.undock(card); return }
        card.animate().alpha(0f).setDuration(Tokens.ms(Tokens.LAMP)).withEndAction { if (!host.isDestroyed) host.undock(card) }
    }

    private fun noVoice(language: String) {
        close()
        val name = Locale.forLanguageTag(language).getDisplayLanguage(Locale.ENGLISH).ifEmpty { language }
        Confirm(host, Strings.Sync.noVoice(name), Strings.Sync.OPEN_VOICE_SETTINGS, Strings.Sync.CLOSE).show { yes -> if (yes) openVoiceSettings() }
    }

    private fun openVoiceSettings() {
        try {
            host.startActivity(Intent(VOICE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            host.toast(Strings.Sync.NO_VOICE_SETTINGS)
        }
    }

    /** The pairing's end is logged: a window made again after it says nothing of it. */
    @Volatile private var settled = false

    private fun log(s: Search?, started: Long, found: Boolean, note: String) {
        settled = true
        app.sync.log.add(SyncLog.Entry(
            way = Strings.SyncLog.SYNC_PAIRING, found = found, fit = Double.NaN, wide = "",
            voiceMinutes = (s?.voiceS ?: 0.0) / 60, voiceS = (s?.voiceNs ?: 0L) / 1e9, decodingS = (s?.soundNs ?: 0L) / 1e9,
            layingS = (s?.layNs ?: 0L) / 1e9, allS = (SystemClock.elapsedRealtime() - started) / 1000.0, note = note,
            lines = lines(s),
        ))
    }

    private fun lines(s: Search?): List<String> {
        val w = Strings.SyncLog
        val out = ArrayList<String>()
        val whole = s?.c?.last() ?: 0.0
        wentOn?.let { out += w.syncWentOn(it.places.size, it.alpha, it.looks) }
        // Only when the first look used it: a kept number not among the six is not tried first.
        lastBand?.let { if (tries.firstOrNull()?.alpha == it) out += w.syncLastBand(it) }
        chaptersLine?.let { out += it }
        for (t in tries.toList()) out += w.syncTry(if (whole > 0) t.asked / whole * 100 else 0.0, t.span, t.alpha, t.why, t.best, t.off, t.other)
        for (u in unordered) out += w.syncUnordered(u.share * 100, u.ch, u.t)
        heard?.heard()?.forEach { h -> out += w.syncSoundFile(h.file, h.mime, h.rate, h.channels, h.media3, h.askedS, h.givenS, h.seekMs) }
        s?.voiceFits?.takeIf { it.isNotEmpty() }?.let { fits -> out += w.syncVoices(voiceNames, fits, s.chosen) }
        if (s != null && s.known.a.isNotEmpty()) out += w.syncVoiceMap(s.voiceMap != null, SYNC_MAP_BAR)
        voice?.let { v ->
            val said = v.said()
            out += w.syncVoiceLine(v.voice.name, said.read, said.blank, said.tooLong, said.failed, said.timedOut,
                if (said.ms > 0) said.chars * 1000.0 / said.ms else 0.0)
        }
        bookLine?.let { out += it }
        out += w.syncLeftScreen(app.timesHidden - hiddenAtStart, leftAt.toList())
        out += w.syncCardPlaced(host.dockPlaced)
        return out
    }

    companion object {
        /** How many of the phone's other offline voices are tried at the first place, at most. */
        private const val OTHERS = 3

        /** The pairing under way, if any: one at a time. Main thread. */
        private var running: PairingCard? = null

        /**
         * A new window made after the old one went with a pairing on it (display or font size changed): that pairing no
         * longer has a card, so it is called off here, and said.
         */
        fun cutOff(host: MainActivity) {
            val left = running
            if (left != null && left.host !== host && left.host.isDestroyed) {
                // One that had ended only goes.
                if (left.over || left.settled) left.close()
                else {
                    // Answered before: its pair stands and nothing is said.
                    val had = left.callOff()
                    left.close()
                    if (!had) host.toast(Strings.Sync.STOPPED)
                }
            } else if (SystemClock.elapsedRealtime() - lostAt < LOST_SAY_MS) {
                // Its card's tick came first and called it off as the old window went.
                host.toast(Strings.Sync.STOPPED)
            }
            lostAt = Long.MIN_VALUE / 2
        }

        /** When a pairing was last called off because its window was gone; a new window within LOST_SAY_MS says so. */
        private var lostAt = Long.MIN_VALUE / 2
        private const val LOST_SAY_MS = 10_000L

        /**
         * The answered pairing whose search still goes on; null once it has ended and its result is kept. Until then no
         * jump or other pairing begins: the search holds the sync thread, the voice and the sound, and a jump would read
         * the pair before its last save.
         */
        @Volatile private var behind: PairingCard? = null

        /** A pairing is under way (main thread): not once ended, but an answered one until its search ends too. */
        private val busy: Boolean get() = (running?.let { !it.over } ?: false) || behind != null

        /**
         * What to say to a jump or pairing asked for while one is under way (null when none is): pairing another book,
         * or, in the pair just answered, still finishing.
         */
        fun busyLine(bookId: String?, audioId: String?): String? {
            if (!busy) return null
            val b = behind
            return if (b != null && (b.book.id == bookId || b.audio.id == audioId)) Strings.Sync.FINISHING else Strings.Sync.BUSY
        }

        /** Pairs `book` with `audio` in a card over the screens; with one under way already, says so instead. */
        fun start(host: MainActivity, book: BookRecord, audio: AudiobookRecord) {
            if (running != null || behind != null) { host.toast(busyLine(book.id, audio.id) ?: Strings.Sync.BUSY); return }
            // A window made again from now on asks whether a pairing went with its old one.
            host.app.windowMade = ::cutOff
            PairingCard(host, book, audio).also { running = it }.begin()
        }

        /** How long a task on the store's thread is waited for. */
        private const val SAVE_WAIT_MS = 10_000L
        /** Fewer sentences than this are not a book to match. */
        private const val MIN_SENTENCES = 10
        /** Android's own screen for its text-to-speech engines and voices. */
        private const val VOICE_SETTINGS = "com.android.settings.TTS_SETTINGS"
        private const val TICK_MS = 1000L
        /** The bar's creep through a place, in seconds: the first (it may take most of the minute), then each other. */
        private const val FIRST_PLACE_S = 45.0
        private const val PLACE_S = 4.0
        /** How long the result stays on the card while Libri is on the screen, and how often that is looked at. */
        private const val RESULT_MS = 4000L
        private const val SEEN_STEP_MS = 250L
    }
}

/** The card is no key: it only keeps touches from the screen under it, and TalkBack reaches its own key. */
@SuppressLint("ClickableViewAccessibility")
private fun swallowTouches(v: View) = v.setOnTouchListener { _, _ -> true }
