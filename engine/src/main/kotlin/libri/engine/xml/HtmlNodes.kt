package libri.engine.xml

import libri.engine.io.Limits
import libri.engine.util.grown
import libri.engine.xml.HtmlParser.Companion.ELEMENT
import libri.engine.xml.HtmlParser.Companion.HTML
import libri.engine.xml.HtmlParser.Companion.TEXT

/* The nodes of the tree an HtmlParser builds: made, placed, joined and moved, then written into the Dom in document order. */

private fun HtmlParser.newNode(nodeKind: Byte): Int {
    val n = count
    if (n == kind.size) {
        val m = n * 2
        kind = kind.copyOf(m); tagOf = tagOf.copyOf(m); nsOf = nsOf.copyOf(m); parentOf = parentOf.copyOf(m); firstOf = firstOf.copyOf(m)
        lastOf = lastOf.copyOf(m); nextOf = nextOf.copyOf(m); prevOf = prevOf.copyOf(m); r0 = r0.copyOf(m); r1 = r1.copyOf(m)
        room = room.copyOf(m)
    }
    count = n + 1
    kind[n] = nodeKind; parentOf[n] = -1; firstOf[n] = 0; lastOf[n] = 0; nextOf[n] = 0; prevOf[n] = 0; nsOf[n] = HTML; room[n] = 0
    return n
}

/** An element named `tag` with the token's attributes when `attributes`, else none. */
internal fun HtmlParser.element(tag: Int, ns: Byte, attributes: Boolean): Int {
    val n = newNode(ELEMENT)
    tagOf[n] = tag
    nsOf[n] = ns
    r0[n] = ac
    if (attributes) {
        val k = tCount
        an = an.grown(ac + k); av0 = av0.grown(ac + k); av1 = av1.grown(ac + k)
        System.arraycopy(tAttrName, 0, an, ac, k); System.arraycopy(tV0, 0, av0, ac, k); System.arraycopy(tV1, 0, av1, ac, k)
        ac += k
    }
    r1[n] = ac
    return n
}

internal fun HtmlParser.cloneOf(node: Int): Int {
    val n = newNode(ELEMENT)
    tagOf[n] = tagOf[node]
    nsOf[n] = nsOf[node]
    val k = r1[node] - r0[node]
    an = an.grown(ac + k); av0 = av0.grown(ac + k); av1 = av1.grown(ac + k)
    System.arraycopy(an, r0[node], an, ac, k); System.arraycopy(av0, r0[node], av0, ac, k); System.arraycopy(av1, r0[node], av1, ac, k)
    r0[n] = ac
    ac += k
    r1[n] = ac
    return n
}

/** Inserts an element for the token at the appropriate place and opens it. */
internal fun HtmlParser.insert(tag: Int, ns: Byte = HTML): Int {
    val e = element(tag, ns, true)
    room()
    place(current())
    insertNode(e)
    push(e)
    return e
}

/** The same with no attributes: an element the standard implies (`head`, `body`, `tbody`, `tr`, `colgroup`, a `p` for a stray `</p>`). */
internal fun HtmlParser.insertPlain(tag: Int): Int {
    val e = element(tag, HTML, false)
    room()
    place(current())
    insertNode(e)
    push(e)
    return e
}

/** Where a node goes: inside `target`, or before the table when text or an element turns up where a table allows none. */
internal fun HtmlParser.place(target: Int) {
    if (foster && nsOf[target] == HTML && has(tableish, tagOf[target])) {
        var ti = -1
        for (i in depth - 1 downTo 0) if (tagOf[stack[i]] == Name.TABLE && nsOf[stack[i]] == HTML) { ti = i; break }
        if (ti < 0) { placeParent = stack[0]; placeBefore = 0; return }
        val table = stack[ti]
        if (parentOf[table] >= 0) { placeParent = parentOf[table]; placeBefore = table; return }
        placeParent = stack[ti - 1]; placeBefore = 0
        return
    }
    placeParent = target
    placeBefore = 0
}

internal fun HtmlParser.insertNode(node: Int) { if (placeBefore == 0) append(placeParent, node) else insertBefore(placeParent, node, placeBefore) }

/** The run cFrom..cTo of the pool as text at the appropriate place, joined to a text node just before it. */
internal fun HtmlParser.insertChars() {
    if (cFrom >= cTo) return
    place(current())
    val parent = placeParent
    if (parent == 0) return
    val before = if (placeBefore == 0) lastOf[parent] else prevOf[placeBefore]
    if (before != 0 && kind[before] == TEXT) {
        if (r1[before] == cFrom) { r1[before] = cTo; return }
        // Room kept after it when it was last moved to the pool's end (below): the run goes there.
        if (r1[before] + (cTo - cFrom) <= room[before]) {
            System.arraycopy(pool, cFrom, pool, r1[before], cTo - cFrom)
            r1[before] += cTo - cFrom
            return
        }
        // Already at the pool's end: only the new run is copied after it (copying the whole node each time is quadratic).
        if (r1[before] == poolLen) {
            val b = cTo - cFrom
            pool = pool.grown(poolLen + b)
            System.arraycopy(pool, cFrom, pool, poolLen, b)
            poolLen += b
            r1[before] = poolLen
            return
        }
        // Not next to it: both copied to the pool's end with as much room again for the runs to come.
        val a = r1[before] - r0[before]
        val b = cTo - cFrom
        val keep = 2 * (a + b)
        pool = pool.grown(poolLen + keep)
        System.arraycopy(pool, r0[before], pool, poolLen, a)
        System.arraycopy(pool, cFrom, pool, poolLen + a, b)
        r0[before] = poolLen
        r1[before] = poolLen + a + b
        room[before] = poolLen + keep
        poolLen += keep
        return
    }
    val t = newNode(TEXT)
    r0[t] = cFrom
    r1[t] = cTo
    insertNode(t)
}

internal fun HtmlParser.append(parent: Int, node: Int) {
    val before = lastOf[parent]
    parentOf[node] = parent
    prevOf[node] = before
    nextOf[node] = 0
    if (before == 0) firstOf[parent] = node else nextOf[before] = node
    lastOf[parent] = node
}

private fun HtmlParser.insertBefore(parent: Int, node: Int, ref: Int) {
    val p = prevOf[ref]
    parentOf[node] = parent
    prevOf[node] = p
    nextOf[node] = ref
    prevOf[ref] = node
    if (p == 0) firstOf[parent] = node else nextOf[p] = node
}

internal fun HtmlParser.detach(node: Int) {
    val parent = parentOf[node]
    if (parent < 0) return
    val p = prevOf[node]
    val n = nextOf[node]
    if (p == 0) firstOf[parent] = n else nextOf[p] = n
    if (n == 0) lastOf[parent] = p else prevOf[n] = p
    parentOf[node] = -1; prevOf[node] = 0; nextOf[node] = 0
}

/** Writes the tree into a [Dom], node by node in document order, so node numbers rise as the text goes. */
internal fun HtmlParser.emit(): Dom {
    val dom = Dom(names, maxOf(64, count))
    val at = dom.reserve(poolLen)
    System.arraycopy(pool, 0, dom.chars, at, poolLen)
    dom.charCount = at + poolLen
    noted.into(dom)
    // Each node's element in the Dom and its depth: moved nodes may stand deeper, so the nesting limit is kept here too.
    val mapped = IntArray(count)
    val level = IntArray(count)
    var node = firstOf[0]
    while (node != 0) {
        val up = mapped[parentOf[node]]
        var descend = false
        if (kind[node] == ELEMENT) {
            val e = dom.element(up, tagOf[node])
            for (a in r0[node] until r1[node]) dom.attribute(e, an[a], at + av0[a], at + av1[a])
            val d = level[parentOf[node]] + 1
            if (d <= Limits.NESTING) { mapped[node] = e; level[node] = d } else { mapped[node] = up; level[node] = d - 1 }
            descend = firstOf[node] != 0
        } else if (kind[node] == TEXT && r1[node] > r0[node]) {
            dom.text(up, at + r0[node], at + r1[node])
        }
        if (descend) { node = firstOf[node]; continue }
        while (node != 0 && nextOf[node] == 0) node = parentOf[node]
        if (node != 0) node = nextOf[node]
    }
    return dom
}
