package libri.engine.book

import libri.engine.layout.ChapterLayout
import libri.engine.place.Place
import libri.engine.xml.Dom
import libri.engine.xml.Name

/* Which contents entry a Reader's page is in, and where each entry starts in its chapter's tree. */

/** The first entry that starts on page `page` of `chapter`, whose first place is `first`; -1 for none. Read after [entryOf]. */
internal fun Reader.firstEntryOn(chapter: Int, page: Int, first: Place): Int {
    val starts = entryStarts[chapter] ?: return -1
    var i = 0
    while (i < starts.size) {
        val node = starts[i + 1]
        if (node <= entryLast && (if (node == 0) page == 0 else startsOn(node, first))) return starts[i]
        i += 2
    }
    return -1
}

/** The contents entry page `page` of chapter `chapter` is in: the last that starts on it or before, by its anchor's node. */
internal fun Reader.entryOf(l: ChapterLayout, chapter: Int, page: Int): Int {
    entryStart = -1
    entryLast = -1
    if (contents.isEmpty()) return -1
    var found = -1
    val dom = l.dom
    if (dom != null && page in 0 until l.pageCount) {
        val last = lastNodeOn(l, page)
        entryLast = last
        val starts = entryStarts.getOrPut(chapter) { startsIn(dom, chapter) }
        var i = 0
        while (i < starts.size) { if (starts[i + 1] <= last) { found = starts[i]; entryStart = starts[i + 1] }; i += 2 }
    }
    if (found >= 0) return found
    // None of this chapter's has started: the last entry of a chapter before it.
    for (i in contents.indices) if (contents[i].chapter in 0 until chapter) found = i
    return found
}

/**
 * Whether the entry after `entry` in the contents' order (the first after it that starts in a file) begins in `chapter`
 * after node `last` (a page's last) and at or before `next` (the next page's first): there the page ends its entry and
 * scrolled text stops. An entry listed out of reading order is no stop: a list of illustrations at the contents' end,
 * sending into a chapter, would stop the text before its picture and the next entry would be the chapter after.
 */
internal fun Reader.nextEntryBetween(chapter: Int, entry: Int, last: Int, next: Int): Boolean {
    if (last < 0) return false
    var following = entry + 1
    while (following < contents.size && contents[following].chapter < 0) following++
    if (following >= contents.size) return false
    val starts = entryStarts[chapter] ?: return false
    var i = 0
    while (i < starts.size) {
        if (starts[i] == following) return starts[i + 1] > last && starts[i + 1] <= next
        i += 2
    }
    return false
}

internal fun startsOn(start: Int, first: Place): Boolean = start > first.node || (start == first.node && first.offset == 0)

/** Where each entry of a chapter starts, as (entry, node) pairs: its anchor's first words or picture, else the chapter's start. */
internal fun Reader.startsIn(dom: Dom, chapter: Int): IntArray = entryStarts(contents, dom, chapter)

/**
 * The contents entry node `node` of `chapter` is in, by [entryStarts]' `starts`: the last that starts at it or before,
 * else the last entry of a chapter before; -1 for none.
 */
internal fun entryAt(contents: List<ContentsEntry>, starts: IntArray, chapter: Int, node: Int): Int {
    var found = -1
    var i = 0
    while (i < starts.size) { if (starts[i + 1] <= node) found = starts[i]; i += 2 }
    if (found >= 0) return found
    for (k in contents.indices) if (contents[k].chapter in 0 until chapter) found = k
    return found
}

/** [Reader.startsIn] for any walk of a chapter's tree (a search too), the book's `contents` given. */
internal fun entryStarts(contents: List<ContentsEntry>, dom: Dom, chapter: Int): IntArray {
    // One walk over the tree for all anchors: a book in one file can have hundreds.
    val nodeOfId = HashMap<Int, Int>()
    for (e in contents) if (e.chapter == chapter && e.fragment != null) dom.names.find(e.fragment).let { if (it >= 0) nodeOfId[it] = -1 }
    if (nodeOfId.isNotEmpty()) for (node in 1 until dom.size) {
        if (!dom.isElement(node)) continue
        if (nodeOfId[dom.idOf[node]] == -1) nodeOfId[dom.idOf[node]] = node
    }
    val out = ArrayList<Int>()
    // A cover set before chapter one's words: the first entry with no anchor is the cover, any after it start at the words.
    val afterCover = if (chapter == 0) wordsAfterPicture(dom) else 0
    var startTaken = false
    for ((i, e) in contents.withIndex()) {
        if (e.chapter != chapter) continue
        var anchor = if (e.fragment == null) 0 else dom.names.find(e.fragment).let { if (it >= 0) nodeOfId[it] ?: -1 else -1 }
        if (e.fragment == null) { if (startTaken) anchor = afterCover; startTaken = true }
        if (anchor < 0) continue
        var start = anchor
        if (anchor > 0) {
            while (start < dom.size && !shows(dom, start)) start++
            if (start >= dom.size) start = anchor
        }
        out += i; out += start
    }
    return out.toIntArray()
}

/** The node of a file's first words when a picture comes before them in its body; 0 when words come first, or none come. */
private fun wordsAfterPicture(dom: Dom): Int {
    val html = dom.child(0, Name.HTML)
    val body = if (html > 0) dom.child(html, Name.BODY) else -1
    if (body <= 0) return 0
    var picture = false
    for (node in body + 1 until dom.size) {
        if (!shows(dom, node)) continue
        if (dom.isText(node)) return if (picture) node else 0
        picture = true
    }
    return 0
}

/** Whether a node draws something of its own: text with a letter or sign in it, or a picture. */
internal fun shows(dom: Dom, node: Int): Boolean {
    if (dom.isText(node)) { for (k in dom.a0[node] until dom.a1[node]) if (dom.chars[k] > ' ') return true; return false }
    return Name.isPicture(dom.tag[node])
}
