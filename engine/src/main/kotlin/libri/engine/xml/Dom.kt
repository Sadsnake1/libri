package libri.engine.xml

import libri.engine.util.Interner
import libri.engine.util.grown

/**
 * A parsed chapter as flat arrays: a node is a number, node 0 the document. Names, class names and ids are numbers from
 * the book's [Interner]; text and attribute values sit decoded in one char pool. Every text node is kept, white space
 * only ones too: a saved place counts them.
 */
class Dom(@JvmField val names: Interner, capacity: Int = 256) {
    @JvmField var size = 1

    /** ELEMENT or TEXT for each node. */
    @JvmField var kind = ByteArray(capacity)
    @JvmField var parent = IntArray(capacity)
    @JvmField var first = IntArray(capacity)
    @JvmField var last = IntArray(capacity)
    @JvmField var next = IntArray(capacity)
    @JvmField var prev = IntArray(capacity)

    /** An element's name number; unused for text. */
    @JvmField var tag = IntArray(capacity)

    /** A text node's chars are chars[a0, a1); an element's attributes are attributes a0 until a1. */
    @JvmField var a0 = IntArray(capacity)
    @JvmField var a1 = IntArray(capacity)

    /** An element's id attribute as a number, -1 when it has none. */
    @JvmField var idOf = IntArray(capacity)

    /** An element's class names are classes[c0, c1). */
    @JvmField var c0 = IntArray(capacity)
    @JvmField var c1 = IntArray(capacity)

    /** The steps the selector being matched has taken on this tree's element (Selector counts them). */
    @JvmField var steps = 0

    @JvmField var chars = CharArray(capacity * 16)
    @JvmField var charCount = 0
    @JvmField var attrName = IntArray(32)
    @JvmField var attrV0 = IntArray(32)
    @JvmField var attrV1 = IntArray(32)
    @JvmField var attrCount = 0
    @JvmField var classes = IntArray(32)
    @JvmField var classCount = 0

    /**
     * Noted by the parser as it decodes the text, so no later pass need read it all again: the no-break spaces put in the
     * pool (attribute values' too, so never fewer than the text holds), and whether a right-to-left letter may be among
     * its chars. A tree no parser made reads "not counted" (-1) and "may be": every later look still runs on it.
     */
    @JvmField var noBreaks = -1
    @JvmField var mayHoldRtl = true

    init {
        kind[0] = ELEMENT
        tag[0] = Name.DOCUMENT
        idOf[0] = -1
    }

    fun isElement(node: Int): Boolean = kind[node] == ELEMENT
    fun isText(node: Int): Boolean = kind[node] == TEXT

    /** Adds an element as the last child of `parentNode`; its attributes are added next with [attribute]. */
    fun element(parentNode: Int, name: Int): Int {
        val node = add(parentNode, ELEMENT)
        tag[node] = name
        a0[node] = attrCount
        a1[node] = attrCount
        c0[node] = classCount
        c1[node] = classCount
        idOf[node] = -1
        return node
    }

    /** Adds a text node holding chars[start, end) of the pool as the last child of `parentNode`. */
    fun text(parentNode: Int, start: Int, end: Int): Int {
        val node = add(parentNode, TEXT)
        a0[node] = start
        a1[node] = end
        return node
    }

    /** Adds an attribute to the element added last; its value is chars[v0, v1) of the pool. */
    fun attribute(node: Int, name: Int, v0: Int, v1: Int) {
        attrName = attrName.grown(attrCount + 1)
        attrV0 = attrV0.grown(attrCount + 1)
        attrV1 = attrV1.grown(attrCount + 1)
        attrName[attrCount] = name
        attrV0[attrCount] = v0
        attrV1[attrCount] = v1
        attrCount++
        a1[node] = attrCount
        when (name) {
            Name.ID -> idOf[node] = names.intern(chars, v0, v1)
            Name.CLASS -> {
                var i = v0
                while (i < v1) {
                    while (i < v1 && chars[i] <= ' ') i++
                    val from = i
                    while (i < v1 && chars[i] > ' ') i++
                    if (i > from) {
                        classes = classes.grown(classCount + 1)
                        classes[classCount++] = names.intern(chars, from, i)
                    }
                }
                c1[node] = classCount
            }
        }
    }

    /** Room for `count` more chars in the pool; returns where they start. The caller writes them and adds to [charCount]. */
    fun reserve(count: Int): Int {
        chars = chars.grown(charCount + count)
        return charCount
    }

    /** The index of the element's attribute `name`, or -1. Its value is chars[attrV0[i], attrV1[i]). */
    fun attr(node: Int, name: Int): Int {
        for (i in a0[node] until a1[node]) if (attrName[i] == name) return i
        return -1
    }

    fun attrText(node: Int, name: Int): String? {
        val i = attr(node, name)
        return if (i < 0) null else String(chars, attrV0[i], attrV1[i] - attrV0[i])
    }

    fun hasClass(node: Int, name: Int): Boolean {
        for (i in c0[node] until c1[node]) if (classes[i] == name) return true
        return false
    }

    /** The first child element named `name`, or -1. */
    fun child(node: Int, name: Int): Int {
        var c = first[node]
        while (c != 0) {
            if (kind[c] == ELEMENT && tag[c] == name) return c
            c = next[c]
        }
        return -1
    }

    /** The first element whose id is `id`, or -1. */
    fun elementWithId(id: String): Int {
        val number = names.find(id)
        if (number < 0) return -1
        for (node in 1 until size) if (kind[node] == ELEMENT && idOf[node] == number) return node
        return -1
    }

    /** The element before `node` among its siblings, or 0. */
    fun prevElement(node: Int): Int {
        var p = prev[node]
        while (p != 0 && kind[p] != ELEMENT) p = prev[p]
        return p
    }

    /** All the text under `node`, in order. */
    fun textOf(node: Int): String {
        val out = StringBuilder()
        collectText(node, out)
        return out.toString()
    }

    /** [textOf] for a title: a space where a line ends inside it (a `<br>`, a paragraph of a title of several). */
    fun titleOf(node: Int): String = StringBuilder().also { collectTitle(node, it) }.toString()

    private fun collectTitle(node: Int, out: StringBuilder) {
        if (kind[node] == TEXT) { out.append(chars, a0[node], a1[node] - a0[node]); return }
        val ends = tag[node] == Name.BR || tag[node] == Name.P || tag[node] == Name.DIV || tag[node] in Name.H1..Name.H6
        if (ends) out.append(' ')
        var c = first[node]
        while (c != 0) { collectTitle(c, out); c = next[c] }
        if (ends) out.append(' ')
    }

    private fun collectText(node: Int, out: StringBuilder) {
        if (kind[node] == TEXT) {
            out.append(chars, a0[node], a1[node] - a0[node])
            return
        }
        var c = first[node]
        while (c != 0) {
            collectText(c, out)
            c = next[c]
        }
    }

    private fun add(parentNode: Int, nodeKind: Byte): Int {
        val node = size
        if (node == kind.size) grow()
        size = node + 1
        kind[node] = nodeKind
        parent[node] = parentNode
        first[node] = 0
        last[node] = 0
        next[node] = 0
        val before = last[parentNode]
        prev[node] = before
        if (before == 0) first[parentNode] = node else next[before] = node
        last[parentNode] = node
        return node
    }

    private fun grow() {
        val n = kind.size * 2
        kind = kind.copyOf(n); parent = parent.copyOf(n); first = first.copyOf(n); last = last.copyOf(n)
        next = next.copyOf(n); prev = prev.copyOf(n); tag = tag.copyOf(n); a0 = a0.copyOf(n); a1 = a1.copyOf(n)
        idOf = idOf.copyOf(n); c0 = c0.copyOf(n); c1 = c1.copyOf(n)
    }

    companion object {
        const val ELEMENT: Byte = 0
        const val TEXT: Byte = 1
    }
}
