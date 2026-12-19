package libri.engine.text

/** Which language a book's text is in, checked against what the book says: the text decides only when it plainly disagrees. */
object TextLanguage {
    /** The scripts told apart, by their letters. */
    enum class Script { LATIN, CYRILLIC, GREEK, ARABIC, HEBREW, HAN, KANA, HANGUL, DEVANAGARI, THAI }

    /** A script holds the text when this share of its letters, or more, are the script's. */
    const val SCRIPT_SHARE = 0.8
    /** Letters a sample needs before its script is believed. */
    const val LETTERS_NEEDED = 200
    /** Words a Latin sample needs before its small words are counted. */
    const val WORDS_NEEDED = 100
    /** A Latin language's small words are this share of the sample's words, or more, before they speak for it. */
    const val SMALL_WORDS_SHARE = 0.15
    /** And the stated language's own small words a third of that, or fewer, before it is overruled. */
    const val OVERRULED_BELOW = 1.0 / 3

    /** The commonest small words of each Latin-script language told apart: what a page of any text is full of. */
    private val SMALL_WORDS: Map<String, Set<String>> = mapOf(
        "en" to setOf("the", "and", "of", "to", "a", "in", "that", "is", "was", "he", "it", "with", "his", "for", "you", "her", "she", "had", "not", "but"),
        "fr" to setOf("le", "la", "les", "de", "et", "des", "un", "une", "est", "que", "qui", "dans", "pas", "il", "elle", "je", "du", "au", "ne", "se"),
        "de" to setOf("der", "die", "und", "das", "ist", "nicht", "ein", "eine", "zu", "den", "mit", "sich", "auf", "er", "sie", "es", "ich", "dem", "des", "war"),
        "es" to setOf("el", "la", "de", "que", "y", "en", "los", "las", "un", "una", "se", "no", "por", "con", "para", "su", "es", "lo", "como", "del"),
        "it" to setOf("il", "di", "che", "e", "la", "un", "una", "non", "per", "con", "si", "è", "sono", "del", "della", "le", "lo", "gli", "ma", "era"),
        "pt" to setOf("o", "a", "de", "que", "e", "do", "da", "em", "um", "uma", "não", "os", "as", "para", "com", "se", "no", "na", "por", "mais"),
        "nl" to setOf("de", "het", "een", "en", "van", "is", "dat", "niet", "ik", "je", "op", "te", "zijn", "met", "die", "voor", "er", "maar", "hij", "was"),
        "sv" to setOf("och", "att", "det", "som", "en", "är", "på", "för", "med", "inte", "jag", "har", "den", "av", "var", "till", "han", "hon", "men", "om"),
        "pl" to setOf("i", "w", "nie", "na", "się", "z", "że", "do", "to", "jest", "jak", "a", "o", "co", "ale", "po", "tak", "jego", "od", "za"),
        // Romanian, so a book of it marked English is not hyphenated as English. Ș and ț both ways (comma, cedilla).
        "ro" to setOf("și", "şi", "în", "de", "la", "că", "nu", "se", "cu", "pe", "un", "o", "din", "mai", "este", "care", "ce", "să", "lui", "era", "îi", "îl"),
    )

    /** The languages each script is written in, for telling whether the stated one fits the text's script. */
    private val LANGUAGES_OF: Map<Script, Set<String>> = mapOf(
        Script.CYRILLIC to setOf("ru", "uk", "be", "bg", "sr", "mk", "kk", "ky", "tg", "mn", "ba", "tt", "cv", "ce", "os"),
        Script.GREEK to setOf("el", "grc"),
        Script.ARABIC to setOf("ar", "fa", "ur", "ps", "ku", "sd", "ug", "ckb"),
        Script.HEBREW to setOf("he", "iw", "yi"),
        Script.HAN to setOf("zh", "ja", "yue", "wuu"),
        Script.KANA to setOf("ja"),
        Script.HANGUL to setOf("ko"),
        Script.DEVANAGARI to setOf("hi", "mr", "ne", "sa", "kok", "mai"),
        Script.THAI to setOf("th"),
    )

    /** A language tag's base, lowercase: "en" of "en-GB". */
    fun base(tag: String): String = tag.trim().substringBefore('-').substringBefore('_').lowercase()

    /** The script a letter is written in; null for a letter of none told apart here. */
    fun scriptOf(c: Char): Script? {
        val code = c.code
        return when {
            c in 'a'..'z' || c in 'A'..'Z' || code in 0x00C0..0x024F || code in 0x1E00..0x1EFF -> Script.LATIN
            code in 0x0400..0x052F -> Script.CYRILLIC
            code in 0x0370..0x03FF || code in 0x1F00..0x1FFF -> Script.GREEK
            code in 0x0600..0x06FF || code in 0x0750..0x077F || code in 0xFB50..0xFDFF || code in 0xFE70..0xFEFF -> Script.ARABIC
            code in 0x0590..0x05FF -> Script.HEBREW
            code in 0x3040..0x30FF -> Script.KANA
            code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF -> Script.HAN
            code in 0xAC00..0xD7AF || code in 0x1100..0x11FF -> Script.HANGUL
            code in 0x0900..0x097F -> Script.DEVANAGARI
            code in 0x0E00..0x0E7F -> Script.THAI
            else -> null
        }
    }

    /** How many letters of each script the sample holds. */
    fun letters(sample: CharSequence): Map<Script, Int> {
        val n = IntArray(Script.entries.size)
        for (c in sample) scriptOf(c)?.let { n[it.ordinal]++ }
        return Script.entries.filter { n[it.ordinal] > 0 }.associateWith { n[it.ordinal] }
    }

    /** The script that holds the sample ([SCRIPT_SHARE] of its letters, of [LETTERS_NEEDED] or more), or null. */
    fun scriptOf(sample: CharSequence): Script? {
        val counts = letters(sample)
        val all = counts.values.sum()
        if (all < LETTERS_NEEDED) return null
        // Japanese mixes kana and Han: kana among Han is Japanese, held by kana.
        val kana = counts[Script.KANA] ?: 0
        val han = counts[Script.HAN] ?: 0
        if (kana > 0 && (kana + han) >= SCRIPT_SHARE * all && kana >= 0.1 * (kana + han)) return Script.KANA
        val (script, n) = counts.maxByOrNull { it.value } ?: return null
        return script.takeIf { n >= SCRIPT_SHARE * all }
    }

    /** Each Latin-script language's small words as a share of the sample's words, highest first; empty when too short. */
    fun smallWords(sample: CharSequence): List<Pair<String, Double>> {
        val words = ArrayList<String>()
        val word = StringBuilder()
        fun end() { if (word.isNotEmpty()) { words.add(word.toString()); word.setLength(0) } }
        for (c in sample) if (c.isLetter()) word.append(c.lowercaseChar()) else end()
        end()
        if (words.size < WORDS_NEEDED) return emptyList()
        return SMALL_WORDS.map { (language, small) -> language to words.count { it in small }.toDouble() / words.size }
            .sortedByDescending { it.second }
    }

    /** The sample's language by its script (the stated one where it fits), a Latin sample's by its small words; or null. */
    fun guess(sample: CharSequence, stated: String): String? {
        val script = scriptOf(sample) ?: return null
        val said = base(stated)
        if (script != Script.LATIN) {
            if (said in (LANGUAGES_OF[script] ?: emptySet())) return said
            return when (script) {
                // Ukrainian's own letters, else Russian, the most written.
                Script.CYRILLIC -> if (sample.count { it in "іїєґІЇЄҐ" } * 200 > letters(sample)[Script.CYRILLIC] ?: 0) "uk" else "ru"
                // Persian's own letters, else Arabic.
                Script.ARABIC -> if (sample.count { it in "پچژگ" } * 200 > letters(sample)[Script.ARABIC] ?: 0) "fa" else "ar"
                Script.GREEK -> "el"
                Script.HEBREW -> "he"
                Script.HAN -> "zh"
                Script.KANA -> "ja"
                Script.HANGUL -> "ko"
                Script.DEVANAGARI -> "hi"
                Script.THAI -> "th"
                Script.LATIN -> null
            }
        }
        val shares = smallWords(sample)
        val (best, share) = shares.firstOrNull() ?: return null
        return best.takeIf { share >= SMALL_WORDS_SHARE }
    }

    /** Whether a language is written in `script`: one of the script's languages, or, for Latin, one of no other script's. */
    fun writtenIn(language: String, script: Script): Boolean = when (script) {
        Script.LATIN -> LANGUAGES_OF.none { language in it.value }
        else -> language in (LANGUAGES_OF[script] ?: emptySet())
    }

    /**
     * The language to use for a book that says `stated`: the stated tag unless the sample plainly disagrees by script or
     * by small words ([OVERRULED_BELOW]). An empty tag takes the text's language where it names one.
     */
    fun checked(stated: String, sample: CharSequence): String {
        val said = base(stated)
        val script = scriptOf(sample) ?: return stated
        val guessed = guess(sample, stated)
        if (said.isEmpty()) return guessed ?: stated
        if (!writtenIn(said, script)) return guessed ?: ""
        if (guessed == null || guessed == said || said !in SMALL_WORDS) return stated
        val shares = smallWords(sample).toMap()
        val own = shares[said] ?: 0.0
        return if (own <= OVERRULED_BELOW * (shares[guessed] ?: 0.0)) guessed else stated
    }
}
