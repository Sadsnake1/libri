package libri.core

import libri.core.util.Hash
import libri.core.util.Json
import libri.core.util.Record
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class UtilTest {
    @Test fun hashMatchesTheOldApp() {
        // Worked out with the old app's hashString (src/core/util/hash.ts).
        assertEquals("cbf29ce484222325", Hash.of(""))
        assertEquals("af63dc4c8601ec8c", Hash.of("a"))
        assertEquals(EXPECTED_URI_HASH, Hash.of("content://com.android.externalstorage.documents/document/primary%3ABooks%2FMoby%20Dick.epub"))
        assertEquals(EXPECTED_ACCENT_HASH, Hash.of("Țară 😀"))
    }

    @Test fun jsonRoundTrips() {
        val text = """{"format":1,"savedAt":1764312345678,"stores":{"books":[["id1",{"title":"A \"quoted\" title\n","progress":0.25,"opened":null,"tags":[true,false]}]]},"covers":[]}"""
        val value = Json.parse(text)
        assertEquals(text, Json.write(value))
        val root = Record.of(value)!!
        assertEquals(1.0, root.number("format"), 0.0)
        assertEquals(1764312345678L, root.long("savedAt"))
        val book = Record.of((root.record("stores")!!.list("books")[0] as List<*>)[1])!!
        assertEquals("A \"quoted\" title\n", book.string("title"))
        assertEquals(0.25, book.number("progress"), 0.0)
        assertTrue(book.has("opened"))
        assertNull(book.record("opened"))
        assertEquals("fallback", book.string("missing", "fallback"))
        assertEquals("é\u0001", Json.parse("\"\\u00e9\\u0001\""))
    }

    @Test fun jsonRefusesWhatIsNotJson() {
        for (bad in listOf("", "{", "[1,]", "{\"a\" 1}", "tru", "1 2", "\"abc", "[".repeat(300))) {
            try {
                Json.parse(bad)
                fail("parsed: $bad")
            } catch (e: Json.JsonError) {
                // expected
            }
        }
    }

    private companion object {
        const val EXPECTED_URI_HASH = "0a0ae57495cd356c"
        const val EXPECTED_ACCENT_HASH = "20e2f6f2639f8114"
    }
}
