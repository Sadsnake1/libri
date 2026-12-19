package libri.core.util

/*
 * JavaScript's white space (its `\s` and `trim()`): what core splits and trims text by, so titles, authors and keys come
 * out as the records already kept have them. Java's `\s` is ASCII only, and Kotlin's trim() leaves U+FEFF but takes
 * U+001C to U+001F.
 */

/** JavaScript's `\s`, as a character class for a Regex. */
internal const val JS_SPACE = "[\\t\\n\\u000b\\f\\r \\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]"

/** A run of one or more of them. */
internal val JS_SPACE_RUN = Regex("$JS_SPACE+")

private const val JS_SPACES = "\t\n\u000b\u000c\r                  　﻿"

internal fun isJsSpace(c: Char): Boolean = JS_SPACES.indexOf(c) >= 0

/** JavaScript's `String.prototype.trim`. */
internal fun jsTrim(text: String): String = text.trim(::isJsSpace)
