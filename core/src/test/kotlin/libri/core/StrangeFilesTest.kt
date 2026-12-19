package libri.core

import libri.core.audio.Mp4Error
import libri.core.audio.RangeReader
import libri.core.audio.readId3
import libri.core.audio.readMp4Info
import libri.core.library.exportLibrary
import libri.core.library.importLibrary
import libri.core.platform.MemoryStorage
import libri.core.platform.Storage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Random

/**
 * Strangers' files beside the books, made in code, a few hundred each: an audiobook's MP4 boxes and ID3 tag, and a
 * library file brought in. Broken on purpose (sizes that lie, a box inside itself thousands deep, a newer version, a file
 * that is not one, a cut file) and at random (bytes changed). Each is read as far as it goes: an MP4 may refuse itself
 * (Mp4Error), a tag may be none; a library file that is not one throws and changes nothing. Anything else is a fault,
 * listed by its case. The random cuts and random bytes the older tests try are not tried again here.
 */
class StrangeFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    /** `count` variants of `seed`, each with up to 16 bytes changed. */
    private fun mutated(seed: ByteArray, count: Int, rng: Random): List<ByteArray> = List(count) {
        val b = seed.copyOf()
        repeat(1 + rng.nextInt(16)) { b[rng.nextInt(b.size)] = rng.nextInt(256).toByte() }
        b
    }

    private fun reader(file: ByteArray): RangeReader = { start, end ->
        if (start < 0 || end < start || end > file.size) throw IllegalArgumentException("bad range $start..$end of ${file.size}")
        file.copyOfRange(start.toInt(), end.toInt())
    }

    /** Null when read or refused as the file's fault (Mp4Error); else what went wrong in the reader. */
    private fun mp4(file: ByteArray): String? = try {
        readMp4Info(reader(file), file.size.toLong())
        null
    } catch (e: Mp4Error) {
        null
    } catch (e: Throwable) {
        e.toString()
    }

    @Test fun anAudiobooksBoxesLyingAndAtRandomCostNoMoreThanTheFile() = with(Mp4Writer) {
        val faults = ArrayList<String>()
        fun check(case: String, file: ByteArray) {
            val t0 = System.nanoTime()
            mp4(file)?.let { faults += "$case: $it" }
            if ((System.nanoTime() - t0) / 1e9 > 2.0) faults += "$case: slow"
        }
        val rich = buildM4b(
            chapterTrack = Mp4Writer.ChapterTrackSpec(samples = listOf("One", "Two", "Three").map { textSample(it) }, durations = listOf(60_000, 120_000, 30_000), timescale = 1000),
            udta = listOf(chpl(1, "u8", listOf(Mp4Writer.NeroChapter("A", 0), Mp4Writer.NeroChapter("B", 600_000_000))), meta(listOf(ilstText("©nam", "Made")))),
        ).file
        check("the seed", rich)
        check("a box larger than the file", concat(ftyp(), u32(0x7FFFFFF0L), fourcc("moov"), zeros(64)))
        check("a box of 64-bit size, huge", concat(ftyp(), u32(1), fourcc("moov"), u64(Long.MAX_VALUE), zeros(64)))
        check("a box of size 4", concat(ftyp(), u32(4), fourcc("moov"), zeros(64)))
        check("a box of size 0 inside", concat(ftyp(), box("moov", u32(0), fourcc("udta"), zeros(32))))
        var nested = box("udta", zeros(8))
        repeat(10_000) { nested = box("udta", nested) }
        check("udta inside itself 10,000 deep", concat(ftyp(), box("moov", mvhd(0, 1000, 60_000), nested)))
        var meta = box("meta", zeros(4))
        repeat(5_000) { meta = box("meta", zeros(4), meta) }
        check("meta inside itself 5,000 deep", concat(ftyp(), box("moov", mvhd(0, 1000, 60_000), box("udta", meta))))
        check("a child larger than its parent", concat(ftyp(), box("moov", u32(0x00100000), fourcc("trak"), zeros(16))))
        val rng = Random(19)
        for ((i, b) in mutated(rich, 300, rng).withIndex()) check("random $i", b)
        assertEquals("faults", emptyList<String>(), faults)
    }

    private fun syncsafe(n: Int) = byteArrayOf(((n ushr 21) and 0x7f).toByte(), ((n ushr 14) and 0x7f).toByte(), ((n ushr 7) and 0x7f).toByte(), (n and 0x7f).toByte())
    private fun be32(n: Int) = byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())
    private fun frame(id: String, body: ByteArray, size: Int = body.size) = id.toByteArray(Charsets.ISO_8859_1) + be32(size) + byteArrayOf(0, 0) + body
    private fun tag(frames: ByteArray, size: Int = frames.size) = "ID3".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(3, 0, 0) + syncsafe(size) + frames

    /** Null when read (a tag or none); else what went wrong in the reader. */
    private fun id3(head: ByteArray): String? = try { readId3(head); null } catch (e: Throwable) { e.toString() }

    @Test fun anId3TagLyingAndAtRandomGivesWhatItCan() {
        val faults = ArrayList<String>()
        fun check(case: String, head: ByteArray) { id3(head)?.let { faults += "$case: $it" } }
        val text = byteArrayOf(0) + "Made".toByteArray(Charsets.ISO_8859_1)
        val picture = byteArrayOf(0) + "image/jpeg".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0, 3, 0) + ByteArray(200) { it.toByte() }
        val frames = frame("TIT2", text) + frame("TPE1", text) + frame("APIC", picture) + frame("TRCK", byteArrayOf(0) + "3/9".toByteArray())
        val seed = tag(frames)
        check("the seed", seed)
        check("a frame larger than the tag", tag(frame("TIT2", text, size = 0x0FFFFFFF) + frame("TPE1", text)))
        check("a frame of size 0", tag(frame("TIT2", ByteArray(0)) + frame("TPE1", text)))
        check("a tag larger than what was read", tag(frames, size = 0x0FFFFFFF))
        check("a picture frame that is all header", tag(frame("APIC", byteArrayOf(0) + "image/".toByteArray())))
        check("10,000 empty frames", tag(ByteArray(0).let { var f = it; repeat(10_000) { f += frame("TXXX", ByteArray(1)) }; f }))
        val rng = Random(23)
        for ((i, b) in mutated(seed, 300, rng).withIndex()) check("random $i", b)
        assertEquals("faults", emptyList<String>(), faults)
    }

    /** Every record of every store, as a string, for saying that nothing changed. */
    private fun snapshot(s: Storage): String = Storage.STORES.joinToString("\n") { store -> store + ": " + s.entries(store).toList().sortedBy { it.first }.joinToString() }

    @Test fun aLibraryFileThatIsNotOneChangesNothing() {
        val faults = ArrayList<String>()
        val from = MemoryStorage()
        from.put(Storage.SETTINGS, "reader", mapOf("fontSize" to 18))
        from.put(Storage.BOOKS, "b1", mapOf("id" to "b1", "title" to "Made"))
        val seed = exportLibrary(from, FakeLibraryFiles(tmp.newFolder()), { 5L })
        fun check(case: String, bytes: ByteArray) {
            val into = MemoryStorage()
            into.put(Storage.SETTINGS, "reader", mapOf("fontSize" to 21))
            val before = snapshot(into)
            try {
                importLibrary(into, FakeLibraryFiles(tmp.newFolder()), bytes)
            } catch (e: IllegalArgumentException) {
                if (snapshot(into) != before) faults += "$case: refused, but changed the library"
            } catch (e: Throwable) {
                faults += "$case: $e"
            }
        }
        check("the seed", seed)
        check("a zip, not a library file", byteArrayOf(0x50, 0x4b, 3, 4) + ByteArray(100))
        check("a newer version", String(seed).replace("\"version\":1", "\"version\":99").toByteArray())
        check("cut in half", seed.copyOf(seed.size / 2))
        check("empty", ByteArray(0))
        check("JSON of something else", "{\"kind\":\"photos\",\"stores\":{}}".toByteArray())
        val rng = Random(29)
        for ((i, b) in mutated(seed, 200, rng).withIndex()) check("random $i", b)
        assertEquals("faults", emptyList<String>(), faults)
    }
}
