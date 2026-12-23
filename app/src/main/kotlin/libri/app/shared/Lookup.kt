package libri.app.shared

import libri.app.kit.Strings
import libri.app.shell.Threads
import libri.core.dict.FetchLike
import libri.core.dict.FetchResult
import libri.core.dict.ROMANIAN
import libri.core.dict.ROMANIAN_ON_ENGLISH
import libri.core.dict.ROMANIAN_WIKTIONARY_NAME
import libri.core.dict.ROMANIAN_WIKTIONARY_ORIGIN
import libri.core.dict.WIKTIONARY_NAME
import libri.core.dict.WebEntry
import libri.core.dict.baseLanguage
import libri.core.dict.cleanSelection
import libri.core.dict.definitionsWiki
import libri.core.dict.formBase
import libri.core.dict.lookupCandidates
import libri.core.dict.lookupDexonline
import libri.core.dict.lookupWiktionary
import libri.core.dict.lookupWiktionaryPage
import libri.core.dict.lookupWiktionaryAnyLanguage
import libri.core.dict.languageName
import libri.core.dict.pageLanguage
import libri.core.dict.wikiName
import libri.core.dict.wikiOrigin
import libri.core.dict.wiktionaryMarkup
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The dictionary's lookup, online only. The word is taken to be in the book's language; definitions come in the
 * language Settings › Dictionary asks for (`definitionsIn`). Romanian in Romanian: dexonline.ro, then Romanian
 * Wiktionary, then English Wiktionary's Romanian section; another language on its own Wiktionary, then English
 * Wiktionary's section; in English, the short definitions and the full page asked at once, the full one coming after by
 * `better`. A word with no entry is tried as plainer forms, then as English, then in any language. The last
 * [CACHE_SIZE] full entries are kept in memory, and the words not found. [look] answers on the main thread.
 */
class Lookup(private val threads: Threads, private val network: FetchLike, private val definitionsIn: () -> String) {
    /**
     * One look-up's asks: counted, and stopped once another look-up starts or the popup closes ([cancel]); unchecked, a
     * word not found would go on through some thirty asks after the popup had closed.
     */
    internal class Ask(val run: Int) {
        val used = AtomicInteger()
        /** A dictionary did not answer, or the look-up was left: that nothing was found tells nothing. */
        @Volatile var unsure = false
    }
    /** A look-up stopped by its budget or left: not a failure of the dictionary, a word not found. */
    private class Enough(message: String) : IOException(message)
    @Volatile private var run = 0
    private val asking = ThreadLocal<Ask?>()

    /** Every ask of the dictionaries goes through here: the look-up's budget and whether it is still wanted. */
    private val fetch = object : FetchLike {
        override fun get(url: String, headers: Map<String, String>, timeoutMs: Long): FetchResult {
            val ask = asking.get()
            if (ask != null) {
                if (ask.run != run) { ask.unsure = true; throw Enough("The look-up was left.") }
                if (ask.used.incrementAndGet() > MOST_ASKS) throw Enough("Asked enough for one word.")
            }
            return network.get(url, headers, timeoutMs)
        }
    }

    /** The look-up under way stops asking (the popup closed). */
    fun cancel() { run++ }

    /** What the card shows: an entry and where it came from, or not found (with a note when nothing could be reached). */
    sealed class Result {
        abstract val query: String
        class Found(override val query: String, val source: String, val phonetic: String, val markup: String) : Result()
        class NotFound(override val query: String, val note: String? = null) : Result()
    }

    private class Answer(val entry: WebEntry?, val failed: Boolean, val full: Boolean)

    private val cache = object : LinkedHashMap<String, WebEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, WebEntry>?): Boolean = size > CACHE_SIZE
    }

    /** Words every dictionary answered without, until Libri closes: not asked for again. */
    private val missing = object : LinkedHashMap<String, Unit>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?): Boolean = size > MOST_MISSING
    }

    /** Looks `word` up as `language` (the book's); `done` gets the answer, `better` the full entry when it comes after. */
    fun look(word: String, language: String?, done: (Result) -> Unit, better: (Result) -> Unit) {
        val ask = Ask(++run)
        threads.network {
            val result = answer(ask, word, language, better)
            threads.main { done(result) }
        }
    }

    /** The look-up itself, on the calling thread, held to [ask]'s budget: what [look] hands to `done`. */
    internal fun answer(ask: Ask, word: String, language: String?, better: (Result) -> Unit): Result {
        val query = cleanSelection(word)
        val key = "${baseLanguage(language)}>${definitionsIn()}:$query"
        if (synchronized(missing) { missing[key] } != null) return Result.NotFound(query)
        asking.set(ask)
        val result = try {
            val own = inLanguage(word, language, better)
            if (own is Result.Found || (own as Result.NotFound).note != null) own
            else {
                val english = if (baseLanguage(language).ifEmpty { "en" } == "en") own else inLanguage(word, "en", better)
                if (english is Result.Found) english else anyLanguage(word, language) ?: own
            }
        } catch (e: Exception) {
            failure(e)
            Result.NotFound(query, if (e is Enough) null else failedNote())
        }
        asking.set(null)
        if (result is Result.NotFound && result.note == null && !ask.unsure) synchronized(missing) { missing[key] = Unit }
        return result
    }

    /** The last try (a German word in an English book): any language English Wiktionary has the word in; null when none. */
    private fun anyLanguage(word: String, language: String?): Result? {
        val query = cleanSelection(word)
        if (query.isEmpty()) return null
        val found = lookupWiktionaryAnyLanguage(query, fetch, 6000, setOf(baseLanguage(language).ifEmpty { "en" }, "en")) ?: return null
        val name = languageName(found.first, "en")
        return Result.Found(query, WIKTIONARY_NAME, "", "<p><i>" + name.replace("&", "&amp;").replace("<", "&lt;") + "</i></p>" + wiktionaryMarkup(found.second))
    }

    private fun inLanguage(word: String, language: String?, better: (Result) -> Unit): Result {
        val first = lookOne(word, language, better)
        if (first is Result.Found || (first as Result.NotFound).note != null) return first
        val tried = hashSetOf(first.query)
        // Four forms at most, or seven for a word of hyphened parts, whose parts come after its whole forms.
        val most = if (first.query.any { it == '-' || it == '‐' || it == '‑' }) 7 else 4
        for (form in lookupCandidates(word)) {
            val query = cleanSelection(form)
            if (!tried.add(query)) continue
            if (tried.size > most) break
            val next = lookOne(form, language, better)
            if (next is Result.Found || (next as Result.NotFound).note != null) return next
        }
        return first
    }

    private fun lookOne(word: String, language: String?, better: (Result) -> Unit): Result {
        val query = cleanSelection(word)
        if (query.isEmpty()) return Result.NotFound(query)
        val wordLanguage = baseLanguage(language).ifEmpty { "en" }
        val wiki = definitionsWiki(definitionsIn(), wordLanguage)
        val key = "$wordLanguage>$wiki:$query"
        synchronized(cache) { cache[key] }?.let { return found(query, it) }
        val englishLanguage = if (wordLanguage == "ro") ROMANIAN_ON_ENGLISH else pageLanguage("en", wordLanguage)
        val englishPage = { sounded(lookupWiktionaryPage(query, fetch, 10000, englishLanguage)) { lookupWiktionaryPage(it, fetch, 10000, englishLanguage) } }
        val answer: Answer = when {
            wordLanguage == "ro" && wiki == "ro" -> preferred(
                { lookupDexonline(query, fetch) },
                {
                    sounded(lookupWiktionaryPage(query, fetch, 10000, ROMANIAN, ROMANIAN_WIKTIONARY_ORIGIN)?.copy(source = ROMANIAN_WIKTIONARY_NAME)) {
                        lookupWiktionaryPage(it, fetch, 10000, ROMANIAN, ROMANIAN_WIKTIONARY_ORIGIN)
                    }
                },
                englishPage,
            )
            wiki != "en" -> {
                val own = pageLanguage(wiki, wordLanguage)
                preferred({
                    sounded(lookupWiktionaryPage(query, fetch, 10000, own, wikiOrigin(wiki))?.copy(source = wikiName(wiki))) {
                        lookupWiktionaryPage(it, fetch, 10000, own, wikiOrigin(wiki))
                    }
                }, englishPage)
            }
            else -> firstOfTwo(englishPage, { lookupWiktionary(query, fetch, 6000, wordLanguage)?.let { WebEntry(wiktionaryMarkup(it), "") } }) { full ->
                synchronized(cache) { cache[key] = full }
                threads.main { better(found(query, full)) }
            }
        }
        val entry = answer.entry ?: return Result.NotFound(query, if (answer.failed) failedNote() else null)
        if (answer.full) synchronized(cache) { cache[key] = entry }
        return found(query, entry)
    }

    private fun found(query: String, e: WebEntry) = Result.Found(query, e.source ?: WIKTIONARY_NAME, e.phonetic, e.markup)

    /**
     * A form's entry with no pronunciation of its own ("fabrics") given its base word's, after that word ("fabric
     * /ˈfæbɹɪk/"), from the base's page on the same Wiktionary ([page]). Otherwise as it came.
     */
    private fun sounded(entry: WebEntry?, page: (String) -> WebEntry?): WebEntry? {
        if (entry == null || entry.phonetic.isNotEmpty()) return entry
        val base = formBase(entry.markup) ?: return entry
        val sound = try { page(base)?.phonetic } catch (e: Exception) { null }
        return if (sound.isNullOrEmpty()) entry else entry.copy(phonetic = "$base $sound")
    }

    /**
     * The first of `pages`, in order, that has the word. Failed only when none could be reached: one that answered without
     * the word, or stopped for the budget (Enough), is not a failure.
     */
    private fun preferred(vararg pages: () -> WebEntry?): Answer {
        var allFailed = true
        for (page in pages) {
            try {
                page()?.let { return Answer(it, false, true) }
                allFailed = false
            } catch (e: Exception) {
                failure(e)
                if (e is Enough) allFailed = false
            }
        }
        return Answer(null, allFailed, true)
    }

    /**
     * The full page and the short definitions asked at once: whichever brings an entry first is the answer. When the
     * short one wins, `laterFull` gets the full entry once it comes.
     */
    private fun firstOfTwo(page: () -> WebEntry?, short: () -> WebEntry?, laterFull: (WebEntry) -> Unit): Answer {
        val lock = Object()
        var answer: Answer? = null
        var pending = 2
        var errors = 0
        val settled = CountDownLatch(1)
        fun settle(entry: WebEntry?, error: Boolean, full: Boolean) = synchronized(lock) {
            pending--
            if (error) errors++
            if (answer == null && entry != null) { answer = Answer(entry, false, full); settled.countDown() }
            else if (answer != null && full && entry != null && answer?.full == false) laterFull(entry)
            else if (answer == null && pending == 0) { answer = Answer(null, errors == 2, full); settled.countDown() }
        }
        val ask = asking.get()
        threads.network {
            asking.set(ask)
            try { settle(page(), false, true) } catch (e: Exception) { failure(e); settle(null, e !is Enough, true) } finally { asking.set(null) }
        }
        try { settle(short(), false, false) } catch (e: Exception) { failure(e); settle(null, e !is Enough, false) }
        settled.await(15, TimeUnit.SECONDS)
        return synchronized(lock) { answer } ?: Answer(null, true, false)
    }

    /** Why the last ask failed, as the fetch said it: a site that answered with an error names its status. */
    @Volatile private var lastFailure: String? = null

    private fun failure(e: Exception) {
        if (e is Enough) return
        lastFailure = e.message
        asking.get()?.unsure = true
    }

    /**
     * What a failed look-up says: the dictionary's error status when it answered with one, else that it could not be
     * reached ("could not be reached" alone tells nothing when the phone is online).
     */
    private fun failedNote(): String {
        val status = Regex("(answered|dexonline:) (\\d{3})").find(lastFailure ?: "")?.groupValues?.get(2)?.toIntOrNull()
        return if (status != null) Strings.Dictionary.refused(status) else Strings.Dictionary.NOT_REACHED
    }

    private companion object {
        const val CACHE_SIZE = 150
        const val MOST_MISSING = 500
        /** The most asks one look-up makes: the word and a few plainer forms (each its page and short definitions), English, any language. */
        const val MOST_ASKS = 12
    }
}
