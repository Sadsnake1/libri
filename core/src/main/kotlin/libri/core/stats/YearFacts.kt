package libri.core.stats

import libri.core.library.countAuthors

/* The Year board's line of facts, an icon each. */

object YearFactKind {
    const val READ = "read"
    const val LISTENED = "listened"
    const val AUTHORS = "authors"
}

data class YearFact(
    /** A YearFactKind. */
    val kind: String,
    val value: String,
    val label: String,
)

/** Read, listened (when any), authors; no average score. */
fun yearFacts(items: List<FinishedItem>): List<YearFact> {
    val audio = items.count { it.kind == FinishedKind.AUDIO }
    val facts = arrayListOf(YearFact(YearFactKind.READ, (items.size - audio).toString(), "read"))
    if (audio > 0) facts += YearFact(YearFactKind.LISTENED, audio.toString(), "listened")
    facts += YearFact(YearFactKind.AUTHORS, countAuthors(items) { it.author }.toString(), "authors")
    return facts
}
