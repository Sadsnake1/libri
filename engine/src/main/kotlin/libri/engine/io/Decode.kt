package libri.engine.io

import java.nio.charset.Charset

/**
 * Bytes of a text entry to chars, by what the file itself says: a byte-order mark, its XML declaration, an HTML meta's
 * charset in the first 1,024 bytes, else UTF-8. Text that is plainly not UTF-8 is read as the likeliest 8-bit encoding.
 */
object Decode {
    class Text(@JvmField val chars: CharArray, @JvmField val length: Int)

    fun text(bytes: ByteArray): Text {
        val n = bytes.size
        if (n >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) return utf8(bytes, 3)
        if (n >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return with(Charsets.UTF_16LE, bytes, 2)
        if (n >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return with(Charsets.UTF_16BE, bytes, 2)
        val named = named(bytes)
        if (named != null && named != Charsets.UTF_8) return with(named, bytes, 0)
        return if (notUtf8(bytes)) with(eightBit(bytes), bytes, 0) else utf8(bytes, 0)
    }

    /** The charset [text] decodes `bytes` with when the file names one (a byte-order mark, a declaration, a meta), else UTF-8. */
    fun charsetOf(bytes: ByteArray): Charset {
        val n = bytes.size
        if (n >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) return Charsets.UTF_8
        if (n >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return Charsets.UTF_16LE
        if (n >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return Charsets.UTF_16BE
        return named(bytes) ?: Charsets.UTF_8
    }

    /** The charset the file names, when Java knows it; ISO-8859-1 and ASCII are taken as windows-1252, as browsers take them. */
    private fun named(bytes: ByteArray): Charset? {
        val name = declaredEncoding(bytes) ?: return null
        val charset = try { Charset.forName(name) } catch (e: Exception) { return null }
        // The name was read a byte a char, so the file is not in UTF-16 or 32, whatever it says: browsers take it as UTF-8.
        if (charset.name().startsWith("UTF-16") || charset.name().startsWith("UTF-32")) return null
        return if (charset == Charsets.ISO_8859_1 || charset == Charsets.US_ASCII) WESTERN ?: charset else charset
    }

    /** UTF-8 decoded by hand into one array: no String, no second copy. Bad bytes become U+FFFD. */
    private fun utf8(b: ByteArray, from: Int): Text {
        val out = CharArray(b.size - from)
        var n = 0
        var i = from
        val end = b.size
        while (i < end) {
            val c = b[i].toInt()
            if (c >= 0) { out[n++] = c.toChar(); i++; continue }
            val lead = c and 0xFF
            val more = when { lead >= 0xF0 -> 3; lead >= 0xE0 -> 2; lead >= 0xC0 -> 1; else -> -1 }
            if (more < 0 || i + more >= end) { out[n++] = '�'; i++; continue }
            var cp = lead and (0x3F shr more)
            var ok = true
            for (k in 1..more) {
                val t = b[i + k].toInt() and 0xFF
                if (t and 0xC0 != 0x80) { ok = false; break }
                cp = (cp shl 6) or (t and 0x3F)
            }
            if (!ok) { out[n++] = '�'; i++; continue }
            if (cp >= 0x10000) {
                out[n++] = Character.highSurrogate(cp)
                out[n++] = Character.lowSurrogate(cp)
            } else out[n++] = cp.toChar()
            i += more + 1
        }
        return Text(out, n)
    }

    /** Whether the bytes are not UTF-8: more of their non-ASCII sequences are bad than good. */
    private fun notUtf8(b: ByteArray): Boolean {
        var good = 0
        var bad = 0
        var i = 0
        val end = b.size
        while (i < end) {
            val c = b[i].toInt()
            if (c >= 0) { i++; continue }
            val lead = c and 0xFF
            val more = when { lead >= 0xF0 -> 3; lead >= 0xE0 -> 2; lead >= 0xC0 -> 1; else -> -1 }
            var ok = more > 0 && i + more < end
            if (ok) for (k in 1..more) if (b[i + k].toInt() and 0xC0 != 0x80) { ok = false; break }
            if (ok) { good++; i += more + 1 } else { bad++; i++ }
        }
        return bad > good
    }

    /** windows-1251 when the letters outside markup are mostly high bytes (Cyrillic), else windows-1252. */
    private fun eightBit(b: ByteArray): Charset {
        var high = 0
        var ascii = 0
        var inTag = false
        for (x in b) {
            val c = x.toInt() and 0xFF
            when {
                c == '<'.code -> inTag = true
                c == '>'.code -> inTag = false
                inTag -> {}
                c >= 0xC0 -> high++
                (c or 0x20) in 'a'.code..'z'.code -> ascii++
            }
        }
        return (if (high > ascii) CYRILLIC else WESTERN) ?: Charsets.ISO_8859_1
    }

    private fun with(charset: Charset, bytes: ByteArray, from: Int): Text {
        val chars = String(bytes, from, bytes.size - from, charset).toCharArray()
        return Text(chars, chars.size)
    }

    /** The `encoding="..."` of an XML declaration at the start (after any white space), else an HTML meta's `charset=`, or null. */
    private fun declaredEncoding(bytes: ByteArray): String? {
        val head = String(bytes, 0, minOf(bytes.size, 1024), Charsets.ISO_8859_1)
        var start = 0
        while (start < head.length && head[start].isWhitespace()) start++
        if (head.startsWith("<?xml", start)) {
            val close = head.indexOf("?>", start)
            val at = head.indexOf("encoding", start)
            if (at >= 0 && (close < 0 || at < close)) {
                val quote = head.indexOfAny(charArrayOf('"', '\''), at)
                if (quote >= 0) {
                    val end = head.indexOf(head[quote], quote + 1)
                    if (end > quote) return head.substring(quote + 1, end).trim()
                }
            }
        }
        // <meta charset="…"> or content="text/html; charset=…".
        val at = head.indexOf("charset=", ignoreCase = true)
        if (at < 0) return null
        val meta = head.lastIndexOf("<meta", at, ignoreCase = true)
        if (meta < 0 || head.indexOf('>', meta) in meta until at) return null
        var a = at + 8
        while (a < head.length && (head[a] == '"' || head[a] == '\'' || head[a] == ' ')) a++
        var e = a
        while (e < head.length && (head[e].isLetterOrDigit() || head[e] == '-' || head[e] == '_' || head[e] == '.' || head[e] == ':')) e++
        return if (e > a) head.substring(a, e) else null
    }

    private val WESTERN: Charset? = try { Charset.forName("windows-1252") } catch (e: Exception) { null }
    private val CYRILLIC: Charset? = try { Charset.forName("windows-1251") } catch (e: Exception) { null }
}
