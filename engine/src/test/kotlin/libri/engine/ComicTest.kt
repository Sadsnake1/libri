package libri.engine

import libri.engine.io.ArraySource
import libri.engine.io.BookError
import libri.engine.io.Zip
import libri.engine.pages.Comic
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicTest {
    @Test fun pagesInNaturalOrderJunkPassedOverInfoRead() {
        val p2 = byteArrayOf(2, 2, 2)
        val p10 = ByteArray(5000) { 10 }
        val info = "<ComicInfo><Title>Tom &amp; Jerry</Title><Series>Cats</Series><Manga>YesAndRightToLeft</Manga></ComicInfo>"
        val file = Books.zip(
            linkedMapOf(
                "art/Page10.JPG" to p10,
                "art/page2.jpg" to p2,
                "art/page1.png" to byteArrayOf(1),
                "__MACOSX/art/._page1.png" to byteArrayOf(9),
                "art/.hidden.jpg" to byteArrayOf(9),
                "art/Thumbs.db" to byteArrayOf(9),
                "art/notes.txt" to byteArrayOf(9),
                "ComicInfo.xml" to info.toByteArray(),
            ),
            stored = setOf("art/page2.jpg"),
        )
        val source = ArraySource(file)
        val comic = Comic(source, Zip(source))
        assertEquals(listOf("art/page1.png", "art/page2.jpg", "art/Page10.JPG"), comic.pages.map { it.name })
        assertEquals("Tom & Jerry", comic.title)
        assertTrue(comic.rightToLeft)
        // A stored page is read in place; a compressed one through the zip.
        assertArrayEquals(p2, comic.bytes(1))
        assertArrayEquals(p10, comic.bytes(2))
        // The old app counted every name with a lower-case picture extension, junk too, and left out "Page10.JPG".
        assertEquals(2, comic.oldIndex(0))
        assertEquals(-1, comic.oldIndex(2))
        assertEquals(1, comic.fromOldIndex(3))
        assertEquals(-1, comic.fromOldIndex(1))
    }

    // A stored page is never read whole on the directory's word: one it says is larger than the limit is refused.
    @Test fun aStoredPageLargerThanTheLimitIsRefused() {
        val file = Books.zip(mapOf("a.jpg" to byteArrayOf(1, 2, 3)), stored = setOf("a.jpg"))
        // The directory's sizes for it (compressed at +20, whole at +24 of its entry) made 2 GB.
        var at = file.size - 22
        while (at >= 0 && !(file[at] == 0x50.toByte() && file[at + 1] == 0x4B.toByte() && file[at + 2] == 1.toByte() && file[at + 3] == 2.toByte())) at--
        for (field in intArrayOf(20, 24)) byteArrayOf(-16, -1, -1, 0x7F).copyInto(file, at + field)
        val source = ArraySource(file)
        val comic = Comic(source, Zip(source))
        val e = try { comic.bytes(0); null } catch (x: BookError) { x }
        assertEquals(BookError.Kind.TooLarge, e?.kind)
    }

    @Test fun aComicWithNoPicturesIsEmptyNotDamaged() {
        // This case has an error kind of its own, so the app need not tell it by the error's words.
        val source = ArraySource(Books.zip(mapOf("readme.txt" to "nothing".toByteArray())))
        val e = try { Comic(source, Zip(source)); null } catch (x: BookError) { x }
        assertEquals(BookError.Kind.Empty, e?.kind)
    }

    @Test fun withoutComicInfoItReadsLeftToRight() {
        val source = ArraySource(Books.zip(mapOf("a.jpg" to byteArrayOf(1))))
        val comic = Comic(source, Zip(source))
        assertEquals(false, comic.rightToLeft)
        assertEquals("", comic.title)
    }
}
