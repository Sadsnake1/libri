package libri.engine.book

import libri.engine.xml.Dom
import libri.engine.xml.Name

/**
 * A chapter's own title, for a file no contents entry starts in (Project Gutenberg's lists often name only the front
 * matter): its first heading, or the first element its class calls a chapter's title; "" for none.
 */
fun headingIn(dom: Dom): String {
    for (n in 1 until dom.size) {
        if (!dom.isElement(n)) continue
        val titled = dom.tag[n] in Name.H1..Name.H6 ||
            dom.attrText(n, Name.CLASS)?.split(' ')?.any { it.lowercase() in TITLE_CLASSES } == true
        if (!titled) continue
        val text = dom.titleOf(n).replace(SPACES, " ").trim()
        if (text.isNotEmpty() && text.length <= MOST_LETTERS) return text
    }
    return ""
}

private val TITLE_CLASSES = setOf("chapter", "chapter-title", "chaptertitle", "chapterhead", "chapter-head", "title", "heading")
private val SPACES = Regex("\\s+")

/** Longer than this, it is a paragraph styled as a heading, not a title. */
private const val MOST_LETTERS = 80
