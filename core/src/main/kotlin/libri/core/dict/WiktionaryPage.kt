package libri.core.dict

import libri.core.util.JS_SPACE
import libri.core.util.JS_SPACE_RUN
import libri.core.util.jsTrim

/*
 * The rich Wiktionary entry from a page's Parsoid HTML (one <section> per heading): etymology, pronunciation, and each
 * part of speech with senses, examples and synonyms.
 */

data class RichSense(
    /** HTML. */
    val definition: String,
    /** HTML, a few at most. */
    val examples: List<String>,
    /** HTML lines such as "Synonyms: bottom, river bottom". */
    val nyms: List<String>,
)

data class RichPart(val partOfSpeech: String, val senses: List<RichSense>)

data class RichEntry(
    val ipa: List<String>,
    /** Pronunciation lines, plain text: the accent and the IPA, as "(UK) /ˈθaʊz(ə)nd/". */
    val pronunciation: List<String>,
    /** HTML paragraphs. */
    val etymology: List<String>,
    val parts: List<RichPart>,
)

private val PRONUNCIATION_LEFT_OUT = setOf("ul", "ol", "dl", "sup", "audio", "table")
private val IPA_WORD = Regex("(?<![A-Za-z0-9_])IPA(?![A-Za-z0-9_])$JS_SPACE*:?")
private val SPACE_BEFORE_STOP = Regex("$JS_SPACE+([,:;])")

/** A list item's own pronunciation text, without its sub-list, (key) links and the word "IPA"; null with no IPA. */
private fun pronunciationLine(li: HtmlElement): String? {
    val own = li.copy()
    for (sub in own.descendants().filter { it.tag in PRONUNCIATION_LEFT_OUT }) sub.remove()
    if (own.descendants().none { it.hasClass("IPA") }) return null
    val text = jsTrim(own.textContent.replace(IPA_WORD, "").replace(JS_SPACE_RUN, " ").replace(SPACE_BEFORE_STOP, "$1"))
    return text.ifEmpty { null }
}

/** Which language section of a Wiktionary page to read, and how that Wiktionary names its headings. */
data class PageLanguage(
    /** The language's heading text (its id has spaces as underscores); German's "Hund (Deutsch)" matches too. */
    val heading: String,
    val etymology: String,
    val pronunciation: String,
    /** The part-of-speech headings to read; null: any heading whose section has a numbered list of senses. */
    val parts: Set<String>?,
    val originLabel: String,
    val pronunciationLabel: String,
    /** German Wiktionary: the senses are the dd lines after a paragraph starting with this word ("Bedeutungen"). */
    val sensesAfter: String? = null,
    /** Headings whose numbered lists are not senses (references, idioms). */
    val skip: Set<String>? = null,
    /** Polish Wiktionary: no headings inside a language; the senses follow the field "znaczenia:". */
    val fieldSenses: String? = null,
    /** Greek Wiktionary: a part of speech with no numbered list has its senses as bullets. */
    val bullets: Boolean = false,
    /** Chinese Wiktionary mixes traditional and simplified pages: headings and labels are compared folded to one script. */
    val fold: ((String) -> String)? = null,
)

private val ENGLISH_PARTS: Set<String> = linkedSetOf(
    "Noun", "Proper noun", "Verb", "Adjective", "Adverb", "Pronoun", "Preposition", "Conjunction", "Interjection",
    "Determiner", "Article", "Numeral", "Particle", "Prefix", "Suffix", "Infix", "Phrase", "Prepositional phrase",
    "Proverb", "Idiom", "Contraction", "Abbreviation", "Initialism", "Acronym", "Symbol", "Letter", "Participle",
    // Chinese entries hold their senses under "Definitions".
    "Definitions",
)

val ENGLISH = PageLanguage(
    heading = "English",
    etymology = "Etymology",
    pronunciation = "Pronunciation",
    parts = ENGLISH_PARTS,
    originLabel = "Origin",
    pronunciationLabel = "Pronunciation",
)

/** Romanian words on English Wiktionary (English definitions). */
val ROMANIAN_ON_ENGLISH = ENGLISH.copy(heading = "Romanian")

/** Romanian words on Romanian Wiktionary (Romanian definitions). */
val ROMANIAN = PageLanguage(
    heading = "română",
    etymology = "Etimologie",
    pronunciation = "Pronunție",
    parts = linkedSetOf(
        "Substantiv", "Substantiv propriu", "Nume propriu", "Verb", "Adjectiv", "Adverb", "Pronume", "Prepoziție",
        "Conjuncție", "Interjecție", "Numeral", "Articol", "Locuțiune", "Locuțiune adverbială", "Locuțiune adjectivală",
        "Expresie", "Prefix", "Sufix", "Abreviere", "Participiu", "Simbol",
    ),
    originLabel = "Etimologie",
    pronunciationLabel = "Pronunție",
)

private const val MAX_SENSES = 10
private const val MAX_EXAMPLES = 2

private val SECTION_HEADINGS = setOf("h2", "h3", "h4", "h5", "h6")

/** A section's heading, "" for one without. */
private fun headingOf(section: HtmlElement): String {
    val h = section.firstElementChild
    return if (h != null && h.tag in SECTION_HEADINGS) jsTrim(h.textContent) else ""
}

private fun children(el: HtmlElement, tag: String): List<HtmlElement> = el.children.filter { it.tag == tag }

private val LISTS = setOf("dl", "ul", "ol")

/** A list line's own words: a copy without its sub-lists and references, or null when no words are left. */
private fun ownWords(line: HtmlElement): HtmlElement? {
    val own = line.copy()
    for (nested in own.children) if (nested.tag in LISTS) nested.remove()
    for (ref in own.descendants().filter { (it.tag == "sup" && it.hasClass("reference")) || it.hasClass("mw-ref") || it.tag == "link" || it.tag == "style" }) ref.remove()
    return if (jsTrim(own.textContent).isNotEmpty()) own else null
}

/** Whether `node` is in a definition list's line of the list item `li` (`li > dl > dd .nyms`). */
private fun inDefinitionLine(node: HtmlElement, li: HtmlElement): Boolean {
    var a = node.parent
    while (a != null && a !== li) {
        val dl = a.parent
        if (a.tag == "dd" && dl != null && dl.tag == "dl" && dl.parent === li) return true
        a = a.parent
    }
    return false
}

/** A sense from a list item: its own words, and the examples and synonyms in its definition lists. */
private fun senseOf(li: HtmlElement): RichSense? {
    val nyms = li.descendants().filter { it.hasClass("nyms") && inDefinitionLine(it, li) }.map { jsTrim(it.innerHTML) }.filter { it.isNotEmpty() }
    val examples = children(li, "dl")
        .flatMap { children(it, "dd") }
        .filter { dd -> dd.descendants().none { it.hasClass("nyms") } }
        .map { jsTrim(it.innerHTML) }
        .filter { it.isNotEmpty() }
        .take(MAX_EXAMPLES)
    val own = ownWords(li) ?: return null
    return RichSense(jsTrim(own.innerHTML), examples, nyms)
}

/** One language's section of a page, cut out before parsing: a common word's page may be hundreds of KB. */
fun languageSlice(html: String, heading: String): String? {
    val id = Regex.escape(heading.replace(' ', '_'))
    // Ids "French", "Hund_(Deutsch)" (German), "Αγγλικά_(en)" (Greek).
    val found = Regex("<h([12])[^>]*(?<![A-Za-z0-9_])id=\"(?:[^\"]*_\\()?$id\\)?(?:_\\([a-z-]+\\))?\"", RegexOption.IGNORE_CASE).find(html) ?: return null
    val at = found.range.first
    val level = found.groupValues[1].ifEmpty { "2" }
    val start = html.lastIndexOf("<section", at)
    if (start < 0) return null
    val next = Regex("<section[^>]*>$JS_SPACE*<h$level(?![A-Za-z0-9_])").find(html, at + 1)
    return if (next == null) html.substring(start) else html.substring(start, next.range.first)
}

private val LANGUAGE_CODE = Regex("$JS_SPACE*\\([a-z]{2,3}(?:-[a-z]+)?\\)\\z")

/**
 * The heading of a language's section: its id or text is the name, ends with "(name)", or adds a code ("αγγλικά (en)").
 * The id first: Portuguese Wiktionary's heading holds a style block, whose rules would be in its text.
 */
private fun languageHeading(doc: HtmlElement, heading: String, fold: (String) -> String): HtmlElement? {
    val wanted = fold(heading.lowercase())
    fun withoutCode(s: String) = s.replace(LANGUAGE_CODE, "")
    fun matches(raw: String): Boolean {
        val s = fold(raw)
        return s == wanted || s.endsWith("($wanted)") || withoutCode(s) == wanted
    }
    return doc.descendants().find { h ->
        (h.tag == "h1" || h.tag == "h2") && (matches(h.id.replace('_', ' ').lowercase()) || matches(jsTrim(h.textContent).lowercase()))
    }
}

private val SENSE_NUMBER = Regex("^$JS_SPACE*(?:\\[[0-9]+[a-z]?\\]|\\([0-9]+\\.[0-9]+\\))$JS_SPACE*")

/** A sense from a definition list's line, without its number ("[1]" German, "(1.1)" Polish): the list numbers it. */
private fun ddSense(dd: HtmlElement): RichSense? {
    val own = ownWords(dd) ?: return null
    return RichSense(jsTrim(own.innerHTML).replaceFirst(SENSE_NUMBER, ""), emptyList(), emptyList())
}

private fun itemSenses(list: HtmlElement): List<RichSense> = children(list, "li").mapNotNull(::senseOf).take(MAX_SENSES)
private fun lineSenses(dl: HtmlElement): List<RichSense> = children(dl, "dd").mapNotNull(::ddSense).take(MAX_SENSES)

private val DIGITS = Regex("[0-9]+")

/** The senses of a part of speech, wherever its Wiktionary has them. */
private fun sensesIn(section: HtmlElement, language: PageLanguage): List<RichSense> {
    val list = children(section, "ol").find { !it.hasClass("references") && !it.hasClass("mw-references") }
    if (list != null) return itemSenses(list)
    // Spanish Wiktionary: a definition list of numbered senses (dt "1", dd the sense).
    val numbered = children(section, "dl").find { dl -> children(dl, "dt").any { DIGITS.matches(jsTrim(it.textContent)) } }
    if (numbered != null) return lineSenses(numbered)
    val bullets = if (language.bullets) children(section, "ul").firstOrNull() else null
    if (bullets != null) return itemSenses(bullets)
    if (language.sensesAfter.isNullOrEmpty()) return emptyList()
    val label = language.sensesAfter.lowercase()
    val labelLine = section.descendants().find { it.tag == "p" && jsTrim(it.textContent).lowercase().startsWith(label) }
    var dl = labelLine?.nextElementSibling
    while (dl != null && dl.tag != "dl") dl = if (dl.tag == "p") null else dl.nextElementSibling
    return if (dl != null) lineSenses(dl) else emptyList()
}

/** A field's list on Polish Wiktionary: the dl whose dt starts with the label ("znaczenia:", "etymologia:"). */
private fun fieldList(section: HtmlElement, label: String): HtmlElement? {
    val wanted = label.lowercase()
    return section.descendants().find { it.tag == "dt" && it.parent?.tag == "dl" && jsTrim(it.textContent).lowercase().startsWith(wanted) }?.parent
}

/** Polish Wiktionary has fields, not headings: after "znaczenia:" each part of speech is a paragraph and its lines. */
private fun fieldEntry(section: HtmlElement, language: PageLanguage, label: String): RichEntry? {
    val start = fieldList(section, label) ?: return null
    val parts = ArrayList<RichPart>()
    var partOfSpeech = ""
    var node = start.nextElementSibling
    while (node != null) {
        if (node.tag == "dl" && children(node, "dt").isNotEmpty()) break
        if (node.tag == "p") {
            partOfSpeech = jsTrim(node.textContent)
        } else if (node.tag == "dl") {
            val senses = lineSenses(node)
            if (senses.isNotEmpty()) parts.add(RichPart(partOfSpeech, senses))
        }
        node = node.nextElementSibling
    }
    if (parts.isEmpty()) return null
    val ipa = (fieldList(section, language.pronunciation)?.descendants() ?: emptyList()).filter { it.hasClass("IPA") }.map { jsTrim(it.textContent) }.filter { it.isNotEmpty() }
    val origin = fieldList(section, language.etymology)
    val etymology = if (origin != null) children(origin, "dd").map { jsTrim(it.innerHTML) }.filter { it.isNotEmpty() } else emptyList()
    return RichEntry(ipa.distinct().take(2), emptyList(), etymology.take(2), parts)
}

private val TRAILING_NUMBER = Regex("$JS_SPACE+[0-9]+\\z")

/** Reads one language's entry out of a Wiktionary page's HTML, or null if it has none. */
fun parseWiktionaryPage(html: String, language: PageLanguage = ENGLISH): RichEntry? {
    val fold = language.fold ?: { s: String -> s }
    val slice = languageSlice(html, language.heading) ?: if (language.fold != null) languageSlice(html, fold(language.heading)) else null
    val doc = Html.parse(slice ?: html)
    val languageSection = languageHeading(doc, language.heading, fold)?.closest("section") ?: return null
    if (!language.fieldSenses.isNullOrEmpty()) return fieldEntry(languageSection, language, language.fieldSenses)
    val ipa = ArrayList<String>()
    val pronunciation = ArrayList<String>()
    val etymology = ArrayList<String>()
    val parts = ArrayList<RichPart>()
    val etymologyLabel = fold(language.etymology)
    val pronunciationLabel = fold(language.pronunciation)
    for (section in languageSection.descendants().filter { it.tag == "section" }) {
        val name = headingOf(section)
        val folded = fold(name)
        if (folded.startsWith(etymologyLabel)) {
            for (p in children(section, "p").take(2)) {
                val text = jsTrim(p.innerHTML)
                if (text.isNotEmpty() && jsTrim(p.textContent).isNotEmpty()) etymology.add(text)
            }
        } else if (folded.startsWith(pronunciationLabel)) {
            for (span in section.descendants().filter { it.hasClass("IPA") }) {
                val text = jsTrim(span.textContent)
                if (text.isNotEmpty() && text !in ipa) ipa.add(text)
            }
            for (li in section.descendants().filter { it.tag == "li" }) {
                val line = pronunciationLine(li)
                if (line != null && line !in pronunciation && pronunciation.size < 3) pronunciation.add(line)
            }
        } else if ((language.parts == null || name in language.parts) && language.skip?.contains(name) != true && language.skip?.contains(folded) != true) {
            val senses = sensesIn(section, language)
            if (senses.isNotEmpty()) parts.add(RichPart(name.replace(TRAILING_NUMBER, ""), senses))
        }
    }
    return if (parts.isNotEmpty()) RichEntry(ipa.take(2), pronunciation, etymology.take(3), parts) else null
}

/** The entry as two definition lists: the parts of speech with their senses, then pronunciation and origin. */
fun richMarkup(entry: RichEntry, language: PageLanguage = ENGLISH): String {
    fun section(label: String, body: String) = "<dt>$label</dt><dd>$body</dd>"
    fun sense(s: RichSense): String {
        val examples = if (s.examples.isNotEmpty()) "<ul>${s.examples.joinToString("") { "<li><i>$it</i></li>" }}</ul>" else ""
        val nyms = s.nyms.joinToString("") { "<div><small>$it</small></div>" }
        return "<li>${s.definition}$examples$nyms</li>"
    }
    val parts = entry.parts.joinToString("") { part -> section(part.partOfSpeech, "<ol>${part.senses.joinToString("") { sense(it) }}</ol>") }
    val pronunciation = if (entry.pronunciation.isNotEmpty()) section(language.pronunciationLabel, entry.pronunciation.joinToString("") { "<div>${escapeHtml(it)}</div>" }) else ""
    val origin = if (entry.etymology.isNotEmpty()) section(language.originLabel, entry.etymology.joinToString("") { "<p>$it</p>" }) else ""
    return "<dl>$parts</dl>${if (pronunciation.isNotEmpty() || origin.isNotEmpty()) "<dl>$pronunciation$origin</dl>" else ""}"
}
