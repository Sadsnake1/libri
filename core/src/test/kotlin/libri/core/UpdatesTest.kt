package libri.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
    @Test fun aVersionIsReadFromATagWithOrWithoutItsMarks() {
        assertEquals(listOf(1, 10), Updates.version("1.10"))
        assertEquals(listOf(1, 10), Updates.version("v1.10"))
        assertEquals(listOf(2), Updates.version("V2"))
        assertEquals(listOf(121), Updates.version("libri-121"))
        assertEquals(listOf(121), Updates.version("Libri 121"))
        assertEquals(listOf(120), Updates.version(" 120 "))
    }

    @Test fun aTagThatIsNoVersionReadsAsNone() {
        for (tag in listOf("", "nightly", "v", "1.2-beta", "1..2", "1.", ".1", "libri", "12345678901", "1.2.x")) {
            assertNull(tag, Updates.version(tag))
        }
    }

    @Test fun versionsCompareByNumberNotByLetter() {
        fun released(current: String, tag: String) = Updates.answer(current, 200, """{"tag_name":"$tag"}""")
        assertTrue(released("1.9", "1.10") is Updates.Answer.Out)
        assertSame(Updates.Answer.Newest, released("1.10", "1.9"))
        assertTrue(released("120", "libri-121") is Updates.Answer.Out)
        assertSame(Updates.Answer.Newest, released("120", "v120"))
        assertSame(Updates.Answer.Newest, released("1.2", "1.2.0"))
        assertTrue(released("1.2", "1.2.1") is Updates.Answer.Out)
        assertSame(Updates.Answer.Unread, released("120", "nightly"))
        assertSame(Updates.Answer.Unread, released("", "121"))
    }

    @Test fun aNewerReleaseIsOfferedWithItsVersionAndTag() {
        val out = Updates.answer("120", 200, """{"tag_name":"libri-121","name":"Libri 121","draft":false,"prerelease":false}""")
        assertTrue(out is Updates.Answer.Out)
        out as Updates.Answer.Out
        assertEquals("121", out.version)
        assertEquals("https://github.com/${Updates.REPOSITORY}/releases/tag/libri-121", out.page)
    }

    @Test fun theSameOrAnOlderReleaseSaysNewest() {
        assertSame(Updates.Answer.Newest, Updates.answer("121", 200, """{"tag_name":"v121"}"""))
        assertSame(Updates.Answer.Newest, Updates.answer("122", 200, """{"tag_name":"v121"}"""))
    }

    @Test fun anAnswerWithNoVersionOffersNothing() {
        assertSame(Updates.Answer.Unread, Updates.answer("120", 200, """{"tag_name":"latest"}"""))
        assertSame(Updates.Answer.Unread, Updates.answer("120", 200, """{"name":"Libri 121"}"""))
        assertSame(Updates.Answer.Unread, Updates.answer("120", 200, "<html>not json</html>"))
        assertSame(Updates.Answer.Unread, Updates.answer("120", 200, "[1, 2]"))
        assertSame(Updates.Answer.Unread, Updates.answer("120", 200, """{"tag_name":"v121","draft":true}"""))
        assertSame(Updates.Answer.Unread, Updates.answer("120", 200, """{"tag_name":"v121","prerelease":true}"""))
        // No release published yet: GitHub says 404.
        assertSame(Updates.Answer.Unread, Updates.answer("120", 404, """{"message":"Not Found"}"""))
        // The running version unreadable (a debug name): nothing claimed either way.
        assertSame(Updates.Answer.Unread, Updates.answer("dev", 200, """{"tag_name":"v121"}"""))
    }

    @Test fun gitHubNotAnsweringIsSaidSo() {
        assertSame(Updates.Answer.Unreached, Updates.answer("120", 503, ""))
        assertSame(Updates.Answer.Unreached, Updates.answer("120", 403, """{"message":"API rate limit exceeded"}"""))
        assertSame(Updates.Answer.Unreached, Updates.answer("120", 500, """{"tag_name":"v121"}"""))
    }

    @Test fun thePageAddressIsMadeHereAndItsTagEscaped() {
        assertEquals("https://github.com/${Updates.REPOSITORY}/releases/tag/v1.2", Updates.page("v1.2"))
        assertEquals("https://github.com/${Updates.REPOSITORY}/releases/tag/Libri%20121", Updates.page("Libri 121"))
        assertEquals("https://api.github.com/repos/${Updates.REPOSITORY}/releases/latest", Updates.LATEST)
    }
}
