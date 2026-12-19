package libri.engine.mobi

import libri.engine.book.BookDetails
import libri.engine.book.ContentsEntry
import libri.engine.book.TextBook
import libri.engine.book.chapterTree
import libri.engine.io.BookError
import libri.engine.io.ByteSource
import libri.engine.io.Limits
import libri.engine.io.bytes
import libri.engine.mobi.Huffman.Companion.u16
import libri.engine.mobi.Huffman.Companion.u32
import libri.engine.util.Interner
import libri.engine.xml.Dom
import libri.engine.xml.Name
import java.nio.charset.Charset

/**
 * A MOBI or AZW book, from the format's public description: a Palm database of records, its text Mobipocket's HTML cut
 * into chapters at each `<mbp:pagebreak>` ([MobiMarkup]). KF8 alone (AZW3) is refused; a file with both is read as MOBI.
 */
class MobiBook(private val source: ByteSource, private val names: Interner) : TextBook {
    private val offsets: LongArray
    private val text: ByteArray
    private val textSize: Int
    private val charset: Charset
    private var firstImage = -1
    /** The cover's picture as a `recindex` counts (EXTH 201, from 1), or -1. */
    private var coverIndex = -1L
    private val starts: IntArray
    private val fileposText: Array<String>
    private val fileposAt: IntArray
    /** The guide's table of contents (`<reference type="toc">`), its depths by how far the page indents each link; null for none. */
    private val ownContents: List<ContentsEntry>? by lazy { fromGuide() }
    private val contentsList: List<ContentsEntry> by lazy { ownContents ?: fromChapters() }
    private var tocFilepos: String? = null

    override val details: BookDetails

    init {
        if (source.size < 78) throw BookError(BookError.Kind.Damaged, "too short for a MOBI")
        val header = source.bytes(0, 78)
        val kind = String(header, 60, 8, Charsets.ISO_8859_1)
        if (kind != "BOOKMOBI") throw BookError(BookError.Kind.Unsupported, "not a MOBI")
        val count = u16(header, 76)
        if (count < 2 || 78L + count * 8L > source.size) throw BookError(BookError.Kind.Damaged, "no records")
        val list = source.bytes(78, count * 8)
        offsets = LongArray(count + 1)
        for (i in 0 until count) offsets[i] = u32(list, i * 8)
        offsets[count] = source.size
        val r0 = record(0)
        if (r0.size < 16) throw BookError(BookError.Kind.Damaged, "no MOBI header")
        val compression = u16(r0, 0)
        val textLength = u32(r0, 4).coerceAtMost(Limits.MOBI_TEXT_BYTES.toLong()).toInt()
        val textRecords = u16(r0, 8)
        val encryption = u16(r0, 12)
        if (encryption != 0) throw BookError(BookError.Kind.Protected, "the book is copy-protected")
        val hasMobi = r0.size >= 24 && String(r0, 16, 4, Charsets.ISO_8859_1) == "MOBI"
        val mobiLength = if (hasMobi) u32(r0, 20).toInt() else 0
        val encoding = if (hasMobi) u32(r0, 28).toInt() else 1252
        val version = if (hasMobi && r0.size >= 40) u32(r0, 36).toInt() else 0
        // KF8 alone says version 8; a combined file's record 0 is its MOBI part, version 6 or below.
        if (version >= 8) throw BookError(BookError.Kind.Unsupported, "a KF8 (AZW3) book")
        charset = if (encoding == 65001) Charsets.UTF_8 else codePage(encoding) ?: codePage(1252) ?: Charsets.ISO_8859_1
        var extraFlags = 0
        var fullName = ""
        var huffman: Huffman? = null
        if (hasMobi) {
            if (r0.size >= 112) firstImage = u32(r0, 108).toInt().let { if (it in 1 until count) it else -1 }
            if (mobiLength >= 0xE4 && r0.size >= 0xF4) extraFlags = (u32(r0, 0xF0) and 0xFFFF).toInt()
            val nameAt = if (r0.size >= 92) u32(r0, 84).toInt() else 0
            val nameLength = if (r0.size >= 92) u32(r0, 88).toInt() else 0
            // Compared so that two large numbers cannot overflow and seem to fit.
            if (nameAt > 0 && nameLength > 0 && nameLength <= r0.size - nameAt) fullName = String(r0, nameAt, nameLength, charset)
            if (compression == HUFFMAN && r0.size >= 120) {
                val first = u32(r0, 112).toInt()
                val n = u32(r0, 116).toInt()
                if (first <= 0 || n < 2 || first >= count || n > count - first) throw BookError(BookError.Kind.Damaged, "no Huffman records")
                huffman = Huffman(record(first), (first + 1 until first + n).map { record(it) })
            }
        }
        if (compression != NONE && compression != PALMDOC && compression != HUFFMAN) throw BookError(BookError.Kind.Damaged, "an unknown compression")
        if (compression == HUFFMAN && huffman == null) throw BookError(BookError.Kind.Damaged, "no Huffman records")
        // Room for what the header says, but never more than ten times the file (PalmDOC gives at most five bytes for one).
        val out = ByteBuilder(maxOf(4096L, minOf(textLength.toLong(), source.size * 10) + 4096L).toInt(), Limits.MOBI_TEXT_BYTES)
        for (i in 1..minOf(textRecords, count - 1)) {
            val r = record(i)
            val n = r.size - trailing(r, extraFlags)
            if (n <= 0) continue
            when (compression) {
                PALMDOC -> PalmDoc.unpack(r, n, out)
                HUFFMAN -> huffman!!.unpack(r, n, out)
                else -> out.add(r, 0, n)
            }
        }
        // Kept while the book is open: no more of it than the text needs.
        text = if (out.data.size - out.size > 64 * 1024) out.data.copyOf(out.size) else out.data
        textSize = if (textLength in 1..out.size) textLength else out.size
        starts = pageBreaks()
        val targets = fileposTargets()
        fileposText = targets.map { it.first }.toTypedArray()
        fileposAt = IntArray(targets.size) { targets[it].second }
        details = readDetails(r0, if (hasMobi) mobiLength else 0, fullName, String(header, 0, 32, Charsets.ISO_8859_1).substringBefore('\u0000').replace('_', ' '))
    }

    override val heldBytes: Long get() = text.size.toLong() + offsets.size * 8L + starts.size * 4L

    override val chapterCount: Int get() = starts.size - 1
    override fun chapterPath(index: Int): String = "part$index.html"
    override fun chapterSize(index: Int): Long = (starts[index + 1] - starts[index]).toLong()
    override fun chapterIsLinear(index: Int): Boolean = true
    override fun chapterIsHtml(index: Int): Boolean = true
    override fun chapterBytes(index: Int): ByteArray = MobiMarkup.chapter(this, index)

    override fun chapterOf(path: String): Int {
        if (!path.startsWith("part") || !path.endsWith(".html")) return -1
        val n = path.substring(4, path.length - 5).toIntOrNull() ?: return -1
        return if (n in 0 until chapterCount) n else -1
    }

    /** A picture: `rec/N` is the N-th record from the first picture's, from 1. Null for a damaged record too: it costs only itself. */
    override fun resource(path: String): ByteArray? {
        if (!path.startsWith("rec/") || firstImage < 0) return null
        val n = path.substring(4).toIntOrNull() ?: return null
        val r = firstImage + n - 1
        if (n < 1 || r >= offsets.size - 1) return null
        return try { record(r) } catch (e: BookError) { null }
    }

    /** The book's own contents, else each chapter by its first heading. Made once and kept. */
    override fun contents(): List<ContentsEntry> = contentsList

    override val contentsOwn: Boolean get() = ownContents != null

    // ---- what MobiMarkup reads ----

    /** The cover's picture (`rec/N`) when the text never shows it itself, else null: the page the book opens on ([MobiMarkup]). */
    internal val coverToShow: String? by lazy {
        if (coverIndex < 1 || coverIndex > Int.MAX_VALUE || resource("rec/$coverIndex") == null) null
        else if (shows(coverIndex)) null else "rec/$coverIndex"
    }

    /** Whether any `recindex` in the text is `n`. */
    private fun shows(n: Long): Boolean {
        val key = "recindex".toByteArray(Charsets.ISO_8859_1)
        var i = 0
        while (i <= textSize - key.size) {
            var k = 0
            while (k < key.size && (text[i + k].toInt() or 0x20) == key[k].toInt()) k++
            if (k < key.size) { i++; continue }
            var j = i + key.size
            while (j < textSize && (text[j] == ' '.code.toByte() || text[j] == '='.code.toByte() || text[j] == '"'.code.toByte() || text[j] == '\''.code.toByte())) j++
            var v = 0L
            var digits = 0
            while (j < textSize && text[j] in '0'.code.toByte()..'9'.code.toByte() && digits < 11) { v = v * 10 + (text[j] - '0'.code.toByte()); j++; digits++ }
            if (digits > 0 && v == n) return true
            i = j
        }
        return false
    }

    internal val textBytes: ByteArray get() = text
    internal val textCharset: Charset get() = charset
    internal fun chapterStart(index: Int): Int = starts[index]
    internal fun chapterEnd(index: Int): Int = starts[index + 1]
    internal val anchorCount: Int get() = fileposAt.size
    internal fun anchorAt(i: Int): Int = fileposAt[i]
    internal fun anchorText(i: Int): String = fileposText[i]

    /** The chapter a byte of the text is in (where a filepos link leads). */
    internal fun chapterAt(filepos: Int): Int {
        var lo = 0
        var hi = chapterCount - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (starts[mid] <= filepos) lo = mid else hi = mid - 1
        }
        return lo
    }

    // ---- reading the file ----

    private fun record(i: Int): ByteArray {
        val from = offsets[i]
        val to = offsets[i + 1]
        if (from < 0 || to < from || to > source.size || to - from > Limits.ENTRY_BYTES) throw BookError(BookError.Kind.Damaged, "a damaged record")
        return source.bytes(from, (to - from).toInt())
    }

    /** How many bytes at a text record's end are trailing entries, not text: one per flag above the first, then the multibyte one. */
    private fun trailing(r: ByteArray, flags: Int): Int {
        var size = 0
        var f = flags ushr 1
        while (f != 0) {
            if (f and 1 != 0) size += backwardNumber(r, r.size - size)
            f = f ushr 1
        }
        if (flags and 1 != 0) {
            val at = r.size - size - 1
            if (at >= 0) size += (r[at].toInt() and 3) + 1
        }
        return size.coerceIn(0, r.size)
    }

    /** A size written backwards from `end`: seven bits a byte, the last byte read (the first written) marked by its high bit. */
    private fun backwardNumber(r: ByteArray, end: Int): Int {
        var value = 0
        var shift = 0
        var i = end - 1
        while (i >= 0 && shift < 28) {
            val b = r[i].toInt() and 0xFF
            value = value or ((b and 0x7F) shl shift)
            shift += 7
            if (b and 0x80 != 0) break
            i--
        }
        return value
    }

    /** Where each chapter starts: 0, then each `<mbp:pagebreak>`'s `<`, then the text's end. */
    private fun pageBreaks(): IntArray {
        val out = ArrayList<Int>()
        out.add(0)
        var i = 0
        while (i < textSize) {
            if (text[i] == '<'.code.toByte()) {
                val end = MobiMarkup.pageBreakEnd(text, i, textSize)
                if (end > 0) { out.add(i); i = end; continue }
            }
            i++
        }
        out.add(textSize)
        return out.toIntArray()
    }

    /** Every distinct filepos a tag names, with its number, in the order of the numbers. */
    private fun fileposTargets(): List<Pair<String, Int>> {
        val seen = LinkedHashMap<String, Int>()
        val key = "filepos=".toByteArray()
        var i = 0
        var tagOpen = false
        while (i < textSize) {
            val b = text[i]
            if (b == '<'.code.toByte()) tagOpen = true
            else if (b == '>'.code.toByte()) tagOpen = false
            else if (tagOpen && (b == 'f'.code.toByte() || b == 'F'.code.toByte()) && matches(i, key)) {
                var j = i + key.size
                if (j < textSize && (text[j] == '"'.code.toByte() || text[j] == '\''.code.toByte())) j++
                val from = j
                while (j < textSize && text[j] >= '0'.code.toByte() && text[j] <= '9'.code.toByte()) j++
                if (j > from && j - from < 11) {
                    val digits = String(text, from, j - from, Charsets.ISO_8859_1)
                    seen.putIfAbsent(digits, digits.toLong().coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                    // The guide's table of contents, in the first chapter's head.
                    if (tocFilepos == null && i < starts.getOrElse(1) { textSize } && isTocReference(i)) tocFilepos = digits
                }
                i = j
                continue
            }
            i++
        }
        return seen.entries.map { it.key to it.value }.sortedBy { it.second }
    }

    private fun matches(at: Int, key: ByteArray): Boolean {
        if (at + key.size > textSize) return false
        for (k in key.indices) {
            var b = text[at + k].toInt()
            if (b in 'A'.code..'Z'.code) b += 32
            if (b != key[k].toInt()) return false
        }
        return true
    }

    /** Whether the tag around byte `at` is a `<reference>` of type toc. */
    private fun isTocReference(at: Int): Boolean {
        var open = at
        while (open > 0 && text[open] != '<'.code.toByte()) open--
        var close = at
        while (close < textSize && text[close] != '>'.code.toByte()) close++
        val tag = String(text, open, close - open, Charsets.ISO_8859_1).lowercase()
        return tag.startsWith("<reference") && Regex("type\\s*=\\s*[\"']?[^\"'>]*toc").containsMatchIn(tag)
    }

    private fun readDetails(r0: ByteArray, mobiLength: Int, fullName: String, palmName: String): BookDetails {
        var title = ""
        val authors = ArrayList<String>()
        var language = ""
        var identifier = ""
        var cover: String? = null
        var thumb: String? = null
        val at = 16 + mobiLength
        if (mobiLength > 0 && mobiLength <= r0.size - 28 && r0.size >= 132 && u32(r0, 128) and 0x40 != 0L && String(r0, at, 4, Charsets.ISO_8859_1) == "EXTH") {
            val n = u32(r0, at + 8).toInt()
            var p = at + 12
            for (k in 0 until n) {
                if (p + 8 > r0.size) break
                val type = u32(r0, p).toInt()
                val size = u32(r0, p + 4).toInt()
                if (size < 8 || size > r0.size - p) break
                val value = { String(r0, p + 8, size - 8, charset).trim() }
                when (type) {
                    100 -> value().let { if (it.isNotEmpty()) authors.add(it) }
                    503 -> title = value()
                    524 -> language = value()
                    104 -> if (identifier.isEmpty()) identifier = value()
                    113 -> identifier = value()
                    201 -> if (size >= 12) { coverIndex = u32(r0, p + 8) + 1; cover = "rec/$coverIndex" }
                    202 -> if (size >= 12) thumb = "rec/${u32(r0, p + 8) + 1}"
                }
                p += size
            }
        }
        if (title.isEmpty()) title = fullName.trim()
        if (title.isEmpty()) title = palmName.trim()
        return BookDetails(title, authors, language, identifier, cover ?: thumb)
    }

    private fun fromGuide(): List<ContentsEntry>? {
        val target = tocFilepos ?: return null
        val number = target.toLongOrNull()?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: return null
        val chapter = chapterAt(number)
        val dom = chapterTree(chapter, names)
        val filepos = names.intern("filepos")
        val found = ArrayList<Triple<String, String, Int>>()
        for (node in 1 until dom.size) {
            if (!dom.isElement(node) || dom.tag[node] != Name.A) continue
            val to = dom.attrText(node, filepos)?.trim()?.trim('"', '\'') ?: continue
            if (to.isEmpty() || to.any { it !in '0'..'9' }) continue
            found.add(Triple(clean(dom.textOf(node)), to, indent(dom, node)))
        }
        if (found.isEmpty()) return null
        val levels = found.map { it.third }.distinct().sorted()
        return found.map { (title, to, indent) ->
            ContentsEntry(title, chapterAt(to.toLong().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()), "filepos$to", levels.indexOf(indent).coerceAtMost(Limits.CONTENTS_DEPTH))
        }
    }

    /** How far a contents link is set in, by the quotes and paragraphs around it (a MOBI's only means of indenting). */
    private fun indent(dom: Dom, node: Int): Int {
        var x = 0
        var n = dom.parent[node]
        while (n > 0) {
            if (dom.tag[n] == Name.BLOCKQUOTE) x += 4 else if (dom.tag[n] == Name.P) x += 3
            n = dom.parent[n]
        }
        return x
    }

    private fun fromChapters(): List<ContentsEntry> {
        val out = ArrayList<ContentsEntry>()
        for (c in 0 until chapterCount) {
            val dom = chapterTree(c, names)
            var title = ""
            for (node in 1 until dom.size) {
                if (dom.isElement(node) && dom.tag[node] in Name.H1..Name.H6) { title = clean(dom.textOf(node)); break }
            }
            out.add(ContentsEntry(title, c, null, 0))
        }
        return out
    }

    private fun clean(text: String): String {
        val out = StringBuilder(text.length)
        for (c in text) if (c <= ' ' || c == '\u00A0') { if (out.isNotEmpty() && out[out.length - 1] != ' ') out.append(' ') } else out.append(c)
        if (out.isNotEmpty() && out[out.length - 1] == ' ') out.setLength(out.length - 1)
        return out.toString()
    }

    private companion object {
        const val NONE = 1
        const val PALMDOC = 2
        const val HUFFMAN = 17480

        fun codePage(n: Int): Charset? = try { Charset.forName("windows-$n") } catch (e: Exception) { null }
    }
}
