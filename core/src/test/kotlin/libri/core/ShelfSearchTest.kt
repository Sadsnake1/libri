package libri.core

import libri.core.library.ShelfSearch
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfSearchTest {
    @Test fun findsWithoutAccentsAndInAnyOrder() {
        fun finds(words: String, title: String, author: String = "") = ShelfSearch(words).finds(title, author)
        assertTrue(finds("tara", "Țara de dincolo"))
        assertTrue(finds("ŢARA", "Țara de dincolo"))
        assertTrue(finds("herbert dune", "Dune", "Frank Herbert"))
        assertTrue(finds("толстои", "Война и мир", "Лев Толстой"))
        assertTrue("half a word, as before", finds("lestat", "The Vampire Lestat"))
        assertTrue(finds(" ", "Anything"))
        assertTrue(finds("don't", "Don’t Look"))
        assertFalse(finds("dune asimov", "Dune", "Frank Herbert"))
        assertFalse(finds("tarb", "Țara de dincolo"))
    }
}
