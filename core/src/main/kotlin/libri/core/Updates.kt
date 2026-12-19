package libri.core

import libri.core.util.Json
import libri.core.util.Record

/**
 * Check for updates, its pure half: GitHub's newest release read and its version set against the one running. Asked only
 * when the reader taps Check for updates; nothing is downloaded, the release page opens in the browser.
 */
object Updates {
    /** Owner/name on GitHub. */
    const val REPOSITORY = "sadsnake1/libri"
    const val PAGE = "https://github.com/$REPOSITORY"
    const val NEW_ISSUE = "https://github.com/$REPOSITORY/issues/new/choose"
    /** The newest release that is neither a draft nor a prerelease. */
    const val LATEST = "https://api.github.com/repos/$REPOSITORY/releases/latest"

    sealed class Answer {
        /** The running version is the newest, or newer. */
        object Newest : Answer()
        /** A newer release: its version ("121", "1.10") and its page. */
        class Out(val version: String, val page: String) : Answer()
        /** No version to read (no release yet, a tag that is no version): nothing is claimed. */
        object Unread : Answer()
        /** An error or a limit reached. */
        object Unreached : Answer()
    }

    /** A tag's version as numbers: "1.10", "v1.10", "libri-121" or "Libri 121". Null for "1.2-beta", a word, and such. */
    fun version(tag: String): List<Int>? {
        var t = tag.trim()
        if (t.startsWith("libri", ignoreCase = true)) t = t.substring(5).trimStart('-', '_', ' ')
        if (t.startsWith('v') || t.startsWith('V')) t = t.substring(1)
        if (!NUMBERS.matches(t)) return null
        return t.split('.').map { it.toInt() }
    }

    /** What GitHub's reply to [LATEST] means for the version running. */
    fun answer(current: String, status: Int, body: String): Answer {
        if (status == 404) return Answer.Unread
        if (status != 200) return Answer.Unreached
        val release = runCatching { Record.of(Json.parse(body)) }.getOrNull() ?: return Answer.Unread
        if (release.flag("draft") || release.flag("prerelease")) return Answer.Unread
        val tag = release.string("tag_name")
        val latest = version(tag) ?: return Answer.Unread
        val now = version(current) ?: return Answer.Unread
        return if (compare(latest, now) > 0) Answer.Out(latest.joinToString("."), page(tag)) else Answer.Newest
    }

    /** Made from the repository, never taken from the answer. */
    fun page(tag: String): String = "https://github.com/$REPOSITORY/releases/tag/" + escape(tag)

    /** Numbers part by part; a missing part counts as 0, so "1.2" and "1.2.0" are the same. */
    private fun compare(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until maxOf(a.size, b.size)) {
            val d = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }

    /** A URL path part: every UTF-8 byte but letters, digits and - . _ ~ as %XX. */
    private fun escape(s: String): String = buildString {
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xff
            if (c.toChar().let { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in "-._~" }) append(c.toChar())
            else append('%').append(HEX[c shr 4]).append(HEX[c and 15])
        }
    }

    private val NUMBERS = Regex("\\d{1,9}(\\.\\d{1,9})*")
    private const val HEX = "0123456789ABCDEF"
}
