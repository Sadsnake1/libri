package libri.engine.io

import java.io.ByteArrayOutputStream

/** Paths inside a book: always forward slashes, never leading, never able to climb out. */
object Paths {
    /** A zip entry's name made safe: backslashes turned, `./` and empty parts dropped, `..` resolved inside the book. */
    fun clean(name: String): String = join("", name.replace('\\', '/'))

    /** `href` as written in the file at `base` (a path inside the book), as a path inside the book. The fragment is dropped. */
    fun resolve(base: String, href: String): String = join(base, percentDecode(href.substringBefore('#')))

    /** `target`, a plain path (nothing left to decode, no fragment), against the file at `base`. */
    private fun join(base: String, target: String): String {
        val parts = ArrayList<String>()
        if (!target.startsWith("/")) {
            val slash = base.lastIndexOf('/')
            if (slash > 0) for (p in base.substring(0, slash).split('/')) if (p.isNotEmpty()) parts.add(p)
        }
        for (p in target.split('/')) {
            when (p) {
                "", "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                else -> parts.add(p)
            }
        }
        return parts.joinToString("/")
    }

    /** `%41` to `A`, as UTF-8; text that is not a valid escape is left as it is. */
    fun percentDecode(text: String): String {
        if (text.indexOf('%') < 0) return text
        val out = StringBuilder(text.length)
        val escaped = ByteArrayOutputStream()
        var i = 0
        while (i < text.length) {
            if (text[i] == '%' && i + 2 < text.length && hex(text[i + 1]) >= 0 && hex(text[i + 2]) >= 0) {
                escaped.write(hex(text[i + 1]) * 16 + hex(text[i + 2]))
                i += 3
                continue
            }
            if (escaped.size() > 0) { out.append(String(escaped.toByteArray(), Charsets.UTF_8)); escaped.reset() }
            out.append(text[i++])
        }
        if (escaped.size() > 0) out.append(String(escaped.toByteArray(), Charsets.UTF_8))
        return out.toString()
    }

    private fun hex(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }
}
