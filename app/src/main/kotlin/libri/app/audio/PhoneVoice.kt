package libri.app.audio

import android.speech.tts.Voice
import libri.app.platform.OfflineVoice
import libri.app.shell.App
import libri.core.sync.SyncVoice
import libri.core.sync.VoiceQueue
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The search's voice for reading and listening at one place: the phone's offline voice for the book's language reading
 * one sentence at a time ([OfflineVoice.speak]), queued by core's VoiceQueue. Never on the main thread. [close] when the
 * pairing or the jump is over or called off.
 */
class PhoneVoice private constructor(private val engine: OfflineVoice, val voice: Voice, private val folder: File) : SyncVoice {
    private val queue = VoiceQueue({ sentence -> engine.speak(voice, sentence, folder) })

    override fun read(sentence: String): ShortArray = queue.read(sentence)

    override fun ahead(sentences: List<String>) = queue.ahead(sentences)

    override fun notAhead() = queue.notAhead()

    /** Ends the sentence being read and drops those waiting; the voice is not used again, [close] still lets it go. */
    fun stop() {
        queue.stop()
        engine.stop()
    }

    fun said(): OfflineVoice.Said = engine.said()

    /**
     * The phone's other offline voices for `language`, for pairing's first place: the first of each other country's,
     * then the rest; at most `most`.
     */
    fun otherNames(language: String, most: Int): List<String> {
        val all = engine.offlineVoices(language).filter { it.name != voice.name }
        val countries = HashSet<String>().apply { add(voice.locale.country) }
        val firsts = all.filter { countries.add(it.locale.country) }
        return (firsts + all.filter { it !in firsts }).take(most).map { it.name }
    }

    fun close() {
        engine.stop()
        queue.close(READY_MS)
        engine.close()
        folder.deleteRecursively()
    }

    companion object {
        /** How long the engine is waited for when it is started. */
        private const val READY_MS = 15_000L
        /** Where a voice writes the sentence it reads, in the app's cache; each other voice has one of its own. */
        private const val FOLDER = "sync-voice"

        /**
         * The engine started (on the main thread, as Android wants) and waited for, with the voice for `language` (ISO
         * 639): `wanted` by name when the phone still has it offline, else the best offline one. Null when the engine
         * does not answer or has none. Blocks; never on the main thread.
         */
        fun open(app: App, language: String, wanted: String? = null, folder: String = FOLDER): PhoneVoice? {
            val lock = Any()
            var made: OfflineVoice? = null
            var late = false
            val answered = AtomicReference<Boolean?>(null)
            val ready = CountDownLatch(1)
            app.threads.main {
                // Not made once the wait below has given up: nothing would close it.
                synchronized(lock) { if (!late) made = OfflineVoice(app) { ok -> answered.set(ok); ready.countDown() } }
            }
            ready.await(READY_MS, TimeUnit.MILLISECONDS)
            val engine = synchronized(lock) { late = true; made } ?: return null
            if (answered.get() != true) { engine.close(); return null }
            val voices = engine.offlineVoices(language)
            val voice = voices.firstOrNull { it.name == wanted } ?: voices.firstOrNull()
            if (voice == null) { engine.close(); return null }
            return PhoneVoice(engine, voice, File(app.cacheDir, folder))
        }
    }
}

/** The language a book is in, as an ISO 639 code ("en-GB" gives "en"). */
fun languageOf(tag: String): String = tag.substringBefore('-').substringBefore('_').trim().lowercase()

/**
 * Another offline voice for the language, for pairing's first place: its engine started only when first asked to read.
 * It reads nothing when the phone no longer has that voice, or once stopped. Never on the main thread.
 */
class LaterVoice(private val app: App, private val language: String, val name: String, private val folder: String) : SyncVoice {
    @Volatile private var opened: PhoneVoice? = null
    @Volatile private var stopped = false
    private var tried = false

    override fun read(sentence: String): ShortArray {
        if (stopped) return ShortArray(0)
        val v = opened ?: if (tried) null else {
            tried = true
            // The voice by its name only: open() falls back to the best one, which is the voice the pairing began with.
            PhoneVoice.open(app, language, name, folder)?.let { if (it.voice.name == name) it else { it.close(); null } }.also { opened = it }
        }
        // Stopped while it was opened: [stop] found no voice to stop.
        if (stopped) return ShortArray(0)
        return v?.read(sentence) ?: ShortArray(0)
    }

    /** Read ahead once opened: when pairing goes on with this voice, the other places' readings (core's Search.pair). */
    override fun ahead(sentences: List<String>) { if (!stopped) opened?.ahead(sentences) }

    override fun notAhead() { opened?.notAhead() }

    /** Ends a sentence being read now; nothing is read after. */
    fun stop() {
        stopped = true
        opened?.stop()
    }

    fun close() {
        opened?.close()
        opened = null
    }
}
