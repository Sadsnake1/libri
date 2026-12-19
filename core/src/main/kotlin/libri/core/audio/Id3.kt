package libri.core.audio

import libri.core.util.jsTrim

/*
 * ID3v2.2-2.4 tags at the start of MP3 files: title, artist, album, track and cover. Read 10 bytes, ask `id3TagSize`,
 * read that many from the file's start and pass them to `readId3`. A damaged tag gives the frames before the damage.
 */

data class Id3Info(
    val title: String?,
    val artist: String?,
    val album: String?,
    /** The track number ("3/12" gives 3). */
    val track: Int?,
    /** The first front cover, or else the first picture of any kind. */
    val picture: Id3Picture?,
    /** Bytes the tag takes at the start of the file, header and footer included. */
    val tagSize: Int,
)

/** A picture from the tag, holding its own copy of the image bytes. */
class Id3Picture(val mime: String, val data: ByteArray) {
    override fun equals(other: Any?): Boolean = other is Id3Picture && other.mime == mime && other.data.contentEquals(data)
    override fun hashCode(): Int = 31 * mime.hashCode() + data.contentHashCode()
    override fun toString(): String = "Id3Picture(mime=$mime, ${data.size} bytes)"
}

const val ID3_HEADER_BYTES: Int = 10

private class Id3Frame(val id: String, val data: ByteArray)

private class Id3RawPicture(val type: Int, val mime: String, val data: ByteArray)

private const val FRONT_COVER = 3

private val TEXT_FIELDS: Map<String, String> = mapOf(
    "TIT2" to "title",
    "TT2" to "title",
    "TPE1" to "artist",
    "TP1" to "artist",
    "TALB" to "album",
    "TAL" to "album",
    "TRCK" to "track",
    "TRK" to "track",
)

/** The whole ID3v2 tag's size (header, body, v2.4 footer) from a file's first 10 bytes; 0 with none. */
fun id3TagSize(first10: ByteArray): Int {
    if (first10.size < ID3_HEADER_BYTES) return 0
    if (byteAt(first10, 0) != 0x49 || byteAt(first10, 1) != 0x44 || byteAt(first10, 2) != 0x33) return 0 // "ID3"
    val major = byteAt(first10, 3)
    if (major < 2 || major > 4 || byteAt(first10, 4) == 0xff) return 0
    val body = syncsafe(first10, 6)
    if (body < 0) return 0
    return ID3_HEADER_BYTES + body + footerLength(major, byteAt(first10, 5))
}

private fun footerLength(major: Int, tagFlags: Int): Int = if (major == 4 && (tagFlags and 0x10) != 0) 10 else 0

/** Reads the ID3v2 tag from the first bytes of a file; null without one. */
fun readId3(head: ByteArray): Id3Info? {
    val tagSize = id3TagSize(head)
    if (tagSize == 0) return null

    val major = byteAt(head, 3)
    val flags = byteAt(head, 5)
    // v2.2 defined a compression flag but no compression scheme: skip such tags.
    if (major == 2 && (flags and 0x40) != 0) return Id3Info(null, null, null, null, null, tagSize)

    val tagUnsync = (flags and 0x80) != 0
    var body = sub(head, ID3_HEADER_BYTES, minOf(tagSize - footerLength(major, flags), head.size))
    // Before v2.4 the whole tag is unsynchronized; v2.4 does it frame by frame.
    if (tagUnsync && major < 4) body = removeUnsync(body)
    val start = if (major >= 3 && (flags and 0x40) != 0) extendedHeaderLength(body, major) else 0

    var title: String? = null
    var artist: String? = null
    var album: String? = null
    var track: Int? = null
    val pictures = ArrayList<Id3RawPicture>()
    for (frame in readFrames(body, start, major, tagUnsync)) {
        val field = TEXT_FIELDS[frame.id]
        if (field != null) {
            val text = readTextFrame(frame.data) ?: continue
            when (field) {
                "track" -> if (track == null) track = parseTrack(text)
                "title" -> if (title == null) title = text
                "artist" -> if (artist == null) artist = text
                "album" -> if (album == null) album = text
            }
        } else if (frame.id == "APIC" || frame.id == "PIC") {
            val picture = if (frame.id == "APIC") readApic(frame.data) else readPic(frame.data)
            if (picture != null) pictures.add(picture)
        }
    }
    val chosen = pictures.find { it.type == FRONT_COVER } ?: pictures.firstOrNull()
    val picture = chosen?.let { Id3Picture(it.mime, it.data.copyOf()) }
    return Id3Info(title, artist, album, track, picture, tagSize)
}

/** Where the frames start after an extended header (the body's length if it is damaged). */
private fun extendedHeaderLength(body: ByteArray, major: Int): Int {
    if (body.size < 4) return body.size
    // v2.3: a plain size that excludes its own 4 bytes. v2.4: a syncsafe size that includes them.
    val length = if (major == 3) 4 + u32(body, 0) else syncsafe(body, 0).toLong()
    return if (length < 4 || length > body.size) body.size else length.toInt()
}

private fun readFrames(body: ByteArray, start: Int, major: Int, tagUnsync: Boolean): List<Id3Frame> {
    val frames = ArrayList<Id3Frame>()
    val idLength = if (major == 2) 3 else 4
    val headerLength = if (major == 2) 6 else 10
    var pos = start
    while (pos + headerLength <= body.size) {
        val id = frameId(body, pos, idLength) ?: break // padding, or the tag is damaged from here on
        val size = when (major) {
            2 -> u24(body, pos + 3).toLong()
            3 -> u32(body, pos + 4)
            else -> v24FrameSize(body, pos)
        }
        val dataStart = pos + headerLength
        if (dataStart + size > body.size) break
        val dataEnd = dataStart + size.toInt()
        val raw = sub(body, dataStart, dataEnd)
        val data = when (major) {
            2 -> raw
            3 -> v23FrameData(raw, byteAt(body, pos + 9))
            else -> v24FrameData(raw, byteAt(body, pos + 9), tagUnsync)
        }
        if (data != null) frames.add(Id3Frame(id, data))
        pos = dataEnd
    }
    return frames
}

/** A frame id of capital letters and digits; null for padding or garbage. */
private fun frameId(body: ByteArray, at: Int, length: Int): String? {
    val id = StringBuilder(length)
    for (i in 0 until length) {
        val c = byteAt(body, at + i)
        if (!((c >= 0x41 && c <= 0x5a) || (c >= 0x30 && c <= 0x39))) return null
        id.append(c.toChar())
    }
    return id.toString()
}

/**
 * v2.4 frame sizes are syncsafe, but some writers (older iTunes) stored plain ones: when the readings differ, take the
 * one that lands on a frame, on padding or on the tag's end.
 */
private fun v24FrameSize(body: ByteArray, pos: Int): Long {
    val plain = u32(body, pos + 4)
    val safe = syncsafe(body, pos + 4).toLong()
    if (safe < 0) return plain
    if (safe == plain) return safe
    fun lands(next: Long): Boolean {
        if (next > body.size) return false
        val at = next.toInt()
        return frameId(body, at, 4) != null || (at until body.size).all { body[it].toInt() == 0 }
    }
    if (lands(pos + 10 + safe)) return safe
    if (lands(pos + 10 + plain)) return plain
    return safe
}

/** v2.3 format flags: compressed and encrypted frames are skipped; a group id byte is dropped. */
private fun v23FrameData(raw: ByteArray, formatFlags: Int): ByteArray? {
    if ((formatFlags and 0xc0) != 0) return null
    return if ((formatFlags and 0x20) != 0) sub(raw, 1) else raw
}

/**
 * v2.4 format flags: unsynchronization covers all after the frame header, then the group id byte and the 4-byte data
 * length indicator. Compressed and encrypted frames are skipped.
 */
private fun v24FrameData(raw: ByteArray, formatFlags: Int, tagUnsync: Boolean): ByteArray? {
    if ((formatFlags and 0x0c) != 0) return null
    var data = if (tagUnsync || (formatFlags and 0x02) != 0) removeUnsync(raw) else raw
    if ((formatFlags and 0x40) != 0) data = sub(data, 1)
    if ((formatFlags and 0x01) != 0) data = sub(data, 4)
    return data
}

/** Undoes unsynchronization: every 0xFF 0x00 pair becomes 0xFF. */
private fun removeUnsync(bytes: ByteArray): ByteArray {
    var pairs = 0
    for (i in 0 until bytes.size - 1) if (bytes[i] == FF && bytes[i + 1] == ZERO) pairs++
    if (pairs == 0) return bytes
    val out = ByteArray(bytes.size - pairs)
    var j = 0
    var i = 0
    while (i < bytes.size) {
        val b = bytes[i]
        out[j++] = b
        if (b == FF && i + 1 < bytes.size && bytes[i + 1] == ZERO) i++
        i++
    }
    return out
}

private const val FF: Byte = -1
private const val ZERO: Byte = 0

/** An encoded string: 0 ISO-8859-1, 1 UTF-16 with BOM, 2 UTF-16BE, 3 UTF-8. */
private fun decodeEncoded(encoding: Int, bytes: ByteArray): String? = when (encoding) {
    0 -> decodeLatin1(bytes)
    1 -> decodeUtf16Bom(bytes)
    2 -> decodeUtf16(bytes, false)
    3 -> decodeUtf8(bytes)
    else -> null
}

/** A text frame's first value (v2.4 separates several with NULs), or null if empty. */
private fun readTextFrame(data: ByteArray): String? {
    if (data.size < 2) return null
    val text = decodeEncoded(byteAt(data, 0), sub(data, 1)) ?: return null
    val clean = cleanText(text)
    return if (clean == "") null else clean
}

// [0-9], not \d: some phones' \d takes other scripts' digits too.
private val LEADING_DIGITS = Regex("^[0-9]+")

private fun parseTrack(text: String): Int? = LEADING_DIGITS.find(text)?.value?.toIntOrNull()

/** APIC: encoding, MIME type (Latin-1, NUL-ended), picture type, description, image data. */
private fun readApic(data: ByteArray): Id3RawPicture? {
    val encoding = byteAt(data, 0)
    val mimeEnd = indexOfZero(data, 1)
    if (mimeEnd < 0) return null
    val mime = jsTrim(decodeLatin1(sub(data, 1, mimeEnd)))
    if (mime == "-->") return null // a link to an image, not an image
    return pictureAfterDescription(data, mimeEnd + 1, encoding, mime)
}

/** PIC (v2.2): encoding, a 3-letter image format, picture type, description, image data. */
private fun readPic(data: ByteArray): Id3RawPicture? {
    if (data.size < 6) return null
    val format = jsTrim(decodeLatin1(sub(data, 1, 4)))
    if (format == "-->") return null
    return pictureAfterDescription(data, 4, byteAt(data, 0), format)
}

/** The picture type byte at `at`, then a description ended by the encoding's NUL, then the image. */
private fun pictureAfterDescription(data: ByteArray, at: Int, encoding: Int, declaredMime: String): Id3RawPicture? {
    if (at >= data.size) return null
    val type = byteAt(data, at)
    val wide = encoding == 1 || encoding == 2
    val descriptionEnd = findTerminator(data, at + 1, wide)
    if (descriptionEnd < 0) return null
    val image = sub(data, descriptionEnd + (if (wide) 2 else 1))
    if (image.isEmpty()) return null
    return Id3RawPicture(type, pictureMime(declaredMime, image), image)
}

private fun findTerminator(data: ByteArray, from: Int, wide: Boolean): Int {
    if (!wide) return indexOfZero(data, from)
    var i = from
    while (i + 1 < data.size) {
        if (data[i] == ZERO && data[i + 1] == ZERO) return i
        i += 2
    }
    return -1
}

private val MIME_TYPE = Regex("[a-z]+/[-+.A-Za-z0-9_]+")

/** The image's own magic bytes win over the declared type, which is often sloppy. */
private fun pictureMime(declared: String, image: ByteArray): String {
    if (byteAt(image, 0) == 0xff && byteAt(image, 1) == 0xd8 && byteAt(image, 2) == 0xff) return "image/jpeg"
    if (byteAt(image, 0) == 0x89 && byteAt(image, 1) == 0x50 && byteAt(image, 2) == 0x4e && byteAt(image, 3) == 0x47) {
        return "image/png"
    }
    if (byteAt(image, 0) == 0x47 && byteAt(image, 1) == 0x49 && byteAt(image, 2) == 0x46 && byteAt(image, 3) == 0x38) {
        return "image/gif"
    }
    val lower = declared.lowercase()
    if (lower == "jpg" || lower == "jpeg" || lower == "image/jpg") return "image/jpeg"
    if (lower == "png") return "image/png"
    if (MIME_TYPE.matches(lower)) return lower
    return "application/octet-stream"
}

private fun indexOfZero(bytes: ByteArray, from: Int): Int {
    for (i in maxOf(from, 0) until bytes.size) if (bytes[i] == ZERO) return i
    return -1
}

/** A 28-bit syncsafe integer (7 bits per byte); -1 when a byte has its top bit set. */
private fun syncsafe(bytes: ByteArray, at: Int): Int {
    var value = 0
    for (i in 0 until 4) {
        val b = byteAt(bytes, at + i)
        if (b >= 0x80) return -1
        value = (value shl 7) or b
    }
    return value
}

private fun u24(bytes: ByteArray, at: Int): Int = (byteAt(bytes, at) shl 16) or (byteAt(bytes, at + 1) shl 8) or byteAt(bytes, at + 2)
