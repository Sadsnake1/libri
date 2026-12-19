package libri.core

/*
 * Format detection from a file's first bytes, with its name as the tie-breaker. Conclusive magic bytes win; a ZIP
 * needs the name to tell CBZ and FBZ apart, unless its first entry is the EPUB `mimetype`.
 */

/** The book formats, as stored. */
object BookFormat {
    const val EPUB = "epub"
    const val PDF = "pdf"
    const val MOBI = "mobi"
    const val FB2 = "fb2"
    const val FBZ = "fbz"
    const val CBZ = "cbz"
    val VALUES = listOf(EPUB, PDF, MOBI, FB2, FBZ, CBZ)
}

/** The audio formats sniffFormat tells. */
object AudioFormat {
    const val M4B = "m4b"
    const val MP3 = "mp3"
    val VALUES = listOf(M4B, MP3)
}

/** How many leading bytes `sniffFormat` needs to see. */
const val SNIFF_BYTES = 1024

private val BOOK_FORMATS: Set<String> = BookFormat.VALUES.toSet()

/** Extensions offered in pickers and kept by folder scans. AZW3 and CB7 are not read; a CBR only when it is a ZIP. */
val BOOK_EXTENSIONS: List<String> = listOf("epub", "pdf", "mobi", "azw", "fb2", "fbz", "cbz", "cbr")
val AUDIO_EXTENSIONS: List<String> = listOf("m4b", "m4a", "mp3", "aac", "ogg", "oga", "opus", "flac", "wav")

private val BY_EXTENSION: Map<String, String> = mapOf(
    "epub" to BookFormat.EPUB,
    "pdf" to BookFormat.PDF,
    "mobi" to BookFormat.MOBI,
    "azw" to BookFormat.MOBI,
    "fb2" to BookFormat.FB2,
    "fbz" to BookFormat.FBZ,
    "cbz" to BookFormat.CBZ,
    "cbr" to BookFormat.CBZ,
    "m4b" to AudioFormat.M4B,
    "m4a" to AudioFormat.M4B,
    "mp3" to AudioFormat.MP3,
)

fun isBookFormat(format: String): Boolean = format in BOOK_FORMATS

/** The format implied by a file name alone, or null. Handles `.fb2.zip`. */
fun formatFromName(name: String): String? {
    val lower = name.trim().lowercase()
    if (lower.endsWith(".fb2.zip")) return BookFormat.FBZ
    val dot = lower.lastIndexOf('.')
    if (dot < 0 || dot == lower.length - 1) return null
    return BY_EXTENSION[lower.substring(dot + 1)]
}

/** The format of a file from its first bytes (at least `SNIFF_BYTES` when the file is that long) and its name. */
fun sniffFormat(head: ByteArray, name: String = ""): String? {
    val byName = formatFromName(name)

    // A comic by its name goes by its bytes alone: a ZIP is a CBZ (or an EPUB), a RAR is not read (null), anything
    // else is read as a CBZ and fails there as a broken one does.
    if (byName == BookFormat.CBZ) {
        if (isZip(head) || isEmptyZip(head)) return if (isEpubZip(head)) BookFormat.EPUB else BookFormat.CBZ
        return if (isRar(head)) null else BookFormat.CBZ
    }
    if (isPdf(head)) return BookFormat.PDF
    if (isZip(head)) {
        if (isEpubZip(head)) return BookFormat.EPUB
        if (byName == BookFormat.FBZ || byName == BookFormat.EPUB) return byName
        return null
    }
    if (isPalmMobi(head)) return BookFormat.MOBI
    if (isFictionBook(head)) return BookFormat.FB2
    if (isMp4(head)) return AudioFormat.M4B
    if (isMp3(head)) return AudioFormat.MP3

    // Nothing conclusive: trust the name only where a short or unusual header could hide the magic.
    if (head.size < 8) return byName
    return if (byName == AudioFormat.MP3) AudioFormat.MP3 else null
}

/** A RAR archive ("Rar!" then 0x1A 0x07): a real CBR, which Libri cannot open. */
fun isRar(head: ByteArray): Boolean =
    head.size >= 6 && at(head, 0) == 0x52 && at(head, 1) == 0x61 && at(head, 2) == 0x72 && at(head, 3) == 0x21 && at(head, 4) == 0x1a && at(head, 5) == 0x07

/** The byte at `i` as 0 to 255, or 0 past the end. */
private fun at(bytes: ByteArray, i: Int): Int = if (i in bytes.indices) bytes[i].toInt() and 0xFF else 0

/** Latin-1: one character a byte. */
private fun ascii(bytes: ByteArray, start: Int, length: Int): String {
    val text = StringBuilder()
    val end = minOf(bytes.size, start + length)
    for (i in start until end) text.append(at(bytes, i).toChar())
    return text.toString()
}

private fun startsWith(bytes: ByteArray, text: String, at: Int = 0): Boolean = ascii(bytes, at, text.length) == text

/** `%PDF-` anywhere in the first SNIFF_BYTES, as PDF readers accept it. */
private fun isPdf(head: ByteArray): Boolean = ascii(head, 0, SNIFF_BYTES).contains("%PDF-")

private fun isZip(head: ByteArray): Boolean = startsWith(head, "PK\u0003\u0004")

/** A ZIP with no entries: its end record alone. */
private fun isEmptyZip(head: ByteArray): Boolean = startsWith(head, "PK\u0005\u0006")

/** EPUB OCF: the first entry is `mimetype`, stored, holding `application/epub+zip`. */
private fun isEpubZip(head: ByteArray): Boolean {
    if (head.size < 30) return false
    val nameLength = at(head, 26) or (at(head, 27) shl 8)
    val extraLength = at(head, 28) or (at(head, 29) shl 8)
    if (ascii(head, 30, nameLength) != "mimetype") return false
    return startsWith(head, "application/epub+zip", 30 + nameLength + extraLength)
}

/** PalmDB header: type `BOOK`, creator `MOBI` at offset 60. */
private fun isPalmMobi(head: ByteArray): Boolean = startsWith(head, "BOOKMOBI", 60)

private fun isFictionBook(head: ByteArray): Boolean =
    String(head, 0, minOf(head.size, SNIFF_BYTES), Charsets.UTF_8).contains("<FictionBook")

/** ISO base media (`ftyp` box at offset 4): M4B, M4A and MP4 audio. */
private fun isMp4(head: ByteArray): Boolean {
    if (!startsWith(head, "ftyp", 4)) return false
    val brand = ascii(head, 8, 4)
    return brand == "M4B " || brand == "M4A " || brand == "mp42" || brand == "isom"
}

/** An ID3v2 tag, or an MPEG audio frame sync with layer III. */
private fun isMp3(head: ByteArray): Boolean {
    if (startsWith(head, "ID3")) return true
    val b0 = at(head, 0)
    val b1 = at(head, 1)
    return b0 == 0xff && (b1 and 0xe0) == 0xe0 && (b1 and 0x06) == 0x02
}
