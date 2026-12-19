package libri.core.util

/**
 * JSON by hand (no library). A value is null, a Boolean, a Double, a String, a List<Any?> or a Map<String, Any?>
 * (a LinkedHashMap: keys keep their order). Text that is not JSON, or nests deeper than 200, throws [JsonError].
 */
object Json {
    class JsonError(message: String) : Exception(message)

    fun parse(text: String): Any? {
        val p = Parser(text)
        p.space()
        val value = p.value(0)
        p.space()
        if (p.i != text.length) throw JsonError("text after the value at ${p.i}")
        return value
    }

    fun write(value: Any?): String = StringBuilder().also { write(value, it) }.toString()

    fun write(value: Any?, out: StringBuilder) {
        when (value) {
            null -> out.append("null")
            is Boolean -> out.append(if (value) "true" else "false")
            is Number -> number(value.toDouble(), out)
            is String -> string(value, out)
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) out.append(',')
                    first = false
                    string(k.toString(), out)
                    out.append(':')
                    write(v, out)
                }
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                var first = true
                for (v in value) {
                    if (!first) out.append(',')
                    first = false
                    write(v, out)
                }
                out.append(']')
            }
            else -> throw JsonError("not a JSON value: ${value::class}")
        }
    }

    /** Whole numbers are written without a fraction, as stored files have them. */
    private fun number(n: Double, out: StringBuilder) {
        if (n.isNaN() || n.isInfinite()) { out.append("null"); return }
        if (n == Math.rint(n) && Math.abs(n) < 9.007199254740992E15) out.append(n.toLong()) else out.append(n)
    }

    private fun string(s: String, out: StringBuilder) {
        out.append('"')
        for (c in s) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c < ' ' -> out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> out.append(c)
            }
        }
        out.append('"')
    }

    private class Parser(val s: String) {
        var i = 0

        fun space() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
        }

        fun value(depth: Int): Any? {
            if (depth > 200) throw JsonError("nested too deep")
            if (i >= s.length) throw JsonError("the text ends early")
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> list(depth)
                '"' -> string()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> if (c == '-' || c in '0'..'9') number() else throw JsonError("unexpected '$c' at $i")
            }
        }

        private fun word(word: String, value: Any?): Any? {
            if (!s.startsWith(word, i)) throw JsonError("unexpected text at $i")
            i += word.length
            return value
        }

        private fun number(): Double {
            val from = i
            while (i < s.length && (s[i] in '0'..'9' || s[i] == '-' || s[i] == '+' || s[i] == '.' || s[i] == 'e' || s[i] == 'E')) i++
            return s.substring(from, i).toDoubleOrNull() ?: throw JsonError("a bad number at $from")
        }

        private fun string(): String {
            i++
            val out = StringBuilder()
            while (true) {
                if (i >= s.length) throw JsonError("a string never ends")
                val c = s[i++]
                when (c) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (i >= s.length) throw JsonError("a string never ends")
                        when (val e = s[i++]) {
                            'n' -> out.append('\n'); 'r' -> out.append('\r'); 't' -> out.append('\t')
                            'b' -> out.append('\b'); 'f' -> out.append('\u000C')
                            'u' -> {
                                if (i + 4 > s.length) throw JsonError("a bad escape")
                                out.append((s.substring(i, i + 4).toIntOrNull(16) ?: throw JsonError("a bad escape")).toChar())
                                i += 4
                            }
                            else -> out.append(e)
                        }
                    }
                    else -> out.append(c)
                }
            }
        }

        private fun list(depth: Int): List<Any?> {
            i++
            val out = ArrayList<Any?>()
            space()
            if (i < s.length && s[i] == ']') { i++; return out }
            while (true) {
                space()
                out.add(value(depth + 1))
                space()
                if (i >= s.length) throw JsonError("a list never ends")
                when (s[i++]) { ',' -> {}; ']' -> return out; else -> throw JsonError("expected , or ] at ${i - 1}") }
            }
        }

        private fun obj(depth: Int): Map<String, Any?> {
            i++
            val out = LinkedHashMap<String, Any?>()
            space()
            if (i < s.length && s[i] == '}') { i++; return out }
            while (true) {
                space()
                if (i >= s.length || s[i] != '"') throw JsonError("expected a key at $i")
                val key = string()
                space()
                if (i >= s.length || s[i] != ':') throw JsonError("expected : at $i")
                i++
                space()
                out[key] = value(depth + 1)
                space()
                if (i >= s.length) throw JsonError("an object never ends")
                when (s[i++]) { ',' -> {}; '}' -> return out; else -> throw JsonError("expected , or } at ${i - 1}") }
            }
        }
    }
}

/** A stored record read without trusting its shape: each field by kind, with a fallback when missing or mistyped. */
class Record(private val map: Map<*, *>) {
    fun string(key: String, otherwise: String = ""): String = map[key] as? String ?: otherwise
    fun number(key: String, otherwise: Double = 0.0): Double = (map[key] as? Number)?.toDouble() ?: otherwise
    fun long(key: String, otherwise: Long = 0): Long = (map[key] as? Number)?.toLong() ?: otherwise
    fun flag(key: String, otherwise: Boolean = false): Boolean = map[key] as? Boolean ?: otherwise
    fun record(key: String): Record? = (map[key] as? Map<*, *>)?.let { Record(it) }
    fun list(key: String): List<Any?> = map[key] as? List<Any?> ?: emptyList()
    fun has(key: String): Boolean = map.containsKey(key)

    companion object {
        fun of(value: Any?): Record? = (value as? Map<*, *>)?.let { Record(it) }
    }
}
