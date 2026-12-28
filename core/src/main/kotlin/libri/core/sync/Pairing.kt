package libri.core.sync

import libri.core.BookFormat
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.platform.Storage
import libri.core.util.Hash
import libri.core.util.Record
import libri.core.util.keepUnknown
import java.util.Locale
import kotlin.math.abs

/**
 * A book and an audiobook read and heard at one place: what pairing found, so a jump starts quickly. The book's text is
 * not kept, only each section's length in characters, so a place leads to the one section whose text is needed.
 */
class Pairing(
    val audioId: String,
    val bookId: String,
    val made: Long,
    /** The band number taken for the narrator (Search.alpha). */
    val alpha: Double,
    /** The phone's voice it was matched with, by name, the language it read, and its characters a second. */
    val voice: String,
    val language: String,
    val cps: Double,
    /** Characters into the book against seconds into the audiobook: pairing's, and every jump's since. */
    val places: List<Known.Place>,
    /** Each section's characters as the search counts them (each sentence's length plus one). */
    val sections: List<Int>,
    /** The files as they were matched: when either changes, it is matched again. */
    val bookKey: String,
    val audioKey: String,
    /** The voice map learned at pairing's first place (81 numbers); null when none was. */
    val voiceMap: FloatArray? = null,
    /**
     * Matched by the sound alone, whole (core's beads): where every sentence is read is in a file of its own (a BeadMap,
     * named by [audioId]), and [voice], [places] and the rest of the voice's own are empty.
     */
    val mapped: Boolean = false,
    /**
     * Each file's length in ms as it was matched: every second of the pair counts by these, whatever the player learns
     * since ([asMatched]), and [audioKey] is then of the files' addresses alone. Empty for a pair made before they were
     * kept, whose key holds the lengths themselves.
     */
    val lengths: List<Long> = emptyList(),
    /** A pair by the voice whose book the sound alone was tried with too, and could not place: no reading along in it. */
    val soundTried: Boolean = false,
) {
    /** Made before the sound was tried first: paired again by it, the book can be read along in. */
    val older: Boolean get() = !mapped && !soundTried

    fun withPlaces(places: List<Known.Place>) = Pairing(audioId, bookId, made, alpha, voice, language, cps, places, sections, bookKey, audioKey, voiceMap, mapped, lengths, soundTried)

    fun withLengths(audioKey: String, lengths: List<Long>) = Pairing(audioId, bookId, made, alpha, voice, language, cps, places, sections, bookKey, audioKey, voiceMap, mapped, lengths, soundTried)

    fun triedBySound() = Pairing(audioId, bookId, made, alpha, voice, language, cps, places, sections, bookKey, audioKey, voiceMap, mapped, lengths, true)

    /**
     * The pair for the book under its new id and file key (BookRecord.fileKey: id, size and time). `was` is the key its
     * file had till now: a pair matched with that file is matched with this one, whatever time the move gave it; one that
     * had come loose before takes the new id alone and stays loose.
     */
    fun withBook(id: String, was: String, key: String) = Pairing(audioId, id, made, alpha, voice, language, cps, places, sections,
        if (bookKey == was) key else if (bookKey.startsWith("$bookId-")) id + bookKey.substring(bookId.length) else bookKey, audioKey, voiceMap, mapped, lengths, soundTried)
}

/** An audiobook's files by their addresses, in order: the key of a pair that keeps its lengths. */
fun filesKey(a: AudiobookRecord): String = Hash.of("files|" + a.tracks.joinToString("|") { it.uri })

/** The key pairs had before they kept their lengths: each file's address and length. */
fun lengthsKey(a: AudiobookRecord, lengths: List<Long> = a.tracks.map { it.durationMs }): String =
    Hash.of(a.tracks.zip(lengths).joinToString("|") { (t, ms) -> "${t.uri}:$ms" })

/** The audiobook with its files as long as `pair` was matched with, whatever the player has learned since; null when they are other files. */
fun asMatched(pair: Pairing, a: AudiobookRecord): AudiobookRecord? = when {
    pair.lengths.isEmpty() -> a.takeIf { lengthsKey(a) == pair.audioKey }
    pair.lengths.size != a.tracks.size || filesKey(a) != pair.audioKey -> null
    else -> a.withLengths(pair.lengths)
}

/**
 * A pair made before lengths were kept, whose key the player broke by learning another length for a file: the pair with the
 * lengths it was matched with, or null when they cannot be told. `measured` gives each file's length as pairing measures
 * it, `mapMs` how long the sound of its map is (0: none). Exact where a mixture of the two lengths of each file gives
 * the old key; else, for a map, the mixture nearest its own length, if that is within [NEAR_MS] of it.
 */
fun healed(pair: Pairing, a: AudiobookRecord, mapMs: Long, measured: (uri: String) -> Long): Pairing? {
    if (pair.lengths.isNotEmpty()) return null
    val now = a.tracks.map { it.durationMs }
    if (lengthsKey(a) == pair.audioKey) return if (now.all { it > 0 }) pair.withLengths(filesKey(a), now) else null
    // One file: it is as long as its map.
    if (now.size == 1 && mapMs > 0) return if (abs(now[0] - mapMs) <= NEAR_MS) pair.withLengths(filesKey(a), listOf(mapMs)) else null
    val other = a.tracks.map { measured(it.uri) }
    if (now.indices.any { now[it] <= 0 && other[it] <= 0 }) return null
    val differ = now.indices.filter { other[it] > 0 && other[it] != now[it] }.take(MIXED)
    val mixtures = (0 until (1 shl differ.size)).map { bits ->
        now.toMutableList().also { l -> for ((k, i) in differ.withIndex()) if (bits shr k and 1 == 1) l[i] = other[i] }
    }
    val exact = mixtures.firstOrNull { lengthsKey(a, it) == pair.audioKey }
    val found = exact ?: mixtures.takeIf { mapMs > 0 }?.minByOrNull { abs(it.sum() - mapMs) }?.takeIf { abs(it.sum() - mapMs) <= NEAR_MS && it.all { ms -> ms > 0 } }
    return found?.let { pair.withLengths(filesKey(a), it) }
}

private const val NEAR_MS = 3000L
/** Files whose two lengths are tried both ways: 4,096 mixtures. */
private const val MIXED = 12

/**
 * The pairs, one book with one audiobook, kept in the settings store under one key. Calls block; not on the main thread.
 * A pair with neither a voice nor a map is not read.
 */
class Pairings(private val storage: Storage) {
    fun of(audioId: String): Pairing? = list().firstOrNull { it.audioId == audioId }

    fun forBook(bookId: String): Pairing? = list().firstOrNull { it.bookId == bookId }

    /** An audiobook has one book and a book one audiobook, so a pair either had before goes. */
    @Synchronized fun save(p: Pairing) {
        keep(list().filter { it.audioId != p.audioId && it.bookId != p.bookId } + p)
        if (p.voice.isNotEmpty()) keepBand(p.voice, p.alpha)
    }

    /**
     * The band number the voice's last pair was kept with, tried first by its next pairing (Search.pair's `last`). Kept
     * by the voice's name under a key of its own, so it outlives the pair.
     */
    fun lastBand(voice: String): Double? = (storage.get(Storage.SETTINGS, BANDS) as? Map<*, *>)?.let { (it[voice] as? Number)?.toDouble() }

    private fun keepBand(voice: String, alpha: Double) {
        try {
            val kept = (storage.get(Storage.SETTINGS, BANDS) as? Map<*, *>).orEmpty().mapNotNull { (k, v) -> if (k is String && v is Number) k to v.toDouble() else null }
            storage.put(Storage.SETTINGS, BANDS, linkedMapOf<String, Any?>().apply { putAll(kept); put(voice, alpha) })
        } catch (e: Exception) {
            // Silent on purpose: only a help to the next pairing; the pair itself is kept, and a failing store tells its
            // caller there.
        }
    }

    @Synchronized fun unpair(audioId: String) = keep(list().filter { it.audioId != audioId })

    /** The places known after a jump. */
    @Synchronized fun places(audioId: String, places: List<Known.Place>) {
        val p = of(audioId) ?: return
        keep(list().map { if (it.audioId == audioId) p.withPlaces(places) else it })
    }

    /** The pair's own lengths found again ([healed]): kept under its new key, unless it is another pairing's by now. */
    @Synchronized fun healed(pair: Pairing) {
        if (of(pair.audioId)?.made == pair.made) keep(list().map { if (it.audioId == pair.audioId) it.withLengths(pair.audioKey, pair.lengths) else it })
    }

    /** The sound alone could not place the pair's book: the pair stays as it is, and is not offered to be paired again. */
    @Synchronized fun soundTried(audioId: String, made: Long) = keep(list().map { if (it.audioId == audioId && it.made == made) it.triedBySound() else it })

    /**
     * A pairing answered at its third place has ended: the pair kept at the answer (made at `answered`) becomes `end`,
     * keeping its book's id and key (a rename since may have changed them). A pair unpaired or made anew since is left
     * as it is: false.
     */
    @Synchronized fun ended(answered: Long, end: Pairing): Boolean {
        val p = of(end.audioId)?.takeIf { it.made == answered } ?: return false
        val now = Pairing(p.audioId, p.bookId, end.made, end.alpha, end.voice, end.language, end.cps, end.places, end.sections, p.bookKey, end.audioKey,
            end.voiceMap, end.mapped, end.lengths, end.soundTried)
        keep(list().map { if (it.audioId == p.audioId) now else it })
        keepBand(now.voice, now.alpha)
        return true
    }

    /** A book renamed or moved in its folder, which gives it a new id and its file another key: its pair follows it. */
    @Synchronized fun relinked(from: String, was: String, to: String, key: String) {
        val pairs = list()
        if (pairs.none { it.bookId == from }) return
        keep(pairs.filter { it.bookId != to }.map { if (it.bookId == from) it.withBook(to, was, key) else it })
    }

    /** The book's file has another key and the same text, section by section: matched with it as before. */
    @Synchronized fun sameText(pair: Pairing, key: String) {
        if (of(pair.audioId)?.made == pair.made) keep(list().map { if (it.audioId == pair.audioId) it.withBook(it.bookId, it.bookKey, key) else it })
    }

    /** A book or an audiobook removed: its pair goes. A missing file keeps its pair. */
    @Synchronized fun removed(bookId: String?, audioId: String?) = keep(list().filter { it.bookId != bookId && it.audioId != audioId }, bookId, audioId)

    fun list(): List<Pairing> = stored().mapNotNull(::parse)

    private fun stored(): List<*> = storage.get(Storage.SETTINGS, KEY) as? List<*> ?: emptyList<Any?>()

    /**
     * What a later version wrote is kept: its fields in a pair that is still the one it wrote them in, and the pairs this
     * version cannot read, but those of a book or an audiobook that has another pair now or is removed (`bookId`, `audioId`).
     */
    private fun keep(pairs: List<Pairing>, bookId: String? = null, audioId: String? = null) {
        val stored = stored()
        val was = stored.mapNotNull { v -> parse(v)?.let { (it.audioId to it.made) to v } }.toMap()
        val books = pairs.mapTo(hashSetOf(bookId)) { it.bookId }
        val audios = pairs.mapTo(hashSetOf(audioId)) { it.audioId }
        val unread = stored.filter { v -> v is Map<*, *> && parse(v) == null && v["bookId"] !in books && v["audioId"] !in audios }
        storage.put(Storage.SETTINGS, KEY, pairs.map { keepUnknown(was[it.audioId to it.made], fields(it), FIELDS) } + unread)
    }

    companion object {
        /** The settings key all pairs are kept under. */
        const val KEY = "pairs"
        private const val BANDS = "pairBands"
        /** A pair's fields this version writes ([fields]). */
        private val FIELDS = setOf("audioId", "bookId", "made", "alpha", "voice", "language", "cps", "places", "sections", "bookKey", "audioKey", "voiceMap",
            "mapped", "lengths", "soundTried")

        /**
         * The pairs of a library file brought in (`theirs`) with this phone's (`mine`), both as kept: mine stay, and of
         * theirs those whose book and audiobook have none here are added.
         */
        fun joined(mine: Any?, theirs: Any?): List<Any?> {
            val here = mine as? List<*> ?: emptyList<Any?>()
            fun ids(key: String) = here.mapNotNullTo(HashSet()) { (it as? Map<*, *>)?.get(key) }
            val audios = ids("audioId")
            val books = ids("bookId")
            return here + (theirs as? List<*> ?: emptyList<Any?>()).filter { p -> p is Map<*, *> && p["audioId"] !in audios && p["bookId"] !in books }
        }

        private fun fields(p: Pairing): Map<String, Any?> = linkedMapOf(
            "audioId" to p.audioId, "bookId" to p.bookId, "made" to p.made, "alpha" to p.alpha, "voice" to p.voice,
            "language" to p.language, "cps" to p.cps,
            "places" to p.places.map { linkedMapOf("ch" to it.ch, "t" to it.t) },
            "sections" to p.sections, "bookKey" to p.bookKey, "audioKey" to p.audioKey,
        ).apply { p.voiceMap?.let { m -> put("voiceMap", m.map { it.toDouble() }) }; if (p.mapped) put("mapped", true); if (p.lengths.isNotEmpty()) put("lengths", p.lengths); if (p.soundTried) put("soundTried", true) }

        private fun parse(value: Any?): Pairing? {
            val r = Record.of(value) ?: return null
            val audioId = r.string("audioId")
            val bookId = r.string("bookId")
            val voice = r.string("voice")
            if (audioId.isEmpty() || bookId.isEmpty()) return null
            val mapped = (value as? Map<*, *>)?.get("mapped") == true
            if (voice.isEmpty() && !mapped) return null
            val places = r.list("places").mapNotNull { v ->
                val place = Record.of(v) ?: return@mapNotNull null
                if (!place.has("ch") || !place.has("t")) return@mapNotNull null
                Known.Place(place.number("ch"), place.number("t"))
            }
            val sections = r.list("sections").mapNotNull { (it as? Number)?.toInt()?.takeIf { n -> n >= 0 } }
            if (sections.isEmpty()) return null
            val lengths = r.list("lengths").mapNotNull { (it as? Number)?.toLong()?.takeIf { ms -> ms > 0 } }
            // 81 numbers, else none.
            val map = r.list("voiceMap").mapNotNull { (it as? Number)?.toFloat() }.takeIf { it.size == 81 }?.toFloatArray()
            return Pairing(audioId, bookId, r.long("made"), r.number("alpha", 1.0), voice, r.string("language"), r.number("cps", SYNC_CPS),
                places, sections, r.string("bookKey"), r.string("audioKey"), map, mapped, lengths, (value as? Map<*, *>)?.get("soundTried") == true)
        }
    }
}

/**
 * More of the book's characters to a second of the recording than any reading of the whole book goes at (a fast one
 * reads some 20): such an audiobook holds a part of the book, and no pairing could match the two.
 */
const val MOST_CHARS_A_SECOND = 60.0

/** Whether a recording `seconds` long can be a reading of a whole book of `chars` characters (its notes left out). */
fun readsWholeBook(chars: Long, seconds: Double): Boolean = seconds <= 0.0 || chars / seconds <= MOST_CHARS_A_SECOND

/** Books of text: a PDF or a comic has no text to read aloud. */
val PAIRED_FORMATS = setOf(BookFormat.EPUB, BookFormat.FB2, BookFormat.FBZ, BookFormat.MOBI)

/**
 * The books an audiobook may be paired with: those sharing the most title and author words first, then by when last
 * opened. Only books of text, none removed.
 */
fun likelyBooks(audio: AudiobookRecord, books: List<BookRecord>): List<BookRecord> {
    val heard = titleWords(audio.title + " " + audio.author)
    val candidates = books.filter { it.format in PAIRED_FORMATS && !it.removed }
    val shared = candidates.associateWith { b -> titleWords(b.title + " " + b.author).count { it in heard } }
    return candidates.sortedWith(compareByDescending<BookRecord> { shared[it] ?: 0 }.thenByDescending { it.opened ?: 0L })
}

/** As [likelyBooks], the other way. */
fun likelyAudiobooks(book: BookRecord, all: List<AudiobookRecord>): List<AudiobookRecord> {
    val read = titleWords(book.title + " " + book.author)
    val candidates = all.filter { !it.removed }
    val shared = candidates.associateWith { a -> titleWords(a.title + " " + a.author).count { it in read } }
    return candidates.sortedWith(compareByDescending<AudiobookRecord> { shared[it] ?: 0 }.thenByDescending { it.opened ?: 0L })
}

/** Lowercased words of three letters or more. */
fun titleWords(text: String): Set<String> =
    text.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }.toSet()
