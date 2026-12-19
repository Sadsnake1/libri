package libri.engine.pages

import libri.engine.io.ByteSource
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/*
 * The smallest reader of a PDF's objects that PdfScans, PdfOutline, PdfLinks and PdfText need: the cross-reference
 * (table, streams and the two mixed), object streams, the object syntax, streams with ASCIIHex, ASCII85, Flate and the PNG
 * predictors, and the page tree with what pages inherit. Written from ISO 32000-1, 7.3 to 7.8. Anything it cannot follow
 * throws PdfBroken.
 */

internal class PdfBroken(why: String) : Exception(why, null, false, false)

/** Two transforms (a b c d e f) one after the other: `m`, then `n` (the specification's order, row vectors). */
internal fun multiply(m: DoubleArray, n: DoubleArray): DoubleArray = DoubleArray(6).also { multiplyInto(m, n, it) }

/** [multiply] into `into`, which is neither `m` nor `n`. */
internal fun multiplyInto(m: DoubleArray, n: DoubleArray, into: DoubleArray) {
    into[0] = m[0] * n[0] + m[1] * n[2]
    into[1] = m[0] * n[1] + m[1] * n[3]
    into[2] = m[2] * n[0] + m[3] * n[2]
    into[3] = m[2] * n[1] + m[3] * n[3]
    into[4] = m[4] * n[0] + m[5] * n[2] + n[4]
    into[5] = m[4] * n[1] + m[5] * n[3] + n[5]
}

internal class PdfName(@JvmField val name: String) {
    override fun equals(other: Any?): Boolean = other is PdfName && other.name == name
    override fun hashCode(): Int = name.hashCode()
    override fun toString(): String = "/$name"
}

internal class PdfRef(@JvmField val num: Int, @JvmField val gen: Int)
internal class PdfString(@JvmField val bytes: ByteArray)
/** An operator in a content stream, or a keyword (obj, stream, R) while objects are read. */
internal class PdfWord(@JvmField val word: String)
internal class PdfDict(@JvmField val map: HashMap<String, Any?>) {
    operator fun get(key: String): Any? = map[key]
}

/** A stream: its dictionary and where its bytes lie in the file (or in a decoded object stream: never, by the spec). */
internal class PdfStream(@JvmField val dict: PdfDict, @JvmField val start: Long, @JvmField val length: Long)

/** Bytes read by position: the file through a few kept blocks, or an array (a decoded stream). -1 past the end. */
internal interface PdfBytes {
    val size: Long
    fun at(pos: Long): Int
}

internal class ArrayBytes(private val a: ByteArray) : PdfBytes {
    override val size: Long get() = a.size.toLong()
    override fun at(pos: Long): Int = if (pos < 0 || pos >= a.size) -1 else a[pos.toInt()].toInt() and 0xFF
}

/** A file read in 16 KB blocks, the last eight kept. */
internal class FileBytes(private val source: ByteSource) : PdfBytes {
    override val size: Long = source.size
    private val blocks = LinkedHashMap<Long, ByteArray>(16, 0.75f, true)
    /** The block read last: almost every byte asked for is in it (no lookup, no boxing per byte). */
    private var lastN = -1L
    private var last: ByteArray? = null

    override fun at(pos: Long): Int {
        if (pos < 0 || pos >= size) return -1
        val n = pos ushr BLOCK_BITS
        val block = if (n == lastN) last!! else (blocks[n] ?: load(n)).also { lastN = n; last = it }
        return block[(pos and BLOCK_MASK).toInt()].toInt() and 0xFF
    }

    private fun load(n: Long): ByteArray {
        val start = n shl BLOCK_BITS
        val out = filled(start, minOf(BLOCK.toLong(), size - start).toInt())
        if (blocks.size >= 8) blocks.remove(blocks.keys.first())
        blocks[n] = out
        return out
    }

    fun range(pos: Long, length: Int): ByteArray {
        if (pos < 0 || length < 0 || pos + length > size) throw PdfBroken("a range runs past the file")
        return filled(pos, length)
    }

    /** `length` bytes from `pos`. A file that cannot be read now is a broken file to the parser, never an error that escapes. */
    private fun filled(pos: Long, length: Int): ByteArray {
        val out = ByteArray(length)
        var done = 0
        while (done < length) {
            val got = try {
                source.read(pos + done, out, done, length - done)
            } catch (e: IOException) {
                throw PdfBroken("the file could not be read: $e")
            }
            if (got <= 0) throw PdfBroken("the file ended early")
            done += got
        }
        return out
    }

    private companion object {
        const val BLOCK_BITS = 14
        const val BLOCK = 1 shl BLOCK_BITS
        const val BLOCK_MASK = (BLOCK - 1).toLong()
    }
}

/** Reads objects and words from bytes, from a position on (section 7.2 and 7.3 of the specification). */
internal class PdfLexer(private val b: PdfBytes, var pos: Long) {
    fun skipSpace() {
        while (true) {
            val c = b.at(pos)
            if (c < 0) return
            if (isSpace(c)) { pos++; continue }
            if (c == '%'.code) {
                while (true) { val d = b.at(pos); if (d < 0 || d == 10 || d == 13) break; pos++ }
                continue
            }
            return
        }
    }

    /** The next object, a word (keyword or operator), or null at the end. `depth` guards against nesting without end. */
    fun next(depth: Int = 0): Any? {
        if (depth > 64) throw PdfBroken("nested too deep")
        skipSpace()
        val c = b.at(pos)
        if (c < 0) return END
        when (c) {
            '/'.code -> { pos++; return PdfName(nameText()) }
            '('.code -> { pos++; return PdfString(literal()) }
            '['.code -> {
                pos++
                val list = ArrayList<Any?>()
                while (true) {
                    skipSpace()
                    if (b.at(pos) == ']'.code) { pos++; return list }
                    if (b.at(pos) < 0) throw PdfBroken("an array runs to the end")
                    val v = next(depth + 1)
                    if (v === END) throw PdfBroken("an array runs to the end")
                    list.add(if (v is PdfWord && v.word == "null") null else v)
                }
            }
            '<'.code -> {
                if (b.at(pos + 1) == '<'.code) {
                    pos += 2
                    val map = HashMap<String, Any?>()
                    while (true) {
                        skipSpace()
                        if (b.at(pos) == '>'.code && b.at(pos + 1) == '>'.code) { pos += 2; return PdfDict(map) }
                        val key = next(depth + 1)
                        if (key !is PdfName) throw PdfBroken("a dictionary key is not a name")
                        val v = next(depth + 1)
                        if (v === END) throw PdfBroken("a dictionary runs to the end")
                        map[key.name] = if (v is PdfWord && v.word == "null") null else v
                    }
                }
                pos++
                return PdfString(hex())
            }
            ']'.code, '>'.code, ')'.code, '{'.code, '}'.code -> { pos++; return PdfWord(c.toChar().toString()) }
        }
        if (c == '+'.code || c == '-'.code || c == '.'.code || c in 48..57) {
            val start = pos
            val number = number()
            // An integer may be the start of a reference: "12 0 R".
            if (number is Long && number >= 0) {
                val after = pos
                skipSpace()
                val g = b.at(pos)
                if (g in 48..57) {
                    val genStart = pos
                    val gen = number()
                    if (gen is Long) {
                        skipSpace()
                        if (b.at(pos) == 'R'.code && !isRegular(b.at(pos + 1))) {
                            pos++
                            return PdfRef(number.toInt(), gen.toInt())
                        }
                    }
                    pos = genStart
                }
                pos = after
            }
            if (pos == start) pos++
            return number
        }
        // A keyword or an operator: regular characters up to a delimiter or space.
        val start = pos
        while (isRegular(b.at(pos))) pos++
        if (pos == start) { pos++; return PdfWord(c.toChar().toString()) }
        val word = text(start, pos)
        return when (word) {
            "true" -> true
            "false" -> false
            else -> PdfWord(word)
        }
    }

    private fun number(): Any {
        val start = pos
        if (b.at(pos) == '+'.code || b.at(pos) == '-'.code) pos++
        var dot = false
        while (true) {
            val c = b.at(pos)
            if (c in 48..57) { pos++; continue }
            if (c == '.'.code && !dot) { dot = true; pos++; continue }
            break
        }
        val t = text(start, pos)
        if (!dot) return t.toLongOrNull() ?: 0L
        return t.toDoubleOrNull() ?: 0.0
    }

    private fun nameText(): String {
        val out = StringBuilder()
        while (true) {
            val c = b.at(pos)
            if (!isRegular(c)) break
            if (c == '#'.code) {
                val h = hexValue(b.at(pos + 1))
                val l = hexValue(b.at(pos + 2))
                if (h >= 0 && l >= 0) { out.append(((h shl 4) or l).toChar()); pos += 3; continue }
            }
            out.append(c.toChar())
            pos++
        }
        return out.toString()
    }

    private fun literal(): ByteArray {
        val out = ByteArrayOutputStream()
        var depth = 1
        while (true) {
            val c = b.at(pos)
            if (c < 0) throw PdfBroken("a string runs to the end")
            pos++
            when (c) {
                '('.code -> { depth++; out.write(c) }
                ')'.code -> { depth--; if (depth == 0) return out.toByteArray(); out.write(c) }
                '\\'.code -> {
                    val e = b.at(pos)
                    pos++
                    when (e) {
                        'n'.code -> out.write(10)
                        'r'.code -> out.write(13)
                        't'.code -> out.write(9)
                        'b'.code -> out.write(8)
                        'f'.code -> out.write(12)
                        13 -> if (b.at(pos) == 10) pos++
                        10 -> {}
                        in 48..55 -> {
                            var v = e - 48
                            repeat(2) { val d = b.at(pos); if (d in 48..55) { v = v * 8 + (d - 48); pos++ } }
                            out.write(v and 0xFF)
                        }
                        -1 -> throw PdfBroken("a string runs to the end")
                        else -> out.write(e)
                    }
                }
                else -> out.write(c)
            }
        }
    }

    private fun hex(): ByteArray {
        val out = ByteArrayOutputStream()
        var high = -1
        while (true) {
            val c = b.at(pos)
            if (c < 0) throw PdfBroken("a hex string runs to the end")
            pos++
            if (c == '>'.code) break
            val v = hexValue(c)
            if (v < 0) continue
            if (high < 0) high = v else { out.write((high shl 4) or v); high = -1 }
        }
        if (high >= 0) out.write(high shl 4)
        return out.toByteArray()
    }

    private fun text(from: Long, to: Long): String {
        val sb = StringBuilder((to - from).toInt())
        var p = from
        while (p < to) { sb.append(b.at(p).toChar()); p++ }
        return sb.toString()
    }

    companion object {
        /** The end of the bytes. */
        val END = PdfWord("")

        fun isSpace(c: Int): Boolean = c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32
        fun isDelimiter(c: Int): Boolean = c == '('.code || c == ')'.code || c == '<'.code || c == '>'.code || c == '['.code ||
            c == ']'.code || c == '{'.code || c == '}'.code || c == '/'.code || c == '%'.code
        fun isRegular(c: Int): Boolean = c >= 0 && !isSpace(c) && !isDelimiter(c)
        fun hexValue(c: Int): Int = when (c) {
            in 48..57 -> c - 48
            in 65..70 -> c - 55
            in 97..102 -> c - 87
            else -> -1
        }
    }
}

/**
 * A PDF's objects: the cross-reference read once (newest section first, older ones by /Prev), each object read when
 * asked and kept. Not thread-safe: the caller holds its lock.
 */
internal class PdfFile(source: ByteSource) {
    private val bytes = FileBytes(source)
    /** Object number: (type 1, offset) or (type 2, object stream number, index). */
    private val offsets = HashMap<Int, Long>()
    private val packed = HashMap<Int, Long>()
    private val cache = HashMap<Int, Any?>()
    /** Object streams decoded, the most recently used last; at most [MOST_STREAMS] kept. */
    private val streams = LinkedHashMap<Int, Pair<IntArray, ByteArray>>(8, 0.75f, true)

    val objectsKept: Int get() = cache.size
    val streamsKept: Int get() = streams.size

    /** Lets the objects read go when there are more than [MOST_OBJECTS]. Called between questions, never while one is read. */
    fun trim() {
        if (cache.size > MOST_OBJECTS) cache.clear()
    }
    val trailer: PdfDict

    init {
        trailer = readCrossReference()
    }

    val encrypted: Boolean get() = trailer["Encrypt"] != null

    /** An object, with a reference followed (a chain of references too, a few deep). */
    fun resolve(v: Any?): Any? {
        var x = v
        var n = 0
        while (x is PdfRef) {
            if (++n > 16) throw PdfBroken("references go round")
            x = load(x.num)
        }
        return x
    }

    fun dict(v: Any?): PdfDict? = when (val r = resolve(v)) {
        is PdfDict -> r
        is PdfStream -> r.dict
        else -> null
    }

    fun stream(v: Any?): PdfStream? = resolve(v) as? PdfStream

    fun number(v: Any?): Double? = (resolve(v) as? Number)?.toDouble()

    fun name(v: Any?): String? = (resolve(v) as? PdfName)?.name

    fun array(v: Any?): List<Any?>? = resolve(v) as? List<Any?>

    /** A stream's bytes as written in the file, undecoded (a JPEG's are the picture itself). */
    fun raw(s: PdfStream, most: Int): ByteArray {
        if (s.length > most) throw PdfBroken("a stream is larger than allowed")
        return bytes.range(s.start, s.length.toInt())
    }

    /**
     * A stream decoded through its filters in turn: ASCIIHex, ASCII85 and Flate (with or without a PNG predictor). Any
     * other filter is not followed.
     */
    fun decoded(s: PdfStream, most: Int): ByteArray {
        val filters = filterNames(s.dict["Filter"])
        var data = raw(s, most)
        if (filters.isEmpty()) return data
        val parmsList = resolve(s.dict["DecodeParms"]).let { if (it is List<*>) it else listOf(it) }
        for ((i, filter) in filters.withIndex()) {
            data = when (filter) {
                "ASCIIHexDecode", "AHx" -> asciiHex(data, most)
                "ASCII85Decode", "A85" -> ascii85(data, most)
                "FlateDecode", "Fl" -> {
                    val inflated = inflate(data, most)
                    val parms = resolve(parmsList.getOrNull(i)) as? PdfDict
                    val predictor = number(parms?.get("Predictor"))?.toInt() ?: 1
                    if (predictor <= 1) inflated
                    else if (predictor < 10) throw PdfBroken("a TIFF predictor")
                    else unpredict(
                        inflated,
                        number(parms?.get("Colors"))?.toInt() ?: 1,
                        number(parms?.get("BitsPerComponent"))?.toInt() ?: 8,
                        number(parms?.get("Columns"))?.toInt() ?: 1,
                    )
                }
                else -> throw PdfBroken("a filter not followed: $filters")
            }
        }
        return data
    }

    fun filterNames(v: Any?): List<String> = when (val f = resolve(v)) {
        null -> emptyList()
        is PdfName -> listOf(f.name)
        is List<*> -> f.map { name(it) ?: throw PdfBroken("a filter that is not a name") }
        else -> throw PdfBroken("a filter that is not a name")
    }

    // ---- the page tree ----

    /** Page `index` (from 0) and what it inherits: its own dictionary and the inherited Resources, MediaBox, CropBox, Rotate. */
    class Page(val dict: PdfDict, val resources: PdfDict?, val mediaBox: List<Any?>?, val cropBox: List<Any?>?, val rotate: Int) {
        /** How far the page is shown turned clockwise: 0, 90, 180 or 270 degrees (a turn between them taken down). */
        val turn: Int get() = ((rotate % 360) + 360) % 360 / 90 * 90
    }

    /** The page's box as the PDF code shows it: the crop box within the media box (left, bottom, right, top). */
    fun shownBox(page: Page): DoubleArray? {
        val media = rect(page.mediaBox) ?: return null
        val crop = rect(page.cropBox) ?: return media
        val out = doubleArrayOf(maxOf(media[0], crop[0]), maxOf(media[1], crop[1]), minOf(media[2], crop[2]), minOf(media[3], crop[3]))
        return if (out[2] > out[0] && out[3] > out[1]) out else null
    }

    /** A rectangle's four numbers in order (left, bottom, right, top); null unless there are four. */
    private fun rect(a: List<Any?>?): DoubleArray? {
        if (a == null || a.size != 4) return null
        val v = DoubleArray(4) { number(a[it]) ?: return null }
        return doubleArrayOf(minOf(v[0], v[2]), minOf(v[1], v[3]), maxOf(v[0], v[2]), maxOf(v[1], v[3]))
    }

    fun page(index: Int): Page {
        val root = dict(trailer["Root"]) ?: throw PdfBroken("no catalog")
        var node = dict(root["Pages"]) ?: throw PdfBroken("no page tree")
        var resources: Any? = null
        var media: Any? = null
        var crop: Any? = null
        var rotate: Any? = null
        var left = index
        var depth = 0
        while (true) {
            if (++depth > 64) throw PdfBroken("the page tree goes too deep")
            node["Resources"]?.let { resources = it }
            node["MediaBox"]?.let { media = it }
            node["CropBox"]?.let { crop = it }
            node["Rotate"]?.let { rotate = it }
            if (name(node["Type"]) == "Page" || node["Kids"] == null) {
                if (left != 0) throw PdfBroken("page not found")
                return Page(node, dict(resources), array(media), array(crop), number(rotate)?.toInt() ?: 0)
            }
            val kids = array(node["Kids"]) ?: throw PdfBroken("a page tree node without kids")
            var next: PdfDict? = null
            for (k in kids) {
                val kid = dict(k) ?: continue
                val isPage = name(kid["Type"]) == "Page" || kid["Kids"] == null
                val count = if (isPage) 1 else (number(kid["Count"])?.toInt() ?: throw PdfBroken("a node without a count"))
                if (left < count) { next = kid; break }
                left -= count
            }
            node = next ?: throw PdfBroken("page not found")
        }
    }

    // ---- reading objects ----

    private fun load(num: Int): Any? {
        if (cache.containsKey(num)) return cache[num]
        cache[num] = null // a reference to itself while it is read ends as null
        val value = offsets[num]?.let { readAt(it, num) } ?: packed[num]?.let { readPacked(num, (it ushr 32).toInt(), (it and 0xFFFFFFFFL).toInt()) }
        cache[num] = value
        return value
    }

    /** "num gen obj <object> [stream … endstream] endobj" at a position. */
    private fun readAt(offset: Long, expect: Int): Any? {
        val lx = PdfLexer(bytes, offset)
        val n = lx.next()
        lx.next()
        val word = lx.next()
        if (n !is Long || word !is PdfWord || word.word != "obj") throw PdfBroken("no object at its offset")
        if (expect >= 0 && n.toInt() != expect) throw PdfBroken("another object at its offset")
        val v = lx.next()
        if (v is PdfDict) {
            val save = lx.pos
            val after = lx.next()
            if (after is PdfWord && after.word == "stream") {
                // The data starts after the end of the line that follows "stream".
                var p = lx.pos
                if (bytes.at(p) == 13) p++
                if (bytes.at(p) == 10) p++
                val length = streamLength(v, p)
                return PdfStream(v, p, length)
            }
            lx.pos = save
        }
        return if (v is PdfWord && v.word == "null") null else v
    }

    /** A stream's length: its /Length when "endstream" follows it, else found by looking for "endstream". */
    private fun streamLength(d: PdfDict, start: Long): Long {
        val said = (resolve(d["Length"]) as? Number)?.toLong()
        if (said != null && said >= 0 && start + said <= bytes.size && endsAt(start + said)) return said
        // Look for "endstream", then step back over the end of line before it.
        var p = start
        val limit = bytes.size
        while (p < limit) {
            if (bytes.at(p) == 'e'.code && matches(p, "endstream")) {
                var end = p
                if (end > start && bytes.at(end - 1) == 10) end--
                if (end > start && bytes.at(end - 1) == 13) end--
                return end - start
            }
            p++
        }
        throw PdfBroken("a stream without its end")
    }

    private fun endsAt(p: Long): Boolean {
        var q = p
        while (PdfLexer.isSpace(bytes.at(q))) q++
        return matches(q, "endstream")
    }

    private fun matches(p: Long, word: String): Boolean {
        for (i in word.indices) if (bytes.at(p + i) != word[i].code) return false
        return true
    }

    /** Object `num`, the `index`th in object stream `stream`. */
    private fun readPacked(num: Int, stream: Int, index: Int): Any? {
        val (heads, data) = streams.getOrPut(stream) {
            val s = resolve(PdfRef(stream, 0)) as? PdfStream ?: throw PdfBroken("no object stream")
            val count = number(s.dict["N"])?.toInt() ?: throw PdfBroken("an object stream without N")
            val first = number(s.dict["First"])?.toLong() ?: throw PdfBroken("an object stream without First")
            if (count < 0 || count > 1_000_000) throw PdfBroken("an object stream too large")
            val data = decoded(s, MAX_STREAM)
            val lx = PdfLexer(ArrayBytes(data), 0)
            val heads = IntArray(count * 2)
            for (i in 0 until count) {
                heads[i * 2] = (lx.next() as? Long)?.toInt() ?: throw PdfBroken("an object stream's header")
                heads[i * 2 + 1] = ((lx.next() as? Long) ?: throw PdfBroken("an object stream's header")).toInt() + first.toInt()
            }
            heads to data
        }
        while (streams.size > MOST_STREAMS) streams.remove(streams.keys.first())
        if (index < 0 || index * 2 + 1 >= heads.size || heads[index * 2] != num) {
            // The index is a hint; find the object by its number.
            for (i in 0 until heads.size / 2) if (heads[i * 2] == num) return parsePacked(data, heads[i * 2 + 1])
            throw PdfBroken("an object not in its stream")
        }
        return parsePacked(data, heads[index * 2 + 1])
    }

    private fun parsePacked(data: ByteArray, at: Int): Any? {
        val v = PdfLexer(ArrayBytes(data), at.toLong()).next()
        return if (v is PdfWord) null else v
    }

    // ---- the cross-reference ----

    private fun readCrossReference(): PdfDict {
        var at = startXref()
        var first: PdfDict? = null
        val seen = HashSet<Long>()
        while (at >= 0 && seen.add(at)) {
            val trailer = readSection(at)
            if (first == null) first = trailer
            // A file mixing both kinds names its stream from the table's trailer.
            (resolveLong(trailer["XRefStm"]))?.let { if (seen.add(it)) readSection(it) }
            at = resolveLong(trailer["Prev"]) ?: -1
        }
        return first ?: throw PdfBroken("no trailer")
    }

    private fun resolveLong(v: Any?): Long? = (v as? Number)?.toLong()

    private fun startXref(): Long {
        val size = bytes.size
        val from = maxOf(0L, size - 2048)
        var p = size - 9
        while (p >= from) {
            if (bytes.at(p) == 's'.code && matches(p, "startxref")) {
                val lx = PdfLexer(bytes, p + 9)
                return (lx.next() as? Long) ?: throw PdfBroken("startxref without a number")
            }
            p--
        }
        throw PdfBroken("no startxref")
    }

    /** One section (a table and its trailer, or a cross-reference stream) read into the maps; entries already there stay. */
    private fun readSection(at: Long): PdfDict {
        val lx = PdfLexer(bytes, at)
        lx.skipSpace()
        if (matches(lx.pos, "xref")) {
            lx.pos += 4
            while (true) {
                val start = lx.next()
                if (start is PdfWord && start.word == "trailer") {
                    return lx.next() as? PdfDict ?: throw PdfBroken("a trailer that is not a dictionary")
                }
                val count = lx.next()
                if (start !is Long || count !is Long || count < 0 || count > 10_000_000) throw PdfBroken("a damaged table")
                for (i in 0 until count) {
                    val offset = lx.next() as? Long ?: throw PdfBroken("a damaged table entry")
                    lx.next()
                    val kind = (lx.next() as? PdfWord)?.word ?: throw PdfBroken("a damaged table entry")
                    val num = (start + i).toInt()
                    if (kind == "n" && offset > 0 && num !in offsets && num !in packed) offsets[num] = offset
                }
            }
        }
        // A cross-reference stream.
        val s = readAt(at, -1) as? PdfStream ?: throw PdfBroken("no cross-reference at startxref")
        if (name(s.dict["Type"]) != "XRef") throw PdfBroken("not a cross-reference stream")
        val w = (s.dict["W"] as? List<*>)?.map { (it as? Number)?.toInt() ?: 0 } ?: throw PdfBroken("no W")
        // A row of no bytes would never run out of data.
        if (w.size != 3 || w.any { it < 0 || it > 8 } || w.sum() == 0) throw PdfBroken("a bad W")
        val size = (s.dict["Size"] as? Number)?.toInt() ?: 0
        val index = (s.dict["Index"] as? List<*>)?.map { (it as? Number)?.toInt() ?: 0 } ?: listOf(0, size)
        val data = decoded(s, MAX_STREAM)
        val row = w.sum()
        var p = 0
        var k = 0
        while (k + 1 < index.size) {
            val start = index[k]
            // Never more rows than the data holds, whatever the file says.
            val count = minOf(index[k + 1], (data.size - p) / row)
            for (i in 0 until count) {
                if (p + row > data.size) break
                val type = if (w[0] == 0) 1L else field(data, p, w[0])
                val a = field(data, p + w[0], w[1])
                val b = field(data, p + w[0] + w[1], w[2])
                p += row
                val num = start + i
                if (num in offsets || num in packed) continue
                when (type) {
                    1L -> if (a > 0) offsets[num] = a
                    2L -> packed[num] = (a shl 32) or (b and 0xFFFFFFFFL)
                }
            }
            k += 2
        }
        return s.dict
    }

    private fun field(d: ByteArray, at: Int, width: Int): Long {
        var v = 0L
        for (i in 0 until width) v = (v shl 8) or (d[at + i].toLong() and 0xFF)
        return v
    }

    companion object {
        /** The most a stream this reader decodes may hold (an object stream, a cross-reference, a page's content). */
        const val MAX_STREAM = 64 * 1024 * 1024
        /** The objects kept read, and the object streams kept decoded, at most. */
        const val MOST_OBJECTS = 4096
        const val MOST_STREAMS = 4

        private fun inflate(data: ByteArray, most: Int): ByteArray {
            val inflater = Inflater()
            try {
                inflater.setInput(data)
                var out = ByteArray(maxOf(256, minOf(most, data.size * 4)))
                var n = 0
                while (!inflater.finished()) {
                    if (n == out.size) {
                        if (out.size >= most) throw PdfBroken("a stream inflates past the limit")
                        out = out.copyOf(minOf(most.toLong(), out.size * 2L).toInt())
                    }
                    val got = inflater.inflate(out, n, out.size - n)
                    if (got == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                    n += got
                }
                return out.copyOf(n)
            } catch (e: DataFormatException) {
                throw PdfBroken("a stream does not inflate")
            } finally {
                inflater.end()
            }
        }

        /** The PNG predictors (10 to 15): each row starts with its own filter byte. */
        private fun unpredict(data: ByteArray, colors: Int, bits: Int, columns: Int): ByteArray {
            val bpp = maxOf(1, (colors * bits + 7) / 8)
            // A row is no wider than the data it comes in; counted in Long, so a huge product cannot wrap round.
            val wide = (colors.toLong() * bits * columns + 7) / 8
            if (wide <= 0 || wide > data.size) throw PdfBroken("a bad predictor row")
            val rowBytes = wide.toInt()
            val rows = data.size / (rowBytes + 1)
            val out = ByteArray(rows * rowBytes)
            var prior = ByteArray(rowBytes)
            for (r in 0 until rows) {
                val inAt = r * (rowBytes + 1)
                val filter = data[inAt].toInt() and 0xFF
                val row = ByteArray(rowBytes)
                for (i in 0 until rowBytes) {
                    val x = data[inAt + 1 + i].toInt() and 0xFF
                    val a = if (i >= bpp) row[i - bpp].toInt() and 0xFF else 0
                    val b = prior[i].toInt() and 0xFF
                    val c = if (i >= bpp) prior[i - bpp].toInt() and 0xFF else 0
                    val v = when (filter) {
                        0 -> x
                        1 -> x + a
                        2 -> x + b
                        3 -> x + (a + b) / 2
                        4 -> {
                            val p = a + b - c
                            val pa = Math.abs(p - a)
                            val pb = Math.abs(p - b)
                            val pc = Math.abs(p - c)
                            x + if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
                        }
                        else -> throw PdfBroken("a bad PNG filter")
                    }
                    row[i] = v.toByte()
                }
                System.arraycopy(row, 0, out, r * rowBytes, rowBytes)
                prior = row
            }
            return out
        }

        /** ASCIIHexDecode: two hex digits a byte, anything else passed over, to '>' or the end; a last digit alone gets a 0. */
        private fun asciiHex(data: ByteArray, most: Int): ByteArray {
            val out = ByteArrayOutputStream(minOf(most, data.size / 2 + 1))
            var high = -1
            for (b in data) {
                val c = b.toInt() and 0xFF
                if (c == '>'.code) break
                val v = PdfLexer.hexValue(c)
                if (v < 0) continue
                if (high < 0) high = v else {
                    if (out.size() >= most) throw PdfBroken("a stream decodes past the limit")
                    out.write((high shl 4) or v)
                    high = -1
                }
            }
            if (high >= 0) {
                if (out.size() >= most) throw PdfBroken("a stream decodes past the limit")
                out.write(high shl 4)
            }
            return out.toByteArray()
        }

        /** ASCII85Decode: five chars from '!' to 'u' for four bytes, 'z' for four zeros, to '~' or the end; spaces passed over. */
        private fun ascii85(data: ByteArray, most: Int): ByteArray {
            val out = ByteArrayOutputStream(minOf(most, data.size))
            val tuple = IntArray(5)
            var count = 0
            var i = 0
            while (i < data.size) {
                val c = data[i++].toInt() and 0xFF
                if (PdfLexer.isSpace(c)) continue
                if (c == '~'.code) break
                if (c == 'z'.code && count == 0) {
                    if (out.size() + 4 > most) throw PdfBroken("a stream decodes past the limit")
                    repeat(4) { out.write(0) }
                    continue
                }
                if (c !in 33..117) throw PdfBroken("bad ASCII85 byte")
                tuple[count++] = c - 33
                if (count == 5) {
                    if (out.size() + 4 > most) throw PdfBroken("a stream decodes past the limit")
                    var v = 0L
                    for (k in 0..4) v = v * 85L + tuple[k]
                    out.write(((v ushr 24) and 0xFF).toInt())
                    out.write(((v ushr 16) and 0xFF).toInt())
                    out.write(((v ushr 8) and 0xFF).toInt())
                    out.write((v and 0xFF).toInt())
                    count = 0
                }
            }
            if (count >= 2) {
                for (k in count..4) tuple[k] = 84
                var v = 0L
                for (k in 0..4) v = v * 85L + tuple[k]
                val emit = count - 1
                if (out.size() + emit > most) throw PdfBroken("a stream decodes past the limit")
                for (k in 0 until emit) out.write(((v ushr (24 - k * 8)) and 0xFF).toInt())
            }
            return out.toByteArray()
        }
    }
}
