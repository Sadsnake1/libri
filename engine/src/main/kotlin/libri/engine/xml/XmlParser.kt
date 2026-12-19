package libri.engine.xml

import libri.engine.io.Limits
import libri.engine.util.Interner
import libri.engine.util.grown

/**
 * Reads XML (a chapter, a package file, FB2) into a [Dom] in one pass over the chars.
 *
 * It never gives up: a file that is not well-formed still yields a tree, and [wellFormed] says so; such a chapter is
 * then parsed with [HtmlParser], as the old app's browser read it, so saved places count the same nodes. No DTD is
 * fetched or expanded. An element opened more than [Limits.NESTING] deep holds nothing: what it held follows it.
 */
class XmlParser(private val names: Interner) {
    /** False once anything broke XML's rules. [error] has the first reason. */
    var wellFormed = true
        private set
    var error: String? = null
        private set

    /** Whether the DOCTYPE named one of the XHTML public ids, which makes the HTML entity names legal in it. */
    var xhtmlDoctype = false
        private set

    private val noted = Noted()

    fun parse(s: CharArray, length: Int): Dom {
        wellFormed = true
        error = null
        xhtmlDoctype = false
        noted.clear()
        val dom = Dom(names, maxOf(64, length / 20))
        var cur = 0
        // How deep cur stands, and how many elements opened past Limits.NESTING still await their end tags.
        var depth = 0
        var over = 0
        var i = if (length > 0 && s[0] == '﻿') 1 else 0
        while (i < length) {
            var lt = i
            while (lt < length && s[lt] != '<') lt++
            if (lt > i) text(dom, cur, s, i, lt)
            if (lt >= length) break
            i = lt
            if (i + 1 >= length) { bad("the file ends inside a tag"); break }
            val c = s[i + 1]
            if (c == '/') {
                var e = i + 2
                while (e < length && s[e] != '>' && s[e] > ' ') e++
                val name = internLower(s, i + 2, e)
                while (e < length && s[e] != '>') e++
                if (over > 0) {
                    if (overNames[--over] != name) bad("tags closed out of order")
                } else {
                    var p = cur
                    var up = 0
                    while (p != 0 && dom.tag[p] != name) { p = dom.parent[p]; up++ }
                    if (p == 0) bad("an end tag with no start tag")
                    else {
                        if (p != cur) bad("tags closed out of order")
                        cur = dom.parent[p]
                        depth -= up + 1
                    }
                }
                i = e + 1
            } else if (c == '!') {
                i = when {
                    startsWith(s, i, length, "<!--") -> skipPast(s, i + 4, length, "-->")
                    startsWith(s, i, length, "<![CDATA[") -> {
                        val end = indexOf(s, i + 9, length, "]]>")
                        val to = if (end < 0) length else end
                        if (cur == 0) bad("text outside the root element")
                        else {
                            val at = dom.reserve(to - (i + 9))
                            System.arraycopy(s, i + 9, dom.chars, at, to - (i + 9))
                            for (k in i + 9 until to) if (s[k].code >= Noted.FROM) noted.note(s[k])
                            dom.charCount += to - (i + 9)
                            dom.text(cur, at, dom.charCount)
                        }
                        if (end < 0) length else end + 3
                    }
                    else -> doctype(s, i, length)
                }
            } else if (c == '?') {
                i = skipPast(s, i + 2, length, "?>")
            } else {
                var e = i + 1
                while (e < length && s[e] > ' ' && s[e] != '>' && s[e] != '/') e++
                if (e == i + 1) { bad("a stray <"); text(dom, cur, s, i, i + 1); i++; continue }
                val node = dom.element(cur, internLower(s, i + 1, e))
                i = attributes(dom, node, s, e, length)
                if (i < length && s[i] == '/') {
                    i++
                    while (i < length && s[i] != '>') i++
                } else if (depth < Limits.NESTING) {
                    cur = node
                    depth++
                } else {
                    overNames = overNames.grown(over + 1)
                    overNames[over++] = dom.tag[node]
                }
                i++
            }
        }
        if (cur != 0 || over > 0) bad("an element was never closed")
        noted.into(dom)
        return dom
    }

    private var overNames = IntArray(8)

    /** Reads attributes from `from` up to the tag's `>` or `/`; returns the index of that char. */
    private fun attributes(dom: Dom, node: Int, s: CharArray, from: Int, length: Int): Int {
        var i = from
        while (i < length) {
            while (i < length && s[i] <= ' ') i++
            if (i >= length || s[i] == '>' || s[i] == '/') return i
            val nameStart = i
            while (i < length && s[i] > ' ' && s[i] != '=' && s[i] != '>' && s[i] != '/') i++
            val name = internLower(s, nameStart, i)
            while (i < length && s[i] <= ' ') i++
            if (i >= length || s[i] != '=') { bad("an attribute with no value"); dom.attribute(node, name, dom.charCount, dom.charCount); continue }
            i++
            while (i < length && s[i] <= ' ') i++
            if (i >= length) break
            val quote = s[i]
            val valueStart: Int
            val valueEnd: Int
            if (quote == '"' || quote == '\'') {
                valueStart = i + 1
                var e = valueStart
                while (e < length && s[e] != quote) e++
                valueEnd = e
                i = if (e < length) e + 1 else e
            } else {
                bad("an attribute value without quotes")
                valueStart = i
                while (i < length && s[i] > ' ' && s[i] != '>') i++
                valueEnd = i
            }
            val v0 = dom.charCount
            decode(dom, s, valueStart, valueEnd)
            dom.attribute(node, name, v0, dom.charCount)
        }
        return i
    }

    private fun text(dom: Dom, cur: Int, s: CharArray, start: Int, end: Int) {
        if (cur == 0) {
            for (k in start until end) if (s[k] > ' ') { bad("text outside the root element"); break }
            return
        }
        val v0 = dom.charCount
        decode(dom, s, start, end)
        dom.text(cur, v0, dom.charCount)
    }

    /** Copies s[start, end) into the pool with character references turned into their characters. */
    private fun decode(dom: Dom, s: CharArray, start: Int, end: Int) {
        var at = dom.reserve(end - start + 2)
        var out = dom.chars
        var i = start
        while (i < end) {
            val c = s[i]
            if (c != '&') { out[at++] = c; i++; if (c.code >= Noted.FROM) noted.note(c); continue }
            var semi = i + 1
            while (semi < end && semi - i <= 32 && s[semi] != ';') semi++
            var cp = -1
            if (semi < end && s[semi] == ';' && semi > i + 1) {
                if (s[i + 1] == '#') {
                    cp = number(s, i + 2, semi)
                } else {
                    cp = Entities.named(s, i + 1, semi)
                    if (cp >= 0 && !xhtmlDoctype && !Entities.isXml(s, i + 1, semi)) bad("an HTML entity in XML")
                }
            }
            if (cp < 0) { bad("a stray &"); out[at++] = c; i++; continue }
            if (cp >= 0x10000) {
                out[at++] = Character.highSurrogate(cp)
                out[at++] = Character.lowSurrogate(cp)
                noted.note(Character.highSurrogate(cp))
            } else {
                out[at++] = cp.toChar()
                if (cp >= Noted.FROM) noted.note(cp.toChar())
            }
            i = semi + 1
        }
        dom.charCount = at
    }

    private fun number(s: CharArray, start: Int, end: Int): Int {
        var i = start
        val hex = i < end && (s[i] == 'x' || s[i] == 'X')
        if (hex) i++
        if (i >= end) return -1
        var v = 0
        while (i < end) {
            val d = Character.digit(s[i], if (hex) 16 else 10)
            if (d < 0 || v > 0x10FFFF) return -1
            v = v * (if (hex) 16 else 10) + d
            i++
        }
        return if (v == 0 || v > 0x10FFFF || (v in 0xD800..0xDFFF)) 0xFFFD else v
    }

    /** Skips `<!DOCTYPE ...>` with any internal subset; notes an XHTML public id. Returns the index after it. */
    private fun doctype(s: CharArray, from: Int, length: Int): Int {
        var i = from
        var depth = 0
        while (i < length) {
            val c = s[i]
            if (c == '[') depth++
            else if (c == ']') depth--
            else if (c == '>' && depth <= 0) break
            i++
        }
        // One that never closes takes the whole chapter: not well formed, so the chapter is read as HTML, keeping its words.
        if (i >= length) bad("a DOCTYPE that never closes")
        if (indexOf(s, from, minOf(i, length), "//DTD XHTML") >= 0) xhtmlDoctype = true
        return i + 1
    }

    /** Names are folded to lower case as they are interned: HTML's names do not care about case. */
    private fun internLower(s: CharArray, start: Int, end: Int): Int {
        for (i in start until end) {
            val c = s[i]
            if (c in 'A'..'Z') s[i] = c + 32
        }
        return names.intern(s, start, end)
    }

    private fun bad(reason: String) {
        if (wellFormed) error = reason
        wellFormed = false
    }

    private fun startsWith(s: CharArray, at: Int, length: Int, what: String): Boolean {
        if (at + what.length > length) return false
        for (k in what.indices) if (s[at + k] != what[k]) return false
        return true
    }

    private fun indexOf(s: CharArray, from: Int, length: Int, what: String): Int {
        var i = from
        while (i + what.length <= length) {
            if (startsWith(s, i, length, what)) return i
            i++
        }
        return -1
    }

    private fun skipPast(s: CharArray, from: Int, length: Int, what: String): Int {
        val at = indexOf(s, from, length, what)
        if (at < 0) { bad("something was never closed"); return length }
        return at + what.length
    }
}
