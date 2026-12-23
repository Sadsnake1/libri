package libri.engine.text

import kotlin.math.abs

/**
 * The fonts one book may use: the ones it brings (`@font-face`), the reader's choice and the platform's own. Turns a CSS
 * family list into a family number once, and a family, weight and slant into a face on first use. A book's font file is
 * read only when a page needs it.
 */
class FontBook(private val platform: Fonts, defaultFamily: String) {
    private class Declared(val weight: Int, val italic: Boolean, val bytes: () -> ByteArray?) { var face = UNTRIED }
    private class Family(val name: String) {
        val declared = ArrayList<Declared>()
        val faces = HashMap<Int, Int>()
    }

    private val families = ArrayList<Family>()
    private val byName = HashMap<String, Int>()
    private val lists = HashMap<String, Int>()
    private val metrics = HashMap<Int, FaceMetrics>()

    /** The family used when a list names nothing known: the reader's reading font, always the app's own. Always family 0. */
    val defaultFamily: Int = ownFamily(defaultFamily)

    /**
     * The reader's chosen family. Where the platform has it, it is the app's font even when the book declares a font of
     * the same name (often a subset, or upright only).
     */
    var readerFamily: String = ""
        set(value) {
            if (value.equals(field, ignoreCase = true)) return
            field = value
            lists.clear()
        }

    /** Declares a face a book brings; `bytes` reads the font file when the face is first needed. */
    fun declare(family: String, weight: Int, italic: Boolean, bytes: () -> ByteArray?) {
        val f = families[familyNamed(family)]
        f.declared.add(Declared(weight, italic, bytes))
        // Found before this one was known: a later chapter's sheet may bring the bold an earlier one did without.
        f.faces.clear()
        lists.clear()
    }

    /** The family for a CSS `font-family` value: the first name a book declared or the platform has, else the default. */
    fun family(list: String): Int = lists.getOrPut(list) {
        for (raw in list.split(',')) {
            val name = raw.trim().trim('"', '\'')
            val key = name.lowercase()
            if (key == readerFamily.lowercase() && platform.named(name, 400, false) >= 0) return@getOrPut ownFamily(name)
            val known = byName[key]
            if (known != null && families[known].declared.isNotEmpty()) return@getOrPut known
            if (key == "serif" || key == "sans-serif" || key == "monospace" || key == "cursive" || key == "fantasy") {
                return@getOrPut if (platform.named(key, 400, false) >= 0) familyNamed(key) else defaultFamily
            }
            if (platform.named(name, 400, false) >= 0) return@getOrPut familyNamed(name)
        }
        defaultFamily
    }

    /** The platform's face for a family at a weight and slant; never -1 (it falls back to the default family, then to face 0). */
    fun face(family: Int, weight: Int, italic: Boolean): Int {
        val f = families[family]
        val key = weight * 2 + (if (italic) 1 else 0)
        f.faces[key]?.let { return it }
        var face = -1
        while (face < 0) {
            val d = nearest(f, weight, italic) ?: break
            if (d.face == UNTRIED) {
                // A WOFF is unpacked to the font inside it; a WOFF2 or a broken file gives nothing.
                val bytes = d.bytes()?.let { Woff.sfnt(it) }
                val loaded = if (bytes == null) -1 else platform.load(bytes, d.weight, d.italic)
                d.face = if (loaded >= 0) loaded else UNREADABLE
            }
            if (d.face >= 0) face = d.face
        }
        if (face < 0) face = platform.named(f.name, weight, italic)
        if (face < 0 && family != defaultFamily) face = face(defaultFamily, weight, italic)
        if (face < 0) face = 0
        f.faces[key] = face
        return face
    }

    /** The declared face closest to what is asked: the right slant first, then the nearest weight; unreadable files are passed over. */
    private fun nearest(f: Family, weight: Int, italic: Boolean): Declared? {
        var best: Declared? = null
        var bestScore = Int.MAX_VALUE
        for (d in f.declared) {
            if (d.face == UNREADABLE) continue
            val score = (if (d.italic == italic) 0 else 10_000) + abs(d.weight - weight)
            if (score < bestScore) { bestScore = score; best = d }
        }
        return best
    }

    fun metrics(face: Int): FaceMetrics = metrics.getOrPut(face) { FaceMetrics().also { platform.metrics(face, it) } }

    /** The face's own small capitals ([Fonts.smallCaps]), asked once per face; -1 when small capitals must be made. */
    fun smallCaps(face: Int): Int {
        if (face >= caps.size) caps = caps.copyOf(maxOf(face + 1, caps.size * 2)).also { it.fill(UNTRIED, caps.size, it.size) }
        if (caps[face] == UNTRIED) caps[face] = platform.smallCaps(face)
        return caps[face]
    }

    private var caps = IntArray(8) { UNTRIED }

    /** The face at an optical size ([Fonts.opticalSize]), asked once per face and size. */
    fun opticalSize(face: Int, opsz: Float): Int = sized.getOrPut((face.toLong() shl 32) or (opsz.toRawBits().toLong() and 0xFFFFFFFFL)) { platform.opticalSize(face, opsz) }

    private val sized = HashMap<Long, Int>()

    private fun familyNamed(name: String): Int = byName.getOrPut(name.lowercase()) {
        families.add(Family(name))
        families.size - 1
    }

    /** The platform's family of that name, apart from any the book declares under it: nothing is declared into it. */
    private fun ownFamily(name: String): Int = byName.getOrPut(OWN + name.lowercase()) {
        families.add(Family(name))
        families.size - 1
    }

    private companion object {
        const val UNTRIED = -2
        const val UNREADABLE = -3
        /** Before a name in byName: the platform's own family, which [declare] never reaches (no CSS name holds this char). */
        const val OWN = "\u0000"
    }
}
