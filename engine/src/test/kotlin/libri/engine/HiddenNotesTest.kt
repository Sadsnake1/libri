package libri.engine

import libri.engine.book.HiddenNotes
import libri.engine.layout.ChapterLayout
import libri.engine.layout.LayoutSpec
import libri.engine.xml.Dom
import libri.engine.xml.Name
import libri.engine.xml.XmlParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Notes a book's CSS hides: shown in a notes section of their own, kept hidden beside their mark. */
class HiddenNotesTest {
    private fun dom(body: String): Dom {
        val xml = "<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><body>$body</body></html>"
        return XmlParser(Name.interner()).parse(xml.toCharArray(), xml.length)
    }

    private fun nodeWithId(d: Dom, id: String): Int = (1 until d.size).first { d.isElement(it) && d.attrText(it, Name.ID) == id }

    // In a notes file of its own: its back-link names the chapter's file, so it points at nothing inside this one.
    @Test fun aNoteKeptApartFromItsMarkIsShown() {
        val d = dom("<h2>Chapter One</h2><aside epub:type=\"footnote\" id=\"fn1\"><p><a href=\"ch1.xhtml#r1\">fn1</a> A note.</p></aside>")
        val pointedAt = HiddenNotes.fragments(d, "text/notes.xhtml")
        assertEquals(emptySet<String>(), pointedAt)
        assertTrue(HiddenNotes.showHidden(d, nodeWithId(d, "fn1"), lazyOf(pointedAt)))
    }

    /** A link counts when it names no file or this one, by whatever way it names it. */
    @Test fun linksToTheirOwnFileCountWhicheverWayTheyNameIt() {
        val d = dom("<p><a href=\"#a\">1</a><a href=\"c1.xhtml#b\">2</a><a href=\"../text/c1.xhtml#c\">3</a><a href=\"c%31.xhtml#d\">4</a><a href=\"c0.xhtml#e\">5</a></p>")
        assertEquals(setOf("a", "b", "c", "d"), HiddenNotes.fragments(d, "text/c1.xhtml"))
    }

    @Test fun aNoteBesideItsMarkStaysHidden() {
        val d = dom("<p>Words<a epub:type=\"noteref\" href=\"#fn1\">1</a></p><aside epub:type=\"footnote\" id=\"fn1\"><p>A note.</p></aside>")
        assertFalse(HiddenNotes.showHidden(d, nodeWithId(d, "fn1"), lazyOf(HiddenNotes.fragments(d, "c.xhtml"))))
    }

    @Test fun aNoteNoLinkCanReachStaysHidden() {
        val d = dom("<p>Text</p><aside epub:type=\"footnote\" class=\"n\"><p>Note</p></aside>")
        val aside = (1 until d.size).first { d.isElement(it) && d.tag[it] == Name.ASIDE }
        assertFalse(HiddenNotes.showHidden(d, aside, lazyOf(HiddenNotes.fragments(d, "c.xhtml"))))
    }

    @Test fun aBlockOfNotesShowsWhenItHoldsOneApart() {
        val d = dom("<section epub:type=\"endnotes\" id=\"notes\"><p id=\"n1\">One.</p></section>")
        assertTrue(HiddenNotes.showHidden(d, nodeWithId(d, "notes"), lazyOf(HiddenNotes.fragments(d, "c.xhtml"))))
    }

    @Test fun anythingElseHiddenStaysHidden() {
        val d = dom("<div id=\"x\"><p>Not a note.</p></div>")
        assertFalse(HiddenNotes.showHidden(d, nodeWithId(d, "x"), lazyOf(HiddenNotes.fragments(d, "c.xhtml"))))
    }

    @Test fun aNoteByItsRoleCounts() {
        val d = dom("<div role=\"doc-endnote\" id=\"en1\"><p>An endnote.</p></div>")
        assertTrue(HiddenNotes.showHidden(d, nodeWithId(d, "en1"), lazyOf(HiddenNotes.fragments(d, "c.xhtml"))))
    }

    // ---- notes in a book laid out whole ----

    private fun words(l: ChapterLayout): Int = (0 until l.segCount).count { l.segWord[it] >= 0 }


    private fun withNotes(files: List<String>, chapter: Int): ChapterLayout {
        fun page(body: String) = "<?xml version=\"1.0\" encoding=\"utf-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><head><title>t</title></head><body>$body</body></html>"
        val extra = LinkedHashMap<String, ByteArray>()
        files.forEachIndexed { i, f -> extra["OEBPS/text/c$i.xhtml"] = page(f).toByteArray() }
        val s = Books.session(Books.epub(files, "p{margin:0}", extra))
        val l = ChapterLayout()
        s.layout(chapter, LayoutSpec(300f, 400f, 16f, "serif", "p{line-height:20px}aside[epub:type~=\"footnote\"]{display:none}"), l)
        return l
    }

    private val mark = "<p>Text one<a href=\"#fn1\" id=\"r1\" epub:type=\"noteref\">1</a> more.</p>"

    /** Guard: a popup note beside its mark is not set in the page. */
    @Test fun aPopupNoteBesideItsMarkIsHidden() {
        assertEquals(5, words(withNotes(listOf("$mark<aside epub:type=\"footnote\" id=\"fn1\"><p>NOTE alpha beta gamma delta</p></aside><p>End.</p>"), 0)))
    }

    /** The same note with an id on its own paragraph (a back-link's, a sentence's) stays hidden. */
    @Test fun aPopupNoteWithAnIdInsideItStaysHidden() {
        assertEquals(5, words(withNotes(listOf("$mark<aside epub:type=\"footnote\" id=\"fn1\"><p id=\"p9\">NOTE alpha beta gamma delta</p></aside><p>End.</p>"), 0)))
    }

    /** Guard: notes kept in a file of their own are shown there. */
    @Test fun notesInAFileOfTheirOwnAreShown() {
        assertTrue(words(withNotes(listOf("<p>x</p>", "<aside epub:type=\"footnote\" id=\"n1\"><p><a href=\"c0.xhtml#r1\">1</a> NOTE alpha beta</p></aside>"), 1)) > 0)
    }

    /** They are shown too when a back-link's fragment happens to repeat the note's own id. */
    @Test fun notesInAFileOfTheirOwnAreShownWhateverTheirBackLinksAreCalled() {
        assertTrue(words(withNotes(listOf("<p>x</p>", "<aside epub:type=\"footnote\" id=\"n1\"><p><a href=\"c0.xhtml#n1\">1</a> NOTE alpha beta</p></aside>"), 1)) > 0)
    }
}
