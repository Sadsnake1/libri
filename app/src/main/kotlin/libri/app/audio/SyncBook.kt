package libri.app.audio

import java.io.Closeable
import libri.app.shell.App
import libri.core.model.BookRecord
import libri.core.sync.ChapterText
import libri.core.sync.SyncFront
import libri.core.sync.SyncText
import libri.core.sync.beads.Letters
import libri.core.sync.beads.Spoken
import libri.engine.book.TextBook
import libri.engine.book.TextBooks
import libri.engine.book.chapterTree
import libri.engine.book.checkedLanguage
import libri.engine.io.ChannelSource
import libri.engine.place.Cfi
import libri.engine.place.Place
import libri.engine.util.Interner
import libri.engine.xml.Name

/**
 * A book's text as reading and listening at one place reads it, a section (a chapter of its file) at a time: its
 * sentences, where each begins in the chapter's tree, and its characters (ChapterText: notes left out, as a narrator
 * reads none). Blocks; never on the main thread. Closed when done with.
 */
class SyncBook private constructor(private val source: ChannelSource, private val book: TextBook) : Closeable {
    private val names: Interner = Name.interner()

    val sections: Int get() = book.chapterCount

    /** As its file has it ("en-GB"), unless its text plainly says another (TextLanguage); empty when neither tells. */
    val language: String by lazy { book.checkedLanguage() }

    /**
     * One section: its sentences, where each begins and ends, its characters (each sentence's length plus one), those
     * left out as notes, and its own epub:types (SyncFront).
     */
    class Section(val index: Int, val sentences: List<String>, val starts: List<Place>, val ends: List<Place>, val chars: Int, val notes: Int = 0,
        val types: Set<String> = emptySet())

    /** Section `c`'s sentences; none for a chapter that cannot be read. */
    fun section(c: Int): Section {
        val dom = try { book.chapterTree(c, names) } catch (e: Exception) { return Section(c, emptyList(), emptyList(), emptyList(), 0) }
        val text = StringBuilder()
        val nodes = IntArray(dom.charCount + dom.size * 2 + 16)
        val offsets = IntArray(nodes.size)
        val notes = ChapterText.walk(dom, text, nodes, offsets)
        val pieces = SyncText.sentences(text)
        val starts = pieces.map { p -> Place(c, nodes[p.start], offsets[p.start]) }
        // Just past the last character, in the node that character came from.
        val ends = pieces.map { p -> Place(c, nodes[p.end - 1], offsets[p.end - 1] + 1) }
        return Section(c, pieces.map { it.text }, starts, ends, pieces.sumOf { it.text.length + 1 }, notes, SyncFront.ownTypes(dom))
    }

    /** Section `c` as the voice reads it, to follow it word by word, by the letters it was paired with; the same sentences as [section] gives. */
    fun spoken(c: Int, letters: Letters): Spoken {
        val dom = try { book.chapterTree(c, names) } catch (e: Exception) { return Spoken(c, emptyList()) }
        val text = StringBuilder()
        val nodes = IntArray(dom.charCount + dom.size * 2 + 16)
        val offsets = IntArray(nodes.size)
        ChapterText.walk(dom, text, nodes, offsets)
        return Spoken.of(c, text, SyncText.sentences(text), letters, { Place(c, nodes[it], offsets[it]) }, { Place(c, nodes[it], offsets[it] + 1) })
    }

    /** The characters of the book's front matter (SyncFront), by its sections' types and its guide's; 0 for a non-EPUB. */
    fun frontChars(sections: List<Section>): Double {
        val byChapter = HashMap<Int, Set<String>>()
        for ((path, types) in SyncFront.marks { book.resource(it) }) {
            val c = book.chapterOf(path)
            if (c >= 0) byChapter[c] = (byChapter[c] ?: emptySet()) + types
        }
        return SyncFront.chars(sections.filter { it.chars > 0 }.map { SyncFront.File(it.chars, it.types, byChapter[it.index] ?: emptySet()) })
    }

    /** The CFI of `place`, as the reader saves places. */
    fun cfi(place: Place): String = Cfi.fromPlace(place, book, book.chapterTree(place.chapter, names))

    /** Where a CFI points, as [cfi] writes it; null when it points into no chapter that can be read. */
    fun placeOf(cfi: String): Place? {
        val path = Cfi.parse(cfi) ?: return null
        val c = Cfi.chapterOf(path, book)
        return if (c < 0) null else try { Cfi.toPlace(path, c, book.chapterTree(c, names)) } catch (e: Exception) { null }
    }

    /** The range CFI from one place to another in the same section: a jump's sentence, outlined on the page. */
    fun range(from: Place, to: Place): String = Cfi.range(from, to, book, book.chapterTree(from.chapter, names))

    override fun close() = source.close()

    companion object {
        /** The book's file opened for its text; null when it cannot be. Blocks. */
        fun open(app: App, record: BookRecord): SyncBook? {
            val channel = app.platform.files.open(record.file.uri) ?: return null
            val source = ChannelSource(channel)
            return try {
                SyncBook(source, TextBooks.open(source, Name.interner()))
            } catch (e: Exception) {
                source.close()
                null
            }
        }
    }
}
