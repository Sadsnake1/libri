package libri.app.platform

import android.content.res.AssetManager
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.graphics.text.TextRunShaper
import android.os.Build
import libri.engine.text.FaceMetrics
import libri.engine.text.FontTables
import libri.engine.text.Fonts
import libri.engine.text.GlyphBuffer
import libri.engine.text.Shaper
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32

/**
 * The phone's text shaper and fonts, as the engine sees them. **Two kinds of face share one run of numbers.** The
 * engine asks for a face by family, weight and slant and gets a number for a Typeface; but a glyph id means something
 * only in its own font file, and a Typeface is a chain of files (the font, then the phone's fallbacks). So each glyph's
 * file (PositionedGlyphs.getFont), with the phone's fake bold or slant, gets a drawing-face number of its own, which the
 * engine carries with the glyph to the pen to [draw] with. Shaping is a word at a time on a Paint of text size [EM], so
 * positions divide into em exactly. A char's advance comes from the glyphs' positions where a word shapes one glyph to a
 * char, else from Paint.getTextRunAdvances. [shape] and [metrics] run on several threads at once, each with its own
 * Paint and buffers; the face tables are under one lock. [draw] runs on the main thread.
 */
class AndroidText : Fonts, Shaper {
    /** What the pen needs to draw glyphs of one face. */
    class Draw(@JvmField val font: Font, @JvmField val fakeBold: Boolean, @JvmField val fakeItalic: Boolean, @JvmField val heavier: Float = 0f)

    private class Shipped(val weight: Int, val italic: Boolean, val face: Int)
    private data class DrawKey(val font: Font, val fakeBold: Boolean, val fakeItalic: Boolean, val heavier: Float)
    /** A drawing face by the asking face, the font's file (Font.getSourceIdentifier), its index in a collection and the fakes. */
    private data class FontKey(val face: Int, val source: Int, val ttc: Int, val fakeBold: Boolean, val fakeItalic: Boolean)
    private val drawByKey = ConcurrentHashMap<FontKey, Int>()

    private val typefaces = ArrayList<Typeface?>()
    private val drawOf = HashMap<DrawKey, Int>()
    private val shipped = HashMap<String, ArrayList<Shipped>>()
    /** The app's own variable fonts, by family: their files in the order a letter is looked for, upright and italic. */
    private val variable = HashMap<String, Pair<List<String>, List<String>>>()
    /** The weights each variable font's own axis reaches. */
    private val axes = HashMap<String, IntRange>()
    /** The variable fonts with no italic files: their upright is handed out for italic, and the phone slants it. */
    private val uprightOnly = HashSet<String>()
    /**
     * Faces asked for heavier than their font goes (past a variable font's axis, or between a static font's files): how
     * much heavier their glyphs are drawn, as a stroke in em (Draw.heavier). Written on the reading thread only.
     */
    private val heavierOf = HashMap<Int, Float>()
    private var assets: AssetManager? = null
    /** The app's own fonts made of one file per weight and slant (Libron): the files, their weights and slants. */
    private val statics = HashMap<String, List<Triple<String, Int, Boolean>>>()
    private val system = HashMap<String, Int>()
    /** Guards the face tables only, so the slow part, Android's shaping, runs side by side ([parallel]). */
    private val lock = Any()
    private class Tools {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = EM }
        /** The font features the paint shapes with now (a small capitals face's). */
        var feature: String? = null
        // The face the paint is set to now, and what goes with it: the next word in the same face needs no lock.
        var face = -1
        var heavier = 0f
        // The drawing face of the last font a glyph came from, by the asking face and the font's file: the phone hands
        // back a new Font object for nearly every glyph, and Font.equals can compare the fonts' whole files.
        var lastFace = -1
        var lastSource = 0
        var lastTtc = 0
        var lastBold = false
        var lastItalic = false
        var lastDrawn = -1
        val measured = Paint.FontMetrics()
        val bounds = Rect()
        var advances = FloatArray(64)
        /** A run's glyphs' x as read once from the phone, for their advances. */
        var xs = FloatArray(64)
    }
    private val tools = ThreadLocal.withInitial { Tools() }

    override val parallel: Boolean get() = true

    /** Read by the main thread while the reading thread adds to it, so it is replaced, never changed in place. */
    @Volatile private var draws = arrayOfNulls<Draw>(64)

    /** A font a book carries, as loaded once: its bytes (length and two sums) and the weight and slant it was declared at. */
    private data class Loaded(val size: Int, val crc: Long, val hash: Int, val weight: Int, val italic: Boolean)
    private val loaded = HashMap<Loaded, Int>()

    /** What one of the app's own font files says of itself (FontTables), read once: its own small capitals, its optical sizes. */
    private class Facts(val smallCaps: Boolean, val opsz: FloatArray?)
    private val facts = HashMap<String, Facts>()
    /** Where a face of the app's own variable fonts was made from, to make it again at an optical size. */
    private class Made(val name: String, val files: List<String>, val weight: Int, val italic: Boolean)
    private val madeFrom = HashMap<Int, Made>()
    /** The file a face of the app's own static fonts (Libron, Readerly) was made from. */
    private val staticFile = HashMap<Int, String>()
    /** Books' fonts that have small capitals of their own. */
    private val ownCaps = HashSet<Int>()
    /** Each face's small capitals face once asked ([smallCaps]); -1 for none. */
    private val capsOf = HashMap<Int, Int>()
    /** The font features a face shapes with: "'smcp'" for a small capitals face; none for the rest. */
    private val features = HashMap<Int, String>()

    /** An app font file's facts; nothing when it cannot be read. Under [lock]. */
    private fun factsOf(path: String): Facts = facts.getOrPut(path) {
        val bytes = try { assets?.open(path)?.use { it.readBytes() } } catch (e: Exception) { null }
        if (bytes == null) Facts(false, null) else Facts(FontTables.hasFeature(bytes, "smcp"), FontTables.axis(bytes, "opsz"))
    }

    /**
     * The face's own small capitals (OpenType `smcp`): the same font shaped with the feature on, when the font lists it;
     * -1 for the rest, whose small capitals the engine makes.
     */
    override fun smallCaps(face: Int): Int = synchronized(lock) {
        capsOf[face]?.let { return it }
        val own = face in ownCaps || madeFrom[face]?.let { factsOf(it.files[0]).smallCaps } == true ||
            staticFile[face]?.let { factsOf(it).smallCaps } == true
        val typeface = typefaces.getOrNull(face)
        val caps = if (own && typeface != null) {
            val f = add(typeface)
            features[f] = "'smcp'"
            heavierOf[face]?.let { heavierOf[f] = it }
            f
        } else -1
        capsOf[face] = caps
        caps
    }

    /** A face of the app's own variable fonts at an optical size, when its font has that axis (Literata); else the face itself. */
    override fun opticalSize(face: Int, opsz: Float): Int = synchronized(lock) {
        val m = madeFrom[face] ?: return face
        val axis = factsOf(m.files[0]).opsz ?: return face
        val o = opsz.coerceIn(axis[0], axis[2])
        if (o == axis[1]) return face
        val sized = variableFace(m.name, m.files, m.weight, m.italic, o)
        if (sized < 0) face else sized
    }

    /**
     * A book's own font, loaded once for the process: each loading keeps a Typeface and its direct buffer for good, so
     * loading at every opening would grow the memory outside the heap.
     */
    override fun load(bytes: ByteArray, weight: Int, italic: Boolean): Int = synchronized(lock) {
        val key = Loaded(bytes.size, CRC32().apply { update(bytes) }.value, bytes.contentHashCode(), weight, italic)
        loaded[key] ?: loadFont(bytes, weight, italic).also { if (it >= 0) loaded[key] = it }
    }

    private fun loadFont(bytes: ByteArray, weight: Int, italic: Boolean): Int = try {
        // Font.Builder wants a direct buffer.
        val buffer = ByteBuffer.allocateDirect(bytes.size)
        buffer.put(bytes)
        buffer.rewind()
        val slant = if (italic) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT
        val builder = Font.Builder(buffer).setWeight(weight).setSlant(slant)
        // A variable font drawn at the weight it was declared at (a range declares it at normal and at bold); the
        // style's weight alone does not move its axis.
        FontTables.axis(bytes, "wght")?.let { (lo, _, hi) -> builder.setFontVariationSettings("'wght' ${weight.toFloat().coerceIn(lo, hi)}") }
        val font = builder.build()
        val typeface = Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build()).setStyle(FontStyle(weight, slant)).setSystemFallback("serif").build()
        add(typeface).also { if (FontTables.hasFeature(bytes, "smcp")) ownCaps.add(it) }
    } catch (e: Exception) {
        -1 // not a font the phone reads (WOFF2, a damaged file): the engine falls back to the reader's font
    }

    override fun named(family: String, weight: Int, italic: Boolean): Int = synchronized(lock) { namedFace(family, weight, italic) }

    private fun namedFace(family: String, weight: Int, italic: Boolean): Int {
        val name = family.lowercase()
        variable[name]?.let { (upright, slanted) -> return variableFace(name, if (italic) slanted else upright, weight, italic) }
        statics[name]?.let { files -> return staticFace(files, weight, italic) }
        folder[name]?.let { faces -> return folderFace(name, faces, weight, italic) }
        shipped[name]?.let { faces ->
            // The nearest of the files shipped under this name: the right slant first, then the closest weight.
            var best = faces[0]
            for (f in faces) {
                val better = (f.italic == italic && best.italic != italic) || (f.italic == best.italic && Math.abs(f.weight - weight) < Math.abs(best.weight - weight))
                if (better) best = f
            }
            return best.face
        }
        // The phone's own families. Any other name is unknown: -1 lets the engine try the next name in the book's list.
        if (name != "serif" && name != "sans-serif" && name != "monospace") return -1
        val key = "$name|$weight|$italic"
        system[key]?.let { return it }
        val face = add(Typeface.create(Typeface.create(name, Typeface.NORMAL), weight.coerceIn(1, 1000), italic))
        system[key] = face
        return face
    }

    /** Adds a font the app ships (assets/fonts) or one from the reader's fonts folder under a family name. False when the phone cannot read it. */
    fun declare(family: String, bytes: ByteArray, weight: Int, italic: Boolean): Boolean = synchronized(lock) {
        val face = loadFont(bytes, weight, italic)
        if (face < 0) return@synchronized false
        shipped.getOrPut(family.lowercase()) { ArrayList() }.add(Shipped(weight, italic, face))
        true
    }

    /**
     * A variable font the app ships in assets: `upright` and `italic` are its files, in the order a letter is looked for.
     * A face is made for each weight asked, the first time.
     */
    fun declareAssets(assets: AssetManager, family: String, upright: List<String>, italic: List<String>, weights: IntRange = 100..900) = synchronized(lock) {
        this.assets = assets
        variable[family.lowercase()] = Pair(upright, italic.ifEmpty { upright })
        axes[family.lowercase()] = weights
        if (italic.isEmpty()) uprightOnly.add(family.lowercase()) else uprightOnly.remove(family.lowercase())
    }

    /** A font the app ships as one file per weight and slant: `files` holds each file's path, weight and slant. */
    fun declareStaticAssets(assets: AssetManager, family: String, files: List<Triple<String, Int, Boolean>>) = synchronized(lock) {
        this.assets = assets
        statics[family.lowercase()] = files
    }

    /** One file of a family from the reader's fonts folder: a plain font's bytes (direct), its weight (null: a variable font) and slant. */
    class FolderFace(val bytes: ByteBuffer, val weight: Int?, val italic: Boolean)

    /** The fonts folder's families declared so far, by name in lower case. Reading thread. */
    private val folder = HashMap<String, List<FolderFace>>()

    /**
     * A family from the reader's fonts folder, under `family`. Faces the phone cannot read are left out; false when none
     * is left. A face is made for each weight asked, as for the shipped fonts. Reading thread.
     */
    fun declareFolder(family: String, faces: List<FolderFace>): Boolean {
        val readable = faces.filter { f ->
            try {
                Font.Builder(f.bytes.duplicate()).setWeight(f.weight ?: 400).build()
                true
            } catch (e: Exception) {
                false
            }
        }
        if (readable.isEmpty()) return false
        val name = family.lowercase()
        synchronized(lock) {
            folder[name] = readable
            // Faces made from an earlier folder's files of the same name are not handed out again.
            system.keys.removeAll { it.startsWith("folder|$name|") }
        }
        return true
    }

    /** The nearest of a folder family's files (the right slant first; a variable one, else the heaviest not heavier than asked), made into a face once. */
    private fun folderFace(name: String, faces: List<FolderFace>, weight: Int, italic: Boolean): Int {
        val asked = weight.coerceIn(100, 900)
        val key = "folder|$name|$asked|$italic"
        system[key]?.let { return it }
        val slanted = faces.filter { it.italic == italic }.ifEmpty { faces }
        val best = slanted.firstOrNull { it.weight == null }
            ?: slanted.filter { it.weight!! <= asked }.maxByOrNull { it.weight!! }
            ?: slanted.minByOrNull { it.weight!! }!!
        val w = best.weight ?: asked
        val slant = if (best.italic) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT
        val typeface = try {
            val builder = Font.Builder(best.bytes.duplicate()).setWeight(w).setSlant(slant)
            if (best.weight == null) builder.setFontVariationSettings("'wght' $w")
            // The style asks the slant wanted, so an upright file is slanted for an italic; weight is the file's, drawn heavier below.
            Typeface.CustomFallbackBuilder(FontFamily.Builder(builder.build()).build()).setSystemFallback("serif").setStyle(FontStyle(w, asked(italic))).build()
        } catch (e: Exception) {
            return -1
        }
        val face = add(typeface)
        if (asked > w) heavierOf[face] = (asked - w) * HEAVIER_PER_WEIGHT
        system[key] = face
        return face
    }

    /** The nearest of a static font's files, made into a face once. */
    private fun staticFace(files: List<Triple<String, Int, Boolean>>, weight: Int, italic: Boolean): Int {
        // The right slant first; then the heaviest file not heavier than asked (else the lightest), drawn heavier by the rest.
        val slanted = files.filter { it.third == italic }.ifEmpty { files }
        val best = slanted.filter { it.second <= weight }.maxByOrNull { it.second } ?: slanted.minByOrNull { it.second }!!
        val key = "file|" + best.first + "|" + weight + "|" + italic
        system[key]?.let { return it }
        val a = assets ?: return -1
        val slant = if (best.third) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT
        val typeface = try {
            val font = Font.Builder(a, best.first).setWeight(best.second).setSlant(slant).build()
            // An italic asked of a family with no italic file is slanted, not set upright.
            Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build()).setSystemFallback("serif").setStyle(FontStyle(best.second, asked(italic))).build()
        } catch (e: Exception) {
            return -1
        }
        val face = add(typeface)
        if (weight > best.second) heavierOf[face] = (weight - best.second) * HEAVIER_PER_WEIGHT
        staticFile[face] = best.first
        system[key] = face
        return face
    }

    /** A face of one of the app's own variable fonts at a weight, and at an optical size when `opsz` is a number. */
    private fun variableFace(name: String, files: List<String>, weight: Int, italic: Boolean, opsz: Float = Float.NaN): Int {
        val asked = weight.coerceIn(100, 900)
        val w = asked.coerceIn(axes[name] ?: 100..900)
        val sized = !opsz.isNaN()
        val key = "$name|$asked|$italic" + (if (sized) "|$opsz" else "")
        val settings = "'wght' $w" + (if (sized) ", 'opsz' $opsz" else "")
        system[key]?.let { return it }
        return makeVariableFace(name, files, weight, italic, asked, w, key, settings)
    }

    private fun makeVariableFace(name: String, files: List<String>, weight: Int, italic: Boolean, asked: Int, w: Int, key: String, settings: String): Int {
        val a = assets ?: return -1
        val slant = if (italic) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT
        // An upright file stays upright to the phone, so an italic asked of it is slanted (its fakery) rather than set straight.
        val fileSlant = if (name in uprightOnly) FontStyle.FONT_SLANT_UPRIGHT else slant
        var builder: Typeface.CustomFallbackBuilder? = null
        for (path in files) {
            val family = try {
                FontFamily.Builder(Font.Builder(a, path).setFontVariationSettings(settings).setWeight(w).setSlant(fileSlant).build()).build()
            } catch (e: Exception) {
                continue
            }
            builder = builder?.apply { addCustomFallback(family) } ?: Typeface.CustomFallbackBuilder(family)
        }
        val typeface = builder?.setSystemFallback("serif")?.setStyle(FontStyle(w, slant))?.build() ?: return -1
        val face = add(typeface)
        if (asked > w) heavierOf[face] = (asked - w) * HEAVIER_PER_WEIGHT
        madeFrom[face] = Made(name, files, weight, italic)
        system[key] = face
        return face
    }

    override fun metrics(face: Int, into: FaceMetrics) {
        val k = tools.get()
        val paint = k.paint
        val measured = k.measured
        val bounds = k.bounds
        paint.typeface = synchronized(lock) { typefaces[face] }
        paint.getFontMetrics(measured)
        into.ascent = -measured.ascent / EM
        into.descent = measured.descent / EM
        into.lineGap = measured.leading / EM
        paint.getTextBounds("x", 0, 1, bounds)
        into.xHeight = -bounds.top / EM
        paint.getTextBounds("H", 0, 1, bounds)
        into.capHeight = -bounds.top / EM
    }

    override fun shape(face: Int, text: CharArray, start: Int, end: Int, rtl: Boolean, out: GlyphBuffer): Float {
        val count = end - start
        val k = tools.get()
        val paint = k.paint
        if (k.face != face) {
            val feature: String?
            synchronized(lock) {
                paint.typeface = typefaces[face]
                k.heavier = heavierOf[face] ?: 0f
                feature = features[face]
            }
            if (k.feature != feature) { paint.fontFeatureSettings = feature; k.feature = feature }
            k.face = face
        }
        val heavier = k.heavier
        val askedWeight = if (Build.VERSION.SDK_INT < 35) paint.typeface?.weight ?: 400 else 0
        val askedItalic = if (Build.VERSION.SDK_INT < 35) paint.typeface?.isItalic == true else false
        val glyphs = TextRunShaper.shapeTextRun(text, start, count, start, count, 0f, 0f, rtl, paint)
        val n = glyphs.glyphCount()
        if (k.xs.size < n) k.xs = FloatArray(n * 2)
        // The glyphs of a run mostly come from one font: its drawing face is looked up again only when the font changes.
        for (i in 0 until n) {
            val font = glyphs.getFont(i)
            val bold = if (Build.VERSION.SDK_INT >= 35) glyphs.getFakeBold(i)
                else askedWeight >= 600 && askedWeight - font.style.weight >= 200
            val italic = if (Build.VERSION.SDK_INT >= 35) glyphs.getFakeItalic(i)
                else askedItalic && font.style.slant != FontStyle.FONT_SLANT_ITALIC
            val source = font.sourceIdentifier
            val ttc = font.ttcIndex
            if (face != k.lastFace || source != k.lastSource || ttc != k.lastTtc || bold != k.lastBold || italic != k.lastItalic) {
                // The asking face fixes the instance of its own fonts (their weight and optical size); a fallback font is one
                // instance. So the face, the file and the fakes name the drawing face.
                val key = FontKey(face, source, ttc, bold, italic)
                k.lastDrawn = drawByKey[key] ?: synchronized(lock) { drawFace(font, bold, italic, heavier) }.also { drawByKey[key] = it }
                k.lastFace = face; k.lastSource = source; k.lastTtc = ttc; k.lastBold = bold; k.lastItalic = italic
            }
            val x = glyphs.getGlyphX(i)
            k.xs[i] = x
            out.add(glyphs.getGlyphId(i), x / EM, glyphs.getGlyphY(i) / EM, k.lastDrawn)
        }
        // Each char's advance: in a left-to-right word of one glyph per char (oneToOne), from the glyphs' x read above;
        // other words are shaped a second time for them, which costs about as much as the shaping itself.
        if (!rtl && n == count && oneToOne(text, start, end)) {
            val xs = k.xs
            for (i in 0 until n) {
                val next = if (i + 1 < n) xs[i + 1] else glyphs.advance
                out.advance((next - xs[i]) / EM)
            }
        } else {
            if (k.advances.size < count) k.advances = FloatArray(count * 2)
            paint.getTextRunAdvances(text, start, count, start, count, rtl, k.advances, 0)
            for (i in 0 until count) out.advance(k.advances[i] / EM)
        }
        return glyphs.advance / EM
    }

    /**
     * Whether every char of text[start, end) is of the alphabets whose glyphs stand one to one for their chars in order
     * (below U+0590: Latin, Greek, Cyrillic and their punctuation), none a combining mark, a soft hyphen or a surrogate.
     */
    private fun oneToOne(text: CharArray, start: Int, end: Int): Boolean {
        for (i in start until end) {
            val c = text[i].code
            if (c >= 0x0590 || c in 0x0300..0x036F || c == 0x00AD || c in 0x0483..0x0489) return false
        }
        return true
    }

    /** What to draw a glyph's face with, or null for a number that is not a drawing face. Main thread. */
    fun draw(face: Int): Draw? {
        val all = draws
        return if (face >= 0 && face < all.size) all[face] else null
    }

    /** The slant a face's style asks for: an upright font under an italic style is drawn slanted by the phone. */
    private fun asked(italic: Boolean): Int = if (italic) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT

    private fun add(typeface: Typeface): Int {
        typefaces.add(typeface)
        return typefaces.size - 1
    }

    private fun drawFace(font: Font, fakeBold: Boolean, fakeItalic: Boolean, heavier: Float): Int {
        val key = DrawKey(font, fakeBold, fakeItalic, heavier)
        drawOf[key]?.let { return it }
        // A drawing face takes the next number in the same run as the asking faces; it has no Typeface.
        typefaces.add(null)
        val face = typefaces.size - 1
        var all = draws
        if (face >= all.size) all = all.copyOf(maxOf(face + 1, all.size * 2))
        else all = all.copyOf()
        all[face] = Draw(font, fakeBold, fakeItalic, heavier)
        draws = all
        drawOf[key] = face
        return face
    }

    private companion object {
        const val EM = 1000f
        /** How much heavier a glyph is drawn per unit of weight its font cannot reach, as a stroke in em: 100 units, 0.02 em. */
        const val HEAVIER_PER_WEIGHT = 0.0002f
    }
}
