package libri.core.util

import java.text.CollationKey
import java.text.Collator

/**
 * Titles and authors compared in the device's language, case and marks aside, numbers by value. One per sort: a
 * collator may not be shared between threads.
 */
internal class NameCollator {
    private val collator: Collator = Collator.getInstance().apply {
        strength = Collator.PRIMARY
        decomposition = Collator.CANONICAL_DECOMPOSITION
    }

    fun key(text: String): CollationKey = collator.getCollationKey(numbered(text))

    fun compare(a: String, b: String): Int = collator.compare(numbered(a), numbered(b))

    /**
     * java.text cannot compare numbers by value, so each digit run is rewritten as its count's length, its count, its
     * digits without leading zeros ("7" is "117", "10" is "1210", "007" is "7").
     */
    private fun numbered(text: String): String {
        if (text.none { it in '0'..'9' }) return text
        val out = StringBuilder(text.length + 8)
        var i = 0
        while (i < text.length) {
            if (text[i] !in '0'..'9') {
                out.append(text[i++])
                continue
            }
            var from = i
            while (i < text.length && text[i] in '0'..'9') i++
            while (from < i - 1 && text[from] == '0') from++
            val count = (i - from).toString()
            out.append(count.length).append(count).append(text, from, i)
        }
        return out.toString()
    }
}
