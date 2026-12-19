package libri.desk

import libri.engine.xml.Dom
import libri.engine.xml.Name

/* What the sweep's counters ask of a chapter's tree. A node number outside the tree (0, or a layout's -1) is neither. */

internal fun isElementIn(dom: Dom, n: Int): Boolean = n > 0 && n < dom.size && dom.isElement(n)

internal fun isTextIn(dom: Dom, n: Int): Boolean = n > 0 && n < dom.size && dom.isText(n)

internal fun isHeading(dom: Dom, n: Int): Boolean = isElementIn(dom, n) && dom.tag[n] in Name.H1..Name.H6

/** The last node inside node `n`: node numbers rise in document order, so its nodes are `n` to this one. */
internal fun lastInside(dom: Dom, n: Int): Int {
    var end = n
    while (dom.last[end] != 0) end = dom.last[end]
    return end
}

/** Node `n`'s first child that is an element; 0 when it has none. */
internal fun firstElement(dom: Dom, n: Int): Int {
    var c = dom.first[n]
    while (c != 0 && !dom.isElement(c)) c = dom.next[c]
    return c
}
