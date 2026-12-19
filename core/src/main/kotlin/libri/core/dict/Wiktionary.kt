package libri.core.dict

import libri.core.library.uriComponent
import libri.core.util.Json
import libri.core.util.jsTrim
import java.io.IOException
import java.io.InterruptedIOException

/*
 * Definitions from Wiktionary's REST API (CC BY-SA), as the popup opens and only while lookups are on: the short ones
 * from English Wiktionary, the whole entry from any. Only the selected words are sent, with no referrer or cookies. The
 * HTML is for the dictionary card, which keeps only safe markup.
 */

private const val WIKTIONARY_ORIGIN = "https://en.wiktionary.org"
const val WIKTIONARY_NAME = "Wiktionary (CC BY-SA)"
const val ROMANIAN_WIKTIONARY_ORIGIN = "https://ro.wiktionary.org"
const val ROMANIAN_WIKTIONARY_NAME = "Wikționar (CC BY-SA)"

data class WiktionarySense(
    /** HTML. */
    val definition: String,
    /** HTML. */
    val examples: List<String>,
)

data class WiktionaryEntry(val partOfSpeech: String, val senses: List<WiktionarySense>)

class FetchResult(val status: Int, val body: String) {
    val ok: Boolean get() = status in 200..299
}

/**
 * The network, passed in. A call blocks (call off the main thread) and sends only the headers given: no cookies, no
 * referrer. It returns any status (404 included); it throws an IOException when the site cannot be reached, and an
 * InterruptedIOException when no answer came in `timeoutMs`.
 */
fun interface FetchLike {
    fun get(url: String, headers: Map<String, String>, timeoutMs: Long): FetchResult
}

private fun restUrl(origin: String, kind: String, word: String): String =
    "$origin/api/rest_v1/page/$kind/${uriComponent(word.replace(" ", "_"))}?redirect=true"

private fun str(v: Any?): String = v as? String ?: ""

private fun listIn(v: Any?): List<Any?> = v as? List<Any?> ?: emptyList()

private fun parseSense(raw: Any?): WiktionarySense? {
    val r = raw as? Map<*, *> ?: return null
    val definition = jsTrim(str(r["definition"]))
    return if (definition.isNotEmpty()) WiktionarySense(definition, listIn(r["examples"]).map(::str).filter { it.isNotEmpty() }.take(2)) else null
}

/** One language's entries of a REST "definition" response (English's by default; the keys are language codes). */
fun parseWiktionary(json: Any?, language: String = "en"): List<WiktionaryEntry> {
    val entries = ArrayList<WiktionaryEntry>()
    for (raw in listIn((json as? Map<*, *>)?.get(language))) {
        val r = raw as? Map<*, *> ?: continue
        val senses = listIn(r["definitions"]).mapNotNull(::parseSense)
        if (senses.isNotEmpty()) entries.add(WiktionaryEntry(str(r["partOfSpeech"]).ifEmpty { "Definition" }, senses))
    }
    return entries
}

/** One HTML block for the entries: part of speech, numbered senses, a few examples. */
fun wiktionaryMarkup(entries: List<WiktionaryEntry>): String {
    // One section per part of speech: Wiktionary lists some ("Symbol" for "a") many times over.
    val byPart = LinkedHashMap<String, MutableList<WiktionarySense>>()
    for (entry in entries) byPart.getOrPut(entry.partOfSpeech) { ArrayList() }.addAll(entry.senses)
    fun example(x: String) = "<li><i>$x</i></li>"
    fun sense(s: WiktionarySense) =
        "<li>${s.definition}${if (s.examples.isNotEmpty()) "<ul>${s.examples.joinToString("") { example(it) }}</ul>" else ""}</li>"
    val parts = byPart.map { (partOfSpeech, senses) -> "<dt>${escapeHtml(partOfSpeech)}</dt><dd><ol>${senses.joinToString("") { sense(it) }}</ol></dd>" }
    return "<dl>${parts.joinToString("")}</dl>"
}

/**
 * Page names to try: lower case first, so a sentence's first word gets the common word rather than a proper noun's
 * page, then as written (London); acronyms (NASA) as written first.
 */
fun lookupOrder(word: String): List<String> {
    val lower = word.lowercase()
    val acronym = word.length > 1 && word == word.uppercase() && word != lower
    return LinkedHashSet(if (acronym) listOf(word, lower) else listOf(lower, word)).filter { it.isNotEmpty() }
}

/**
 * The short definitions under the word's names to try (lookupOrder); null with none, throws when unreachable or slow.
 * Blocks.
 */
fun lookupWiktionary(word: String, fetch: FetchLike, timeoutMs: Long = 8000, language: String = "en"): List<WiktionaryEntry>? {
    for (name in lookupOrder(word)) {
        val response = fetch.get(restUrl(WIKTIONARY_ORIGIN, "definition", name), mapOf("accept" to "application/json"), timeoutMs)
        val entries = when {
            response.status == 404 -> emptyList()
            !response.ok -> throw IOException("Wiktionary answered ${response.status}.")
            else -> parseWiktionary(Json.parse(response.body), language)
        }
        if (entries.isNotEmpty()) return entries
    }
    return null
}

/**
 * For a word with no entry in the book's language nor English ("honig" in an English book): the first other language
 * (not in `skip`) English Wiktionary's short definitions have it in, with its entries; null with none, throws when
 * unreachable. Blocks: call off the main thread.
 */
fun lookupWiktionaryAnyLanguage(word: String, fetch: FetchLike, timeoutMs: Long = 8000, skip: Set<String> = emptySet()): Pair<String, List<WiktionaryEntry>>? {
    for (name in lookupOrder(word)) {
        val response = fetch.get(restUrl(WIKTIONARY_ORIGIN, "definition", name), mapOf("accept" to "application/json"), timeoutMs)
        if (response.status == 404) continue
        if (!response.ok) throw IOException("Wiktionary answered ${response.status}.")
        val json = Json.parse(response.body) as? Map<*, *> ?: continue
        for (key in json.keys) {
            val language = key as? String ?: continue
            if (language in skip) continue
            val entries = parseWiktionary(json, language)
            if (entries.isNotEmpty()) return Pair(language, entries)
        }
    }
    return null
}

/** An answer for the popup: markup to lay out and the first IPA (may be empty). */
data class WebEntry(
    val markup: String,
    val phonetic: String,
    /** The Wiktionary it came from, when not English Wiktionary. */
    val source: String? = null,
)

/** The whole entry from a Wiktionary page: null with none or no answer in time; throws when unreachable. Blocks. */
fun lookupWiktionaryPage(
    word: String,
    fetch: FetchLike,
    timeoutMs: Long,
    language: PageLanguage,
    origin: String = WIKTIONARY_ORIGIN,
): WebEntry? {
    for (name in lookupOrder(word)) {
        val response = try {
            fetch.get(restUrl(origin, "html", name), mapOf("accept" to "text/html"), timeoutMs)
        } catch (_: InterruptedIOException) {
            return null
        }
        if (response.status == 404) continue
        if (!response.ok) return null
        val entry = parseWiktionaryPage(response.body, language) ?: continue
        // Not a rhyme ("Rhymes: -ɒfs" is marked as IPA too).
        return WebEntry(richMarkup(entry, language), entry.ipa.firstOrNull { !it.startsWith("-") } ?: "")
    }
    return null
}
