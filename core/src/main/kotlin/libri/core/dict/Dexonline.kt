package libri.core.dict

import libri.core.library.uriComponent
import libri.core.util.Json
import java.io.IOException

/*
 * dexonline.ro for Romanian words: one definition per dictionary it holds (DEX, NODEX, MDA...). Asked only when the
 * reader looks a word up.
 */

private const val DEXONLINE_ORIGIN = "https://dexonline.ro"
const val DEXONLINE_NAME = "dexonline.ro"

/** At most this many dictionaries' definitions in one answer. */
private const val MAX_SOURCES = 6
private const val TIMEOUT_MS = 8000L

/** dexonline's parsed JSON as one block: each dictionary's name as a label, its definition under it. */
fun dexonlineMarkup(json: Any?): String? {
    val defs = (json as? Map<*, *>)?.get("definitions") as? List<*> ?: return null
    val seen = HashSet<String>()
    val parts = ArrayList<String>()
    for (raw in defs) {
        val definition = raw as? Map<*, *> ?: continue
        val html = definition["htmlRep"] as? String
        if (html == null || html.isBlank()) continue
        val source = (definition["sourceName"] as? String)?.trim() ?: ""
        if (source in seen) continue
        seen.add(source)
        parts.add("<dt>${escapeHtml(source.ifEmpty { "Definiție" })}</dt><dd>$html</dd>")
        if (parts.size >= MAX_SOURCES) break
    }
    return if (parts.isNotEmpty()) "<dl>${parts.joinToString("")}</dl>" else null
}

/** Looks a Romanian word up; null with no definition, throws when unreachable or slow. Blocks: call off the main thread. */
fun lookupDexonline(word: String, fetch: FetchLike): WebEntry? {
    for (name in lookupOrder(word)) {
        val response = fetch.get("$DEXONLINE_ORIGIN/definitie/${uriComponent(name)}/json", mapOf("accept" to "application/json"), TIMEOUT_MS)
        if (response.status == 404) continue
        if (!response.ok) throw IOException("dexonline: ${response.status}")
        val markup = dexonlineMarkup(Json.parse(response.body))
        if (markup != null) return WebEntry(markup, "", DEXONLINE_NAME)
    }
    return null
}
