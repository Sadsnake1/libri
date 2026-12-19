package libri.core.dict

import libri.core.util.JS_SPACE_RUN
import libri.core.util.jsTrim
import java.text.Normalizer

/*
 * A selection turned into the forms worth looking up, best first: "Running," gives "Running", "running", "run". The
 * English fallbacks are guesses; the dictionary decides by having an entry. Letters of any script are kept at a word's
 * ends, and a hyphen or apostrophe inside a word ("într-o", "l'homme") stays.
 */

private val EDGES = Regex("^[\\p{P}\\p{S}\\p{Z}\\p{Cc}\\p{Cf}\\s]+|[\\p{P}\\p{S}\\p{Z}\\p{Cc}\\p{Cf}\\s]+\\z")
/** Invisible characters books put inside words (soft hyphens, zero-width spaces). */
private val INVISIBLE = Regex("[\\u00AD\\u200B\\u2060\\uFEFF]")
private val APOSTROPHES = Regex("[\\u2019\\u02BC]")
/** The hyphens that join a word's parts. */
private val HYPHENS = Regex("[-\\u2010\\u2011]")
private val ENGLISH_WORD = Regex("[a-z][a-z'-]*[a-z]")

private const val VOWELS = "aeiou"

private fun isVowel(ch: Char?): Boolean = ch != null && VOWELS.indexOf(ch) >= 0

private fun isConsonant(ch: Char?): Boolean = ch != null && ch >= 'a' && ch <= 'z' && VOWELS.indexOf(ch) < 0

/** Cleans a selection: trims, strips surrounding punctuation, NFKC (so "ﬁ" is "fi"), single spaces. */
fun cleanSelection(raw: String): String {
    val stripped = jsTrim(raw).replace(INVISIBLE, "").replace(EDGES, "")
    return Normalizer.normalize(stripped, Normalizer.Form.NFKC).replace(JS_SPACE_RUN, " ")
}

/**
 * Ordered, de-duplicated forms to look up. A phrase is returned whole and alone; derived forms are at least two letters.
 */
fun lookupCandidates(raw: String): List<String> {
    val word = cleanSelection(raw)
    if (word == "") return emptyList()
    if (word.contains(' ')) return listOf(word)

    val candidates = ArrayList<String>()
    fun add(candidate: String) {
        if (candidate != "" && candidate !in candidates) candidates.add(candidate)
    }
    add(word)
    val straight = word.replace(APOSTROPHES, "'")
    add(straight)
    add(word.lowercase())
    val lower = straight.lowercase()
    add(lower)
    for (form in englishForms(lower)) {
        if (form.length >= 2) add(form)
    }
    // A hyphenated compound with no entry whole: its parts as two words, run together, then each part and its forms.
    val parts = lower.split(HYPHENS).filter { it.isNotEmpty() }
    if (parts.size >= 2) {
        add(parts.joinToString(" "))
        add(parts.joinToString(""))
        for (part in parts) {
            if (part.length < 2) continue
            add(part)
            for (form in englishForms(part)) if (form.length >= 2) add(form)
        }
    }
    return candidates
}

/** English inflection fallbacks for a lowercase word, most likely first. */
private fun englishForms(word: String): List<String> {
    if (!ENGLISH_WORD.matches(word)) return emptyList()
    if (!word.endsWith("'s")) return inflectionBases(word)
    val owner = word.dropLast(2)
    return listOf(owner) + inflectionBases(owner)
}

/** The words a lowercase word may be an inflection of. */
private fun inflectionBases(word: String): List<String> {
    val forms = ArrayList<String>()
    fun cut(n: Int): String = word.substring(0, maxOf(0, word.length - n))

    // Plurals and the third person: -s, -es, -ies -> y, -ves -> f/fe.
    if (word.endsWith("ies")) {
        forms.add(cut(1)); forms.add("${cut(3)}y") // ties -> tie, flies -> fly
    } else if (word.endsWith("ves")) {
        forms.add(cut(1)); forms.add("${cut(3)}f"); forms.add("${cut(3)}fe") // leaves, wolves, knives
    } else if (word.endsWith("es")) {
        forms.add(cut(1)); forms.add(cut(2)) // horses -> horse, boxes -> box
        val stem = cut(2)
        if (endsWithDouble(stem)) forms.add(stem.dropLast(1)) // quizzes -> quiz
    } else if (word.endsWith("s") && !word.endsWith("ss")) {
        forms.add(cut(1))
    }

    // Past tense: -ed, -ied -> y.
    if (word.endsWith("ied")) {
        forms.add(cut(1)); forms.add("${cut(3)}y") // tied -> tie, cried -> cry
    } else if (word.endsWith("ed")) {
        forms.addAll(beforeVowelSuffix(cut(2)))
    }

    // Present participle: -ing, -ying -> ie for the short verbs (dying -> die).
    if (word.endsWith("ying") && word.length <= 6) forms.add("${cut(4)}ie")
    if (word.endsWith("ing")) forms.addAll(beforeVowelSuffix(cut(3)))

    // Comparative and superlative: -er, -est, -ier/-iest -> y.
    if (word.endsWith("ier")) forms.add("${cut(3)}y")
    else if (word.endsWith("er")) forms.addAll(beforeVowelSuffix(cut(2)))
    if (word.endsWith("iest")) forms.add("${cut(4)}y")
    else if (word.endsWith("est")) forms.addAll(beforeVowelSuffix(cut(3)))

    // Adverbs: -ly, -ily -> y, -bly/-ply/-tly -> -ble/-ple/-tle, -uly -> -ue, -lly -> -ll.
    if (word.endsWith("ily")) {
        forms.add("${cut(3)}y") // happily -> happy
    } else if (word.endsWith("ly")) {
        forms.add(cut(2)) // quickly -> quick
        val beforeLy = word.getOrNull(word.length - 3)
        if (isConsonant(beforeLy) && beforeLy != 'l') forms.add("${cut(1)}e") // simply -> simple, gently -> gentle
        if (word.endsWith("uly")) forms.add("${cut(2)}e") // truly -> true
        if (word.endsWith("lly")) forms.add(cut(1)) // fully -> full
    }
    return forms
}

private fun endsWithDouble(stem: String): Boolean {
    val last = stem.lastOrNull()
    return stem.length >= 3 && isConsonant(last) && stem[stem.length - 2] == last
}

/**
 * Bases for a stem left by -ed, -ing, -er or -est: a dropped final e (making -> make) or a doubled consonant
 * (running -> run), the likelier first.
 */
private fun beforeVowelSuffix(stem: String): List<String> {
    if (stem.none { it in "aeiouy" }) return emptyList() // "br" from "bring", "th" from "thing"
    if (endsWithDouble(stem)) {
        val single = stem.dropLast(1)
        // fill, miss, staff, buzz and short bases (add, egg, err) keep the double.
        return if (stem.last() in "lsfz" || single.length < 3) listOf(stem, single) else listOf(single, stem)
    }
    return if (wantsFinalE(stem)) listOf("${stem}e", stem) else listOf(stem, "${stem}e")
}

/** Whether a stem most likely lost a final e: lov-, danc-, argu-, judg-, hop- (CVC). */
private fun wantsFinalE(stem: String): Boolean {
    val last = stem.lastOrNull()
    if ((last != null && last in "cvu") || (last == 'g' && stem.length >= 2 && stem[stem.length - 2] in "rdl")) return true
    return last != null && isConsonant(last) && last !in "wxy" && isVowel(stem.getOrNull(stem.length - 2)) && !isVowel(stem.getOrNull(stem.length - 3))
}
