package libri.core.audio

import libri.core.util.JS_SPACE_RUN

/*
 * Chapter titles from an audiobook folder's file names. The patterns spell out their classes ([0-9], an explicit space
 * set, ASCII letters) so they match the same on every Java: the phone reads \d, \s and case more widely.
 */

private val EXTENSION = Regex("\\.(?=[a-zA-Z0-9]*[a-zA-Z])[a-zA-Z0-9]{1,5}\\z")
// Tried on text whose spaces are already single and plain.
private val NUMBERED = Regex("[0-9]+ *(?:[-–—:)]+|\\.(?![0-9])) *([\\s\\S]+)")
private val NUMBERED_BY_SPACE = Regex("[0-9]+ ([\\s\\S]+)")
private val DIGITS = Regex("[0-9]+")

/**
 * A chapter title from an audio file's name: "01 - The Beginning.mp3" gives "The Beginning", "Chapter_03.mp3" gives
 * "Chapter 03" and "03.mp3" gives "Track 3".
 */
fun chapterTitleFromFileName(fileName: String): String {
    val base = fileName.substring(maxOf(fileName.lastIndexOf('/'), fileName.lastIndexOf('\\')) + 1)
    val stem = base.replaceFirst(EXTENSION, "")
    val spaced = stem.replace('_', ' ').replace(JS_SPACE_RUN, " ").trim()
    if (spaced.isEmpty()) return base.trim()

    val numbered = NUMBERED.matchEntire(spaced) ?: NUMBERED_BY_SPACE.matchEntire(spaced)
    val title = numbered?.groupValues?.get(1)?.trim() ?: spaced
    if (DIGITS.matches(title)) return "Track ${title.trimStart('0').ifEmpty { "0" }}"
    return title
}

/**
 * Whether a chapter title is only what a file's name left, a name made for machines rather than for reading: no space
 * in it, and a number still in the title ("countofmontecristo_001_dumas_64kb.mp3"). A player says "Chapter 1" there;
 * "01_The_Long_Road.mp3" keeps "The Long Road".
 */
fun isFileNameLeftover(title: String, fileName: String): Boolean {
    val base = fileName.substring(maxOf(fileName.lastIndexOf('/'), fileName.lastIndexOf('\\')) + 1)
    val stem = base.replaceFirst(EXTENSION, "")
    return !JS_SPACE_RUN.containsMatchIn(stem) && DIGITS.containsMatchIn(title) && title == chapterTitleFromFileName(fileName)
}
