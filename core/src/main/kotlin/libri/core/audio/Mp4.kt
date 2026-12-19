package libri.core.audio

/*
 * MP4 / M4B audiobook metadata: duration, chapters (QuickTime 'chap' text track, else Nero 'chpl'), iTunes 'ilst' tags
 * and where the cover sits. The media data is never loaded: top-level boxes are walked by their headers, 'moov' is read
 * whole (64 MiB at most), then only the chapter title samples, merged into a few small reads. Damaged boxes end a walk
 * early instead of throwing; only a file without a usable 'moov' throws `Mp4Error`.
 */

/** Reads bytes `start` until `end` of the file. It blocks, and may return fewer bytes at the end. */
typealias RangeReader = (start: Long, end: Long) -> ByteArray

data class AudioChapter(val title: String, val startMs: Long)

/** Where the cover image is in the file, so the caller can read just those bytes. */
data class CoverRef(
    val offset: Long,
    val size: Long,
    /** "image/jpeg", "image/png" or "application/octet-stream". */
    val mime: String,
)

data class Mp4Info(
    val durationMs: Long,
    /** Sorted by start time; the first chapter starts at 0. Empty when the file has none. */
    val chapters: List<AudioChapter>,
    val title: String?,
    val author: String?,
    val album: String?,
    val narrator: String?,
    val cover: CoverRef?,
)

const val MAX_MOOV_BYTES: Long = 64L * 1024 * 1024

class Mp4Error(message: String) : Exception(message)

private const val MAX_TOP_LEVEL_BOXES = 4096
private const val MAX_CHILD_BOXES = 65_536
private const val MAX_CHAPTERS = 10_000
/** A text sample is a 16-bit length and at most that many bytes of text. */
private const val MAX_TEXT_SAMPLE = 2L + 0xffff
/** The most of a chapter title kept, in bytes. */
private const val MAX_TITLE_BYTES = 1024
/** Title samples closer than this are read together. */
private const val MERGE_GAP = 4096L
private const val MAX_MERGED_READ = 1024L * 1024

/** A box inside the 'moov' buffer: offsets of its payload and its end. */
private class Mp4Box(val type: String, val body: Int, val end: Int)

private class Mp4BoxHeader(val type: String, val headerSize: Int, val size: Long)

private class Mp4MoovLocation(val start: Long, val headerSize: Int, val end: Long)

private class Mp4Track(
    val id: Long,
    val handler: String,
    val timescale: Long,
    /** In the track's timescale; null when unknown. */
    val duration: Long?,
    val chapterRefs: LongArray,
    val stbl: Mp4Box?,
)

private class Mp4Tags(
    val title: String?,
    val author: String?,
    val album: String?,
    val narrator: String?,
    val cover: CoverRef?,
)

private class Mp4TitleSample(val offset: Long, val size: Long, val time: Long)

private class Mp4Times(val timescale: Long, val duration: Long?)

private class Mp4SampleSizes(val count: Int, val at: (Int) -> Long)

fun readMp4Info(read: RangeReader, fileSize: Long): Mp4Info {
    val location = findMoov(read, fileSize)
    val size = location.end - location.start
    if (size > MAX_MOOV_BYTES) {
        throw Mp4Error("The MP4 metadata ('moov' box) is $size bytes, larger than the 64 MiB Libri reads.")
    }
    val buf = read(location.start, location.end)
    val end = minOf(size, buf.size.toLong()).toInt()
    val moov = Mp4Box("moov", minOf(location.headerSize, end), end)
    val kids = children(buf, moov)
    val tracks = kids.filter { it.type == "trak" }.map { readTrack(buf, it) }
    val udtaKids = children(buf, findBox(kids, "udta"))

    var chapters = readChapterTrack(read, fileSize, buf, tracks)
    if (chapters.isEmpty()) {
        val chpl = findBox(udtaKids, "chpl")
        if (chpl != null) chapters = readChpl(buf, chpl)
    }

    val meta = findBox(udtaKids, "meta") ?: findBox(kids, "meta")
    val tags = if (meta != null) readTags(buf, meta, location.start) else emptyTags()

    return Mp4Info(
        durationMs = movieDurationMs(buf, findBox(kids, "mvhd"), tracks),
        chapters = finishChapters(chapters),
        title = tags.title,
        author = tags.author,
        album = tags.album,
        narrator = tags.narrator,
        cover = tags.cover,
    )
}

/** The movie header's duration, or the longest track's where the header has none; 0 when neither says. */
private fun movieDurationMs(buf: ByteArray, mvhd: Mp4Box?, tracks: List<Mp4Track>): Long {
    val movie = if (mvhd != null) readTimes(buf, mvhd) else null
    val stated = if (movie != null) toMs(movie.duration, movie.timescale) else null
    return stated ?: maxOf(0L, tracks.maxOfOrNull { toMs(it.duration, it.timescale) ?: 0L } ?: 0L)
}

private fun findMoov(read: RangeReader, fileSize: Long): Mp4MoovLocation {
    var pos = 0L
    var n = 0
    while (n < MAX_TOP_LEVEL_BOXES && pos + 8 <= fileSize) {
        val head = read(pos, minOf(pos + 16, fileSize))
        val h = parseHeader(head, 0, fileSize - pos) ?: break
        if (h.type == "moov") return Mp4MoovLocation(pos, h.headerSize, pos + h.size)
        pos += h.size
        n++
    }
    throw Mp4Error("Not a readable MP4 file: no moov box was found.")
}

/** The header of the box at `at`, with `avail` bytes left in its parent; a box claiming more is cut to fit. */
private fun parseHeader(buf: ByteArray, at: Int, avail: Long): Mp4BoxHeader? {
    if (avail < 8 || at + 8 > buf.size) return null
    val size32 = u32(buf, at)
    val type = fourcc(buf, at + 4)
    var size = size32
    var headerSize = 8
    if (size32 == 1L) {
        if (avail < 16 || at + 16 > buf.size) return null
        size = u64(buf, at + 8)
        headerSize = 16
    } else if (size32 == 0L) {
        size = avail
    }
    if (size < headerSize) return null
    return Mp4BoxHeader(type, headerSize, minOf(size, avail))
}

/** The boxes laid end to end from `from` to `to`, stopping at the first damaged one. */
private fun boxesIn(buf: ByteArray, from: Int, to: Int): List<Mp4Box> {
    val out = ArrayList<Mp4Box>()
    val limit = minOf(to, buf.size)
    var pos = from
    while (pos + 8 <= limit && out.size < MAX_CHILD_BOXES) {
        val h = parseHeader(buf, pos, (limit - pos).toLong()) ?: break
        // The size is cut to what is left before `limit`, so it fits an Int.
        val size = h.size.toInt()
        out.add(Mp4Box(h.type, pos + h.headerSize, pos + size))
        pos += size
    }
    return out
}

private fun children(buf: ByteArray, box: Mp4Box?): List<Mp4Box> = if (box != null) boxesIn(buf, box.body, box.end) else emptyList()

private fun findBox(boxes: List<Mp4Box>, type: String): Mp4Box? = boxes.find { it.type == type }

/** Timescale and duration from an mvhd or mdhd box (one layout); the duration is null when all its bits are set. */
private fun readTimes(buf: ByteArray, box: Mp4Box): Mp4Times? {
    val version = byteAt(buf, box.body)
    if (version == 1) {
        val at = box.body + 4 + 16
        if (at + 12 > box.end) return null
        val allOnes = u32(buf, at + 4) == 0xffffffffL && u32(buf, at + 8) == 0xffffffffL
        return Mp4Times(u32(buf, at), if (allOnes) null else u64(buf, at + 4))
    }
    val at = box.body + 4 + 8
    if (at + 8 > box.end) return null
    val duration = u32(buf, at + 4)
    return Mp4Times(u32(buf, at), if (duration == 0xffffffffL) null else duration)
}

private fun toMs(value: Long?, timescale: Long): Long? {
    if (value == null || timescale == 0L) return null
    return Math.round(value.toDouble() * 1000 / timescale.toDouble())
}

private fun readTrack(buf: ByteArray, trak: Mp4Box): Mp4Track {
    val kids = children(buf, trak)
    val tkhd = findBox(kids, "tkhd")
    var id = 0L
    if (tkhd != null) {
        val at = tkhd.body + (if (byteAt(buf, tkhd.body) == 1) 20 else 12)
        if (at + 4 <= tkhd.end) id = u32(buf, at)
    }

    // Counted first, so a huge tref box costs a flat array rather than a boxed list.
    val chapBoxes = children(buf, findBox(kids, "tref")).filter { it.type == "chap" }
    val chapterRefs = LongArray(chapBoxes.sumOf { maxOf(0, (it.end - it.body) / 4) })
    var n = 0
    for (ref in chapBoxes) {
        var at = ref.body
        while (at + 4 <= ref.end) {
            chapterRefs[n++] = u32(buf, at)
            at += 4
        }
    }

    val mdiaKids = children(buf, findBox(kids, "mdia"))
    val mdhd = findBox(mdiaKids, "mdhd")
    val times = if (mdhd != null) readTimes(buf, mdhd) else null
    val hdlr = findBox(mdiaKids, "hdlr")
    // hdlr: version and flags, pre_defined (QuickTime: the component type), handler type.
    val handler = if (hdlr != null && hdlr.body + 12 <= hdlr.end) fourcc(buf, hdlr.body + 8) else ""
    val stbl = findBox(children(buf, findBox(mdiaKids, "minf")), "stbl")

    return Mp4Track(
        id = id,
        handler = handler,
        timescale = times?.timescale ?: 0L,
        duration = times?.duration,
        chapterRefs = chapterRefs,
        stbl = stbl,
    )
}

/** The chapters of the first QuickTime chapter text track that has any. */
private fun readChapterTrack(read: RangeReader, fileSize: Long, buf: ByteArray, tracks: List<Mp4Track>): List<AudioChapter> {
    val tried = HashSet<Long>()
    // Indexed once, so a crafted file's references do not each scan every track.
    val textTracks = HashMap<Long, Mp4Track>()
    for (t in tracks) if ((t.handler == "text" || t.handler == "sbtl") && t.id !in textTracks) textTracks[t.id] = t
    for (t in tracks) {
        for (ref in t.chapterRefs) {
            // A 'chap' reference can also name a video track of chapter pictures.
            val track = textTracks[ref]
            if (track?.stbl == null || track.timescale == 0L) continue
            if (!tried.add(ref)) continue
            val samples = titleSamples(buf, track.stbl)
            val chapters = readTitles(read, fileSize, samples, track.timescale)
            if (chapters.isNotEmpty()) return chapters
        }
    }
    return emptyList()
}

/** Each sample's file offset, size and start time, from stsz, stsc, stco/co64 and stts. */
private fun titleSamples(buf: ByteArray, stbl: Mp4Box): List<Mp4TitleSample> {
    val kids = children(buf, stbl)
    val sizeBox = findBox(kids, "stsz") ?: findBox(kids, "stz2")
    val sizes = if (sizeBox != null) sampleSizes(buf, sizeBox) else null
    val co64 = findBox(kids, "co64")
    val stco = findBox(kids, "stco")
    val offsets = when {
        co64 != null -> chunkOffsets(buf, co64, 8)
        stco != null -> chunkOffsets(buf, stco, 4)
        else -> LongArray(0)
    }
    val stsc = findBox(kids, "stsc")
    val stts = findBox(kids, "stts")
    if (sizes == null || stsc == null || stts == null || offsets.isEmpty()) return emptyList()

    // stsc: runs of chunks with the same number of samples per chunk.
    val runCount = atMost(u32Field(buf, stsc), entriesThatFit(stsc, 12))
    val runFirst = LongArray(runCount)
    val runPerChunk = LongArray(runCount)
    for (i in 0 until runCount) {
        val at = stsc.body + 8 + 12 * i
        runFirst[i] = u32(buf, at)
        runPerChunk[i] = u32(buf, at + 4)
    }

    val offsetsOf = ArrayList<Long>()
    val sizesOf = ArrayList<Long>()
    var r = 0
    while (r < runCount && offsetsOf.size < sizes.count) {
        val perChunk = runPerChunk[r]
        if (perChunk == 0L) {
            r++
            continue
        }
        val first = maxOf(1L, runFirst[r])
        val last = minOf((if (r + 1 < runCount) runFirst[r + 1] else offsets.size + 1L) - 1, offsets.size.toLong())
        var chunk = first
        while (chunk <= last && offsetsOf.size < sizes.count) {
            var offset = offsets[(chunk - 1).toInt()]
            var s = 0L
            while (s < perChunk && offsetsOf.size < sizes.count) {
                val size = sizes.at(offsetsOf.size)
                offsetsOf.add(offset)
                sizesOf.add(size)
                offset += size
                s++
            }
            chunk++
        }
        r++
    }

    // stts: runs of samples with the same duration give each sample's start time.
    val timed = ArrayList<Mp4TitleSample>()
    val entryCount = u32Field(buf, stts)
    var time = 0L
    var i = 0
    var at = stts.body + 8
    while (i < entryCount && at + 8 <= stts.end) {
        val count = u32(buf, at)
        val delta = u32(buf, at + 4)
        var k = 0L
        while (k < count && timed.size < offsetsOf.size) {
            timed.add(Mp4TitleSample(offsetsOf[timed.size], sizesOf[timed.size], time))
            time += delta
            k++
        }
        if (timed.size >= offsetsOf.size) break
        i++
        at += 8
    }
    return timed
}

/** The u32 after a full box's version and flags (an entry count, usually). */
private fun u32Field(buf: ByteArray, box: Mp4Box): Long = if (box.body + 8 <= box.end) u32(buf, box.body + 4) else 0L

/** How many entries of `width` bytes fit between a full box's entry count and its end. */
private fun entriesThatFit(box: Mp4Box, width: Int): Int = maxOf(0, (box.end - (box.body + 8)) / width)

private fun atMost(count: Long, fit: Int): Int = if (count < fit) count.toInt() else fit

private fun sampleSizes(buf: ByteArray, box: Mp4Box): Mp4SampleSizes? {
    val p = box.body + 4
    if (p + 8 > box.end) return null
    if (box.type == "stz2") {
        val fieldSize = byteAt(buf, p + 3)
        val declared = u32(buf, p + 4)
        val table = p + 8
        val room = (box.end - table).toLong()
        if (fieldSize == 4) {
            return Mp4SampleSizes(minOf(declared, room * 2, MAX_CHAPTERS.toLong()).toInt()) { i ->
                ((byteAt(buf, table + (i shr 1)) shr (if (i % 2 == 0) 4 else 0)) and 0x0f).toLong()
            }
        }
        if (fieldSize == 8) {
            return Mp4SampleSizes(minOf(declared, room, MAX_CHAPTERS.toLong()).toInt()) { i -> byteAt(buf, table + i).toLong() }
        }
        if (fieldSize == 16) {
            return Mp4SampleSizes(minOf(declared, room / 2, MAX_CHAPTERS.toLong()).toInt()) { i -> u16(buf, table + 2 * i).toLong() }
        }
        return null
    }
    val constant = u32(buf, p)
    val declared = u32(buf, p + 4)
    if (constant != 0L) return Mp4SampleSizes(minOf(declared, MAX_CHAPTERS.toLong()).toInt()) { constant }
    val table = p + 8
    return Mp4SampleSizes(minOf(declared, ((box.end - table) / 4).toLong(), MAX_CHAPTERS.toLong()).toInt()) { i ->
        u32(buf, table + 4 * i)
    }
}

private fun chunkOffsets(buf: ByteArray, box: Mp4Box, width: Int): LongArray {
    val count = atMost(u32Field(buf, box), entriesThatFit(box, width))
    return LongArray(count) { i ->
        val at = box.body + 8 + width * i
        if (width == 8) u64(buf, at) else u32(buf, at)
    }
}

private fun readTitles(read: RangeReader, fileSize: Long, samples: List<Mp4TitleSample>, timescale: Long): List<AudioChapter> {
    val wanted = samples
        .filter { it.size >= 2 && it.offset + 2 <= fileSize }
        .map { Mp4TitleSample(it.offset, minOf(it.size, MAX_TEXT_SAMPLE, fileSize - it.offset), it.time) }
    val data = readRanges(read, wanted)
    val chapters = ArrayList<AudioChapter>()
    wanted.forEachIndexed { i, s ->
        val bytes = data[i]
        val startMs = toMs(s.time, timescale)
        if (bytes.size < 2 || startMs == null) return@forEachIndexed
        chapters.add(AudioChapter(decodeTitleSample(bytes), startMs))
    }
    return chapters
}

private class Mp4RangeGroup(val start: Long, var end: Long, val members: MutableList<Int>)

/** Reads several small ranges, neighbors merged into one read: each range's bytes, shorter if the reader gave less. */
private fun readRanges(read: RangeReader, ranges: List<Mp4TitleSample>): List<ByteArray> {
    val order = ranges.indices.sortedBy { ranges[it].offset }
    val groups = ArrayList<Mp4RangeGroup>()
    for (i in order) {
        val r = ranges[i]
        val last = groups.lastOrNull()
        val end = r.offset + r.size
        if (last != null && r.offset - last.end <= MERGE_GAP && maxOf(last.end, end) - last.start <= MAX_MERGED_READ) {
            last.end = maxOf(last.end, end)
            last.members.add(i)
        } else {
            groups.add(Mp4RangeGroup(r.offset, end, mutableListOf(i)))
        }
    }
    val out = MutableList(ranges.size) { ByteArray(0) }
    for (g in groups) {
        val bytes = read(g.start, g.end)
        for (i in g.members) {
            val r = ranges[i]
            // Each kept to its length and at most MAX_TITLE_BYTES of text: a sample may claim 64 KB, and up to
            // MAX_CHAPTERS are held at once. What follows the text ('encd', 'styl', padding) is dropped.
            val from = (r.offset - g.start).toInt()
            val text = if (from + 2 <= bytes.size) minOf(u16(bytes, from), MAX_TITLE_BYTES) else 0
            out[i] = sub(bytes, from, from + minOf(r.size.toInt(), 2 + text))
        }
    }
    return out
}

/** A QuickTime text sample: a 16-bit length, then the text (UTF-16 after a byte order mark, else UTF-8). */
private fun decodeTitleSample(sample: ByteArray): String {
    val length = u16(sample, 0)
    val text = sub(sample, 2, 2 + length)
    val mark = u16(text, 0)
    return cleanText(if (mark == 0xfeff || mark == 0xfffe) decodeUtf16Bom(text) else decodeUtf8(text))
}

/** Where a chpl layout keeps its count (from the box body), the count's width and where the entries start. */
private class Mp4ChplLayout(val countAt: Int, val width: Int, val entriesAt: Int)

private val CHPL_V0 = listOf(
    Mp4ChplLayout(4, 1, 5),
    Mp4ChplLayout(4, 4, 8),
)
private val CHPL_V1 = listOf(
    Mp4ChplLayout(5, 4, 9), // one reserved byte, u32 count (reads a u8 count after 4 zero bytes too)
    Mp4ChplLayout(8, 1, 9), // four reserved bytes, u8 count
)

/**
 * The Nero 'chpl' box: version and flags, a count, then per chapter a 64-bit start in 100 ns units, an 8-bit title
 * length and a UTF-8 title. Writers disagree on the count's width and reserved bytes, so every known layout is tried
 * against the box size.
 */
private fun readChpl(buf: ByteArray, box: Mp4Box): List<AudioChapter> {
    val version = byteAt(buf, box.body)
    val layouts = if (version == 0) CHPL_V0 + CHPL_V1 else CHPL_V1 + CHPL_V0

    var best: List<AudioChapter> = emptyList()
    var bestRank = -1
    for (layout in layouts) {
        if (box.body + layout.entriesAt > box.end) continue
        val count = if (layout.width == 1) byteAt(buf, box.body + layout.countAt).toLong() else u32(buf, box.body + layout.countAt)
        val parsed = parseChplEntries(buf, box.body + layout.entriesAt, box.end, count)
        if (parsed.exact) return parsed.chapters
        // Else the layout that read the most entries; reading all it declared breaks ties.
        val rank = parsed.chapters.size * 2 + (if (parsed.complete) 1 else 0)
        if (rank > bestRank) {
            best = parsed.chapters
            bestRank = rank
        }
    }
    return best
}

private class Mp4ChplEntries(val chapters: List<AudioChapter>, val complete: Boolean, val exact: Boolean)

private fun parseChplEntries(buf: ByteArray, from: Int, end: Int, count: Long): Mp4ChplEntries {
    val chapters = ArrayList<AudioChapter>()
    var at = from
    while (chapters.size < count && chapters.size < MAX_CHAPTERS) {
        if (at + 9 > end) break
        val length = byteAt(buf, at + 8)
        if (at + 9 + length > end) break
        chapters.add(
            AudioChapter(
                title = cleanText(decodeUtf8(sub(buf, at + 9, at + 9 + length))),
                startMs = Math.round(u64(buf, at).toDouble() / 10_000),
            ),
        )
        at += 9 + length
    }
    val complete = chapters.size.toLong() == count
    return Mp4ChplEntries(chapters, complete, complete && at == end)
}

private fun finishChapters(found: List<AudioChapter>): List<AudioChapter> {
    val sorted = found.sortedBy { it.startMs }
    return sorted.mapIndexed { i, c ->
        AudioChapter(
            title = if (c.title == "") "Chapter ${i + 1}" else c.title,
            startMs = if (i == 0) 0L else c.startMs,
        )
    }
}

private const val TITLE = "©nam"
private const val ARTIST = "©ART"
private const val ALBUM_ARTIST = "aART"
private const val ALBUM = "©alb"
private const val NARRATOR = "©nrt"
private const val COMPOSER = "©wrt"

private fun emptyTags(): Mp4Tags = Mp4Tags(null, null, null, null, null)

/** Tags from meta/ilst; `fileOffset` is where the moov buffer starts in the file. */
private fun readTags(buf: ByteArray, meta: Mp4Box, fileOffset: Long): Mp4Tags {
    var cover: CoverRef? = null
    val ilst = findBox(boxesIn(buf, metaChildrenStart(buf, meta), meta.end), "ilst")
    val texts = HashMap<String, String>()
    for (item in children(buf, ilst)) {
        val data = children(buf, item).filter { it.type == "data" && it.body + 8 <= it.end }
        if (item.type == "covr") {
            if (cover == null) cover = coverOf(buf, data, fileOffset)
            continue
        }
        if (texts.containsKey(item.type)) continue
        for (d in data) {
            val value = dataText(buf, d)
            if (value != null) {
                texts[item.type] = value
                break
            }
        }
    }
    return Mp4Tags(
        title = texts[TITLE],
        author = texts[ARTIST] ?: texts[ALBUM_ARTIST],
        album = texts[ALBUM],
        narrator = texts[NARRATOR] ?: texts[COMPOSER],
        cover = cover,
    )
}

/**
 * 'meta' is a full box in ISO files (version and flags before its children) but a plain box in QuickTime ones, whose
 * second word is then its first child's type.
 */
private fun metaChildrenStart(buf: ByteArray, meta: Mp4Box): Int {
    if (meta.body + 8 <= meta.end) {
        val type = fourcc(buf, meta.body + 4)
        if (type == "hdlr" || type == "ilst" || type == "keys" || type == "free") return meta.body
    }
    return meta.body + 4
}

/** A 'data' box holds a type (1 UTF-8, 2 UTF-16, 13 JPEG, 14 PNG), a locale, then the value. */
private fun dataType(buf: ByteArray, data: Mp4Box): Int = (u32(buf, data.body) and 0xffffff).toInt()

private fun dataText(buf: ByteArray, data: Mp4Box): String? {
    val type = dataType(buf, data)
    val value = sub(buf, data.body + 8, data.end)
    val text = when (type) {
        1 -> decodeUtf8(value)
        2 -> decodeUtf16(value, false)
        else -> return null
    }
    val clean = cleanText(text)
    return if (clean == "") null else clean
}

private fun coverOf(buf: ByteArray, data: List<Mp4Box>, fileOffset: Long): CoverRef? {
    for (d in data) {
        val start = d.body + 8
        if (start >= d.end) continue
        val type = dataType(buf, d)
        val mime = sniffImage(buf, start)
            ?: if (type == 13) "image/jpeg" else if (type == 14) "image/png" else "application/octet-stream"
        return CoverRef(fileOffset + start, (d.end - start).toLong(), mime)
    }
    return null
}

private fun sniffImage(buf: ByteArray, at: Int): String? {
    if (byteAt(buf, at) == 0xff && byteAt(buf, at + 1) == 0xd8 && byteAt(buf, at + 2) == 0xff) return "image/jpeg"
    if (fourcc(buf, at) == "\u0089PNG") return "image/png"
    return null
}

private fun u16(buf: ByteArray, at: Int): Int = (byteAt(buf, at) shl 8) or byteAt(buf, at + 1)

private const val U64_CAP = 1L shl 53

/** A 64-bit value, exact below 2^53; larger ones read as 2^53, so adding sample sizes to one cannot overflow. */
private fun u64(buf: ByteArray, at: Int): Long {
    val high = u32(buf, at)
    if (high >= (U64_CAP ushr 32)) return U64_CAP
    return (high shl 32) or u32(buf, at + 4)
}

/** A box type: four bytes read as Latin-1, so 0xA9 becomes '©'. */
private fun fourcc(buf: ByteArray, at: Int): String =
    String(charArrayOf(byteAt(buf, at).toChar(), byteAt(buf, at + 1).toChar(), byteAt(buf, at + 2).toChar(), byteAt(buf, at + 3).toChar()))
