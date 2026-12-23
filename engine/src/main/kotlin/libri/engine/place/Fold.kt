package libri.engine.place

import java.text.Normalizer

/**
 * Case and accents folded away, the same for every search in Libri: a char becomes one char, several (ß as ss), or nothing
 * (a mark). What is worked out is kept, so one thread at a time.
 */
class Fold {
    private val pages = arrayOfNulls<CharArray>(256)
    private val expanded = HashMap<Char, String>()

    fun of(c: Char): Char {
        if (c < '\u0080') return if (c in 'A'..'Z') c + 32 else c
        val page = pages[c.code ushr 8] ?: CharArray(256).also { pages[c.code ushr 8] = it }
        var f = page[c.code and 0xFF]
        if (f == UNKNOWN) { f = work(c); page[c.code and 0xFF] = f }
        return f
    }

    /** What a char [of] says is [MANY] becomes. */
    fun many(c: Char): String = expanded[c] ?: ""

    /** A query folded the same way, white space folded to one space and trimmed. */
    fun query(q: String): CharArray {
        val out = StringBuilder(q.length)
        for (c in q) {
            val f = if (TreeText.isSpace(c)) ' ' else of(c)
            when (f) {
                DROP, APART -> {}
                MANY -> out.append(many(c))
                ' ' -> if (out.isNotEmpty() && out[out.length - 1] != ' ') out.append(' ')
                else -> out.append(f)
            }
        }
        if (out.isNotEmpty() && out[out.length - 1] == ' ') out.setLength(out.length - 1)
        return out.toString().toCharArray()
    }

    /**
     * The words of `text` that are `query` but for case and accents, each as the text has it and once, in the order met; none
     * for the words `query` itself finds by case alone ([String.contains]).
     */
    fun spellings(text: String, query: String): List<String> {
        val needle = String(query(query))
        if (needle.isEmpty()) return emptyList()
        val hay = StringBuilder(text.length)
        val at = IntArray(text.length * 4 + 4)
        fun add(c: Char, i: Int) { if (hay.length < at.size) { at[hay.length] = i; hay.append(c) } }
        for (i in text.indices) {
            val f = if (TreeText.isSpace(text[i])) ' ' else of(text[i])
            when (f) {
                DROP -> {}
                MANY -> for (k in many(text[i])) add(k, i)
                ' ' -> if (hay.isEmpty() || hay[hay.length - 1] != ' ') add(' ', i)
                else -> add(f, i)
            }
        }
        val out = LinkedHashMap<String, String>()
        var i = hay.indexOf(needle)
        while (i >= 0) {
            var end = at[i + needle.length - 1] + 1
            while (end < text.length && isMark(text[end])) end++
            val words = text.substring(at[i], end)
            if (!words.equals(query, ignoreCase = true)) out.putIfAbsent(words.lowercase(), words)
            i = hay.indexOf(needle, i + needle.length)
        }
        return out.values.toList()
    }

    private fun work(c: Char): Char {
        when (c) {
            ' ', ' ', ' ' -> return ' '
            '­', '​', '‌', '‍', '⁠', '﻿' -> return DROP
            '‘', '’', '‛', 'ʼ', '′' -> return '\''
            '“', '”', '„', '‟', '″' -> return '"'
            '‐', '‑' -> return '-'
            'ς' -> return 'σ'
            'ø', 'Ø' -> return 'o'
            'đ', 'Đ' -> return 'd'
            'ł', 'Ł' -> return 'l'
            'ħ', 'Ħ' -> return 'h'
            'ß', 'ẞ' -> { expanded[c] = "ss"; return MANY }
        }
        if (Character.isWhitespace(c)) return ' '
        if (Character.isSurrogate(c)) return c
        if (isMark(c)) return DROP
        val bare = StringBuilder(2)
        for (d in Normalizer.normalize(c.toString(), Normalizer.Form.NFKD)) if (!isMark(d)) bare.append(Character.toLowerCase(d))
        return when (bare.length) {
            0 -> DROP
            1 -> bare[0].let { if (it == UNKNOWN || it == DROP || it == MANY || it == APART) c else it }
            else -> { expanded[c] = bare.toString(); MANY }
        }
    }

    companion object {
        const val UNKNOWN = '\u0000'
        const val DROP = '￿'
        const val MANY = '￾'

        /** Between blocks in a folded text: no query has it, so no find spans two blocks. */
        const val APART = '\u0001'

        fun isMark(c: Char): Boolean {
            val type = Character.getType(c)
            return type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt()
        }
    }
}
