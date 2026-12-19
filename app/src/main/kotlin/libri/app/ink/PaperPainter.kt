package libri.app.ink

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import libri.app.kit.Tokens
import libri.app.platform.Device
import libri.app.shell.CrashLog
import libri.core.reader.AppSettings
import libri.core.reader.Heights
import libri.core.reader.PaperLayer
import libri.core.reader.PaperOptions
import libri.core.reader.PaperTexture
import libri.core.reader.ReadingTheme
import libri.core.reader.TileSpec
import libri.core.reader.isBlackPage
import libri.core.reader.isNearBlack
import libri.core.reader.paperLayers
import libri.core.reader.renderHeight
import libri.core.reader.renderTile
import libri.core.reader.sheetNumbers
import libri.core.reader.themeOf
import libri.core.reader.tileKey
import libri.core.reader.tileScale
import libri.engine.book.Work

/** What sets a paper: the page color, the paper's layers (core paperLayers, top first), and whether the page is dark. */
class PaperParams(val page: Int, val dark: Boolean, val layers: List<PaperLayer>, paper: String = "none") {
    /** What the paper gives an ink (core SheetNumbers). */
    val tooth = sheetNumbers(paper).tooth.toFloat()
    val thirst = sheetNumbers(paper).thirst.toFloat()
    val give = sheetNumbers(paper).give.toFloat()

    companion object {
        /** A reading theme's paper on page color `bg`. */
        fun of(t: ReadingTheme, dark: Boolean, bg: Int) = PaperParams(
            bg, dark,
            paperLayers(t.paper, dark, PaperOptions(t.paperScale / 100.0, t.vignette / 100.0, isBlackPage(t.bg), isNearBlack(t.bg))),
            t.paper,
        )

        /** The paper of the reading theme in use now (themeOf), for [PaperPainter.ahead]. */
        fun now(s: AppSettings): PaperParams {
            val t = themeOf(s)
            val bg = try { Color.parseColor(t.theme.bg) } catch (e: IllegalArgumentException) { Color.WHITE }
            return of(t.theme, t.dark, bg)
        }
    }
}

/**
 * The paper behind every page: the page color, the paper's texture under the text, and over it the layers that stay
 * with the screen (light, gutter, vignette). Texture and veil are each baked once, off the main thread, into a
 * view-sized picture holding no page color, so a page color being slid shows at once; a turn moves the text over a
 * still sheet. Two bakes are kept (day and night); a newer bake makes an older one's result stale.
 *
 * An image paper (core PaperTexture) is its gray tile from papers/, made once per theme into two colored tiles drawn
 * repeating under the text: highlights added to the page color (PLUS), shadows taken from it (DIFFERENCE, a subtraction
 * wherever the page is lighter than the shadow).
 */
class PaperPainter(private val work: Work, private val assets: AssetManager) {
    var page: Int = Color.WHITE
        private set
    private var dark = false
    private var layers: List<PaperLayer> = emptyList()

    /** What a bake is of: the paper's layers on a light or a dark page, at a size. */
    private class Key(
        val layers: List<PaperLayer>, val dark: Boolean, val width: Int, val height: Int, val density: Float,
    ) {
        override fun equals(other: Any?) = other is Key && other.layers == layers && other.dark == dark && other.width == width && other.height == height &&
            other.density == density
        override fun hashCode() = (((layers.hashCode() * 31 + dark.hashCode()) * 31 + width) * 31 + height) * 31 + density.hashCode()
        fun of(layers: List<PaperLayer>, dark: Boolean) = this.layers == layers && this.dark == dark
    }

    private class Baked(val key: Key, val texture: Bitmap?, val veil: Bitmap?, val tiles: List<Tiled> = emptyList(), val height: Height? = null)

    /** An image paper's tile as drawn: its highlights (added) and its shadows (taken away; none on black). */
    private class Tiled(val light: Shader, val shade: Shader?)

    private var shown: Baked? = null
    private val kept = ArrayList<Baked>(2)
    private var wanted: Key? = null
    private var baking = false
    private val waiting = ArrayList<() -> Unit>()

    fun set(params: PaperParams) {
        page = params.page
        dark = params.dark
        layers = params.layers
        tooth = params.tooth
        thirst = params.thirst
        give = params.give
    }

    /** What the paper gives the ink, from the last [set]. */
    private var tooth = 0f
    private var thirst = 0.3f
    private var give = 0.3f

    /** A page color being slid: drawn at once; the texture stays while the page stays as light or as dark. */
    fun preview(color: Int) { page = color }

    /**
     * Bakes the paper for a page view's size, off the main thread; `done` runs on the main thread once it is ready (at
     * once when it already is). A newer call wins: an older one's pictures are not shown, its `done` still runs.
     */
    fun bake(width: Int, height: Int, density: Float, done: () -> Unit) {
        if (width <= 0 || height <= 0) return
        val key = Key(layers, dark, width, height, density)
        if (layers.isEmpty()) { shown = null; endFade(); wanted = key; done(); return }
        kept.firstOrNull { it.key == key }?.let { show(it); wanted = key; done(); return }
        // The paper the last book was read on: a book opened again on it shows its paper at once.
        recent.firstOrNull { it.key == key }?.let { keep(it); show(it); wanted = key; done(); return }
        wanted = key
        // Being baked ahead (the reader's opening, the shelf): taken from there when it is done, not baked twice.
        flying[key]?.let { later ->
            later.add { if (wanted == key) bake(width, height, density, done) else done() }
            return
        }
        waiting.add(done)
        if (!baking) next()
    }

    /** Bakes what is wanted now; when it is done, the newest want is baked if it changed meanwhile. */
    private fun next() {
        val key = wanted ?: return
        kept.firstOrNull { it.key == key }?.let {
            show(it)
            runWaiting()
            return
        }
        baking = true
        work.background {
            // A paper that cannot be made leaves the page its plain color.
            val baked = try { make(key) } catch (e: Exception) { Baked(key, null, null) }
            work.main {
                baking = false
                if (wanted == key) {
                    // A first paper fades in rather than flashing on with its dark edges.
                    if (shown == null && !Tokens.calm) fadeFrom = SystemClock.uptimeMillis()
                    keep(baked)
                    show(baked)
                    runWaiting()
                } else next()
            }
        }
    }

    private fun runWaiting() {
        val done = ArrayList(waiting)
        waiting.clear()
        for (d in done) d()
    }

    private fun keep(baked: Baked) {
        kept.removeAll { it.key == baked.key }
        kept.add(0, baked)
        while (kept.size > 2) kept.removeAt(kept.size - 1)
        recent.removeAll { it.key == baked.key }
        recent.add(0, baked)
        while (recent.size > RECENT_MAX) recent.removeAt(recent.size - 1)
    }

    /**
     * Shows `b`, fading it in over the paper of the same darkness shown before it ([before]). One landing while a fade
     * runs takes the fading one's place, so the fade goes on from the same start rather than stepping.
     */
    private fun show(b: Baked) {
        // A paper of the other darkness ends a fade: the paper before belongs to the other page.
        if (before?.key?.dark?.let { it != b.key.dark } == true) endFade()
        val old = shown
        if (old != null && old !== b && fadeFrom == 0L && swapFrom == 0L && old.key.dark == b.key.dark && !Tokens.calm) {
            CrashLog.step("paper fade begun")
            before = old
            swapFrom = SystemClock.uptimeMillis()
        }
        shown = b
    }

    /**
     * Ends any fade at once. A fade ends only as it is drawn (swapIn, fadeIn), so one left with nothing to draw it would
     * fade for ever: the view redrawn every frame, and no Curl still made (PageView.stills waits for the fade's end).
     */
    private fun endFade() {
        before = null
        swapFrom = 0L
        fadeFrom = 0L
    }

    /** The paper shown before the one fading in over it, and when that began (uptime ms); null and 0 for none. */
    private var before: Baked? = null
    private var swapFrom = 0L

    /** How far the paper shown has come in over [before], 0 to 1; the one before is let go at 1. */
    private fun swapIn(): Float {
        if (swapFrom == 0L) return 1f
        val k = (SystemClock.uptimeMillis() - swapFrom) / FADE_MS
        if (k >= 1f) { swapFrom = 0L; before = null; return 1f }
        return k.coerceIn(0f, 1f)
    }

    /** When a first paper began to fade in (uptime ms); 0 for none. */
    private var fadeFrom = 0L
    private val fadePaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private fun fadeIn(): Float {
        if (fadeFrom == 0L) return 1f
        val k = (SystemClock.uptimeMillis() - fadeFrom) / FADE_MS
        if (k >= 1f) { fadeFrom = 0L; return 1f }
        return k.coerceIn(0f, 1f)
    }

    /** Whether a paper is fading in: the view draws again each frame until it is done. */
    val fading: Boolean get() = fadeFrom != 0L || swapFrom != 0L

    /**
     * Draws the page color and the texture. While another paper of the same darkness bakes, the one shown stays rather
     * than the page flashing bare; none is drawn on a page of the other darkness.
     */
    fun draw(canvas: Canvas) {
        canvas.drawColor(page)
        val b = shown ?: return
        if (!fits(b)) return
        val old = before
        val k = swapIn()
        if (old != null && k < 1f) {
            // Two image papers (added light, taken shade) crossfade by their amounts, with no screen-sized layer.
            if (tilesAlone(old) && tilesAlone(b)) {
                paperOf(canvas, old, ((1f - k) * 255).toInt())
                paperOf(canvas, b, (k * 255).toInt())
                return
            }
            // Else the paper before drawn whole, the new one over it with its page color, fading in as a layer.
            paperOf(canvas, old, 255)
            val saved = canvas.saveLayerAlpha(0f, 0f, b.key.width.toFloat(), b.key.height.toFloat(), (k * 255).toInt())
            canvas.drawColor(page)
            paperOf(canvas, b, 255)
            canvas.restoreToCount(saved)
            return
        }
        paperOf(canvas, b, (fadeIn() * 255).toInt())
    }

    private fun tilesAlone(b: Baked): Boolean = b.tiles.isNotEmpty() && b.texture == null

    private fun paperOf(canvas: Canvas, b: Baked, alpha: Int) {
        if (b.tiles.isNotEmpty()) {
            val w = b.key.width.toFloat()
            val h = b.key.height.toFloat()
            for (s in b.tiles) {
                sheetPaint.alpha = alpha
                sheetPaint.shader = s.light
                sheetPaint.blendMode = BlendMode.PLUS
                canvas.drawRect(0f, 0f, w, h, sheetPaint)
                s.shade?.let {
                    sheetPaint.shader = it
                    sheetPaint.blendMode = BlendMode.DIFFERENCE
                    canvas.drawRect(0f, 0f, w, h, sheetPaint)
                }
            }
            sheetPaint.shader = null
            sheetPaint.blendMode = null
        }
        fadePaint.alpha = alpha
        b.texture?.let { canvas.drawBitmap(it, 0f, 0f, fadePaint) }
    }
    private val sheetPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** Draws the layers that lie over the text (the ones shown standing in, as [draw]). */
    fun drawVeil(canvas: Canvas) {
        val b = shown ?: return
        if (!fits(b)) return
        val old = before
        val k = swapIn()
        if (old != null && k < 1f) {
            veilOf(canvas, old, ((1f - k) * 255).toInt())
            veilOf(canvas, b, (k * 255).toInt())
            return
        }
        veilOf(canvas, b, (fadeIn() * 255).toInt())
    }

    private fun veilOf(canvas: Canvas, b: Baked, alpha: Int) {
        fadePaint.alpha = alpha
        b.veil?.let { canvas.drawBitmap(it, 0f, 0f, fadePaint) }
    }

    /** Whether a bake can be drawn now: of the page's darkness, and this paper or standing in for it while it bakes. */
    private fun fits(b: Baked): Boolean {
        if (b.key.dark != dark || dark != darkColor(page, dark)) return false
        return b.key.of(layers, dark) || (layers.isNotEmpty() && wanted?.let { it.layers == layers && it.dark == dark } == true)
    }

    /** Whether the paper now is ready to draw: plain, or baked (an image paper may have no texture picture at all). */
    val ready: Boolean get() = layers.isEmpty() || shown?.key?.of(layers, dark) == true

    /** What is drawn now, for the Curl's stills and the bars' colors: the same object while the paper drawn stays the same. */
    val drawn: Any? get() = shown

    /** What the paper now gives the ink: its height (none until baked) and [set]'s numbers. */
    val sheet: Sheet get() {
        val h = shown?.takeIf { it.key.of(layers, dark) }?.height
        return Sheet(h?.shader, tooth, thirst, give, "${h?.key}|$tooth|$thirst|$give", h?.grain ?: 0f)
    }

    fun release() {
        shown = null
        endFade()
        kept.clear()
        wanted = null
        waiting.clear()
        synchronized(tiles) { tiles.clear() }
    }

    // ---- baking, on a background thread ----

    /** Tiles drawn so far, by what they are (tileKey), the ones used least recently first out. */
    private val tiles = object : LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?) = size > MAX_TILES
    }

    private fun make(key: Key): Baked {
        val moving = key.layers.filter { !it.fixed && it.texture == null }
        val fixed = key.layers.filter { it.fixed && it.texture == null }
        val drawn = key.layers.mapNotNull { l -> l.texture?.let { tiled(it, l.size, key) } }
        // The ink's height: an image paper's tile, else the computed paper's own layer to grip.
        val height = key.layers.firstNotNullOfOrNull { l -> l.texture?.let { heightOf(it, l.size, key) } }
            ?: key.layers.firstOrNull { it.grip && it.tile != null }?.let { heightOf(it.tile!!, it.size, key) }
        return Baked(key, layer(moving, key), layer(fixed, key), drawn, height)
    }

    /** A paper's height for the ink: a repeating gray tile, its key, and its ridges' width on the page in device px. */
    private class Height(val shader: Shader, val key: String, val grain: Float)

    /** A height tile's grain in its own pixels, by the tile's id, worked out once as it is made. */
    private fun grainOf(id: String): Float = synchronized(tileGrains) { tileGrains[id] } ?: 0f
    private fun keepGrain(id: String, width: Int, height: Int, at: (Int) -> Int) {
        val g = Heights.grain(width, height, at).toFloat()
        synchronized(tileGrains) { tileGrains[id] = g }
    }

    /** A paper size's CSS px ("Npx Npx"); null when not read. */
    private fun cssPx(size: String): Float? = CSS_PX.find(size)?.groupValues?.get(1)?.toFloatOrNull()

    private fun repeating(b: Bitmap, css: Float, density: Float): BitmapShader = BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
        val k = css * density / b.width
        setLocalMatrix(Matrix().apply { setScale(k, k) })
    }

    /** An image paper's gray tile as its height, repeating at the paper's size. */
    private fun heightOf(t: PaperTexture, size: String, key: Key): Height? {
        val css = cssPx(size) ?: return null
        // The paper's true height where one ships beside its tile, else the tile itself; the paper drawn stays the tile.
        val real = trueHeight(t.file)
        val id = if (real != null) "${t.file}-height" else t.file
        val tile = real ?: synchronized(reliefTiles) { reliefTiles[t.file] } ?: run {
            val gray = gray(t.file) ?: return null
            keepGrain(t.file, gray.side, gray.side) { gray.values[it].toInt() and 0xFF }
            val px = IntArray(gray.values.size) { val v = gray.values[it].toInt() and 0xFF; Color.rgb(v, v, v) }
            hardware(Bitmap.createBitmap(px, gray.side, gray.side, Bitmap.Config.ARGB_8888)).also { synchronized(reliefTiles) { reliefTiles[t.file] = it } }
        }
        return Height(repeating(tile, css, key.density), "$id|${css * key.density}", grainOf(id) * css * key.density / tile.width)
    }

    /** An image paper's true height (`papers/<file>-height.png`), read once; null where none ships. */
    private fun trueHeight(file: String): Bitmap? {
        val id = "$file-height"
        synchronized(reliefTiles) { reliefTiles[id] }?.let { return it }
        val bitmap = try { assets.open("papers/$id.png").use { BitmapFactory.decodeStream(it) } } catch (e: Exception) { null } ?: return null
        val px = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(px, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        keepGrain(id, bitmap.width, bitmap.height) { Color.red(px[it]) }
        return hardware(bitmap).also { synchronized(reliefTiles) { reliefTiles[id] = it } }
    }

    /**
     * A computed paper's layer as its height: the field its tile is lit from (renderHeight), repeating as the tile is
     * drawn. Kept by its shape alone, so the paper's Strength re-inks only through the tooth.
     */
    private fun heightOf(spec: TileSpec, size: String, key: Key): Height? {
        val css = cssPx(size) ?: return null
        val shape = tileKey(spec.copy(amount = 0.0, dark = false, black = false, tint = null, light = null)) + "@" + key.density
        val tile = synchronized(reliefTiles) { reliefTiles[shape] } ?: run {
            val px = renderHeight(spec, tileScale(spec, key.density.toDouble())) ?: return null
            keepGrain(shape, px.width, px.height) { px.at(it * 4) }
            val argb = IntArray(px.width * px.height) { i -> val v = px.at(i * 4); Color.rgb(v, v, v) }
            hardware(Bitmap.createBitmap(argb, px.width, px.height, Bitmap.Config.ARGB_8888)).also { synchronized(reliefTiles) { reliefTiles[shape] = it } }
        }
        return Height(repeating(tile, css, key.density), "$shape|${css * key.density}", grainOf(shape) * css * key.density / tile.width)
    }

    private fun tiled(t: PaperTexture, size: String, key: Key): Tiled? {
        val css = cssPx(size) ?: return null
        val tiles = colored(t) ?: return null
        return Tiled(repeating(tiles.light, css, key.density), tiles.shade?.let { repeating(it, css, key.density) })
    }

    /** A tile's two colored tiles at a depth, for a light, dark or black page: made once, kept by what they are. */
    private fun colored(t: PaperTexture): Colored? {
        val id = "${t.file}|${t.depth}|${t.dark}|${t.black}"
        synchronized(coloredTiles) { coloredTiles[id] }?.let { return it }
        val gray = gray(t.file) ?: return null
        val n = gray.side * gray.side
        val light = IntArray(n)
        val shade = if (t.black) null else IntArray(n)
        val d = t.depth
        for (i in 0 until n) {
            val dev = ((gray.values[i].toInt() and 0xFF) - 128) / 127.0
            if (dev > 0) {
                // A light page's highlights white; a dark or black page's warm (1.08, 1.01, 0.91); black's on its own curve.
                val a = if (t.black) d * Math.pow(dev, 0.75) else d * dev
                light[i] = if (t.dark) levels(a * 1.08, a * 1.01, a * 0.91) else levels(a, a, a)
                if (shade != null) shade[i] = NOTHING
            } else {
                light[i] = NOTHING
                if (shade != null) {
                    // A light page's shadows warm (0.91, 1.01, 1.08 taken away); a dark page's gray.
                    val a = -dev * d
                    shade[i] = if (t.dark) levels(a, a, a) else levels(a * 0.91, a * 1.01, a * 1.08)
                }
            }
        }
        val made = Colored(hardware(Bitmap.createBitmap(light, gray.side, gray.side, Bitmap.Config.ARGB_8888)),
            shade?.let { hardware(Bitmap.createBitmap(it, gray.side, gray.side, Bitmap.Config.ARGB_8888)) })
        synchronized(coloredTiles) { coloredTiles[id] = made }
        return made
    }

    /** `out` as a hardware bitmap, made off the main thread so the first frame that draws it does not upload it. */
    private fun hardware(out: Bitmap): Bitmap {
        if (Device.emulator) return out
        val hw = try { out.copy(Bitmap.Config.HARDWARE, false) } catch (e: RuntimeException) { null }
        if (hw != null) out.recycle()
        return hw ?: out
    }

    /** A tile's gray values (its red channel), read from papers/; null when it cannot be. */
    private fun gray(file: String): Gray? {
        synchronized(grayTiles) { grayTiles[file] }?.let { return it }
        val bitmap = try { assets.open("papers/$file.webp").use { BitmapFactory.decodeStream(it) } } catch (e: Exception) { null } ?: return null
        val side = minOf(bitmap.width, bitmap.height)
        val px = IntArray(side * side)
        bitmap.getPixels(px, 0, side, 0, 0, side, side)
        bitmap.recycle()
        val values = ByteArray(px.size) { ((px[it] shr 16) and 0xFF).toByte() }
        val g = Gray(side, values)
        synchronized(grayTiles) { grayTiles[file] = g }
        return g
    }

    private class Gray(val side: Int, val values: ByteArray)
    private class Colored(val light: Bitmap, val shade: Bitmap?)

    /** Some layers drawn into one picture, bottom first (the list is top first), as a hardware bitmap; null for none. */
    private fun layer(layers: List<PaperLayer>, key: Key): Bitmap? {
        if (layers.isEmpty()) return null
        val w = key.width
        val h = key.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        for (layer in layers.asReversed()) {
            val spec = layer.tile
            paint.shader = if (spec != null) tileShader(spec, layer.size, key.density) else layer.image?.let { Washes.shader(it, w.toFloat(), h.toFloat()) }
            if (paint.shader != null) c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        }
        paint.shader = null
        return hardware(out)
    }

    private fun tileShader(spec: TileSpec, size: String, density: Float): Shader? =
        cssPx(size)?.let { css -> repeating(tile(spec, density), css, density) }

    private fun tile(spec: TileSpec, density: Float): Bitmap {
        val id = tileKey(spec) + "@" + density
        synchronized(tiles) { tiles[id] }?.let { return it }
        val px = renderTile(spec, tileScale(spec, density.toDouble()))
        val argb = IntArray(px.width * px.height) { i ->
            (px.at(i * 4 + 3) shl 24) or (px.at(i * 4) shl 16) or (px.at(i * 4 + 1) shl 8) or px.at(i * 4 + 2)
        }
        val bitmap = Bitmap.createBitmap(argb, px.width, px.height, Bitmap.Config.ARGB_8888)
        synchronized(tiles) { tiles[id] = bitmap }
        return bitmap
    }

    companion object {
        /** The bakes kept for the next book (the paper last read on), over all page views. Main thread only. */
        private val recent = ArrayList<Baked>(RECENT_MAX)
        private const val RECENT_MAX = 1
        /** How long a paper takes to fade in, in ms. */
        private const val FADE_MS = 220f

        /**
         * Bakes `params`' paper ahead into the one kept for the next book while nothing waits (the shelf), so the first
         * book opened finds its paper made: the bake is most of a first opening's time. Main thread.
         */
        fun ahead(work: Work, assets: AssetManager, params: PaperParams, width: Int, height: Int, density: Float) {
            if (width <= 0 || height <= 0 || params.layers.isEmpty()) return
            val key = Key(params.layers, params.dark, width, height, density)
            if (key in flying || recent.any { it.key == key }) return
            flying[key] = ArrayList()
            PaperPainter(work, assets).apply { set(params) }.bake(width, height, density) {
                flying.remove(key)?.forEach { it() }
            }
        }

        /** The bakes ahead under way, with what waits for each: a page view asking for one meanwhile. Main thread. */
        private val flying = HashMap<Key, ArrayList<() -> Unit>>()

        /** Lets go of the paper kept for the next book and the image papers' tiles, when memory is short. Main thread. */
        fun forgetRecent() {
            recent.clear()
            synchronized(coloredTiles) { coloredTiles.clear() }
            synchronized(grayTiles) { grayTiles.clear() }
            synchronized(reliefTiles) { reliefTiles.clear() }
        }

        private val tileGrains = HashMap<String, Float>()

        /** The gray tiles as pictures, for the ink's height: two papers' worth. */
        private val reliefTiles = object : LinkedHashMap<String, Bitmap>(4, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?) = size > 2
        }

        /** An image paper's gray tiles, as read, the least used first out: two papers' worth. */
        private val grayTiles = object : LinkedHashMap<String, Gray>(4, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Gray>?) = size > 2
        }

        /** The colored tiles made from them, by tile, depth and page: a day's and a night's of two papers. */
        private val coloredTiles = object : LinkedHashMap<String, Colored>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Colored>?) = size > 4
        }

        /** Nothing added or taken away: an opaque black pixel. */
        private const val NOTHING = 0xFF000000.toInt()

        private fun levels(r: Double, g: Double, b: Double): Int {
            fun c(v: Double) = Math.round(v).toInt().coerceIn(0, 255)
            return Color.rgb(c(r), c(g), c(b))
        }

        private const val MAX_TILES = 24

        private val CSS_PX = Regex("^([\\d.]+)px")

        /** Whether a page color is dark (as core's isDark: relative luminance under 0.25); `fallback` for a color not read. */
        fun darkColor(color: Int, fallback: Boolean): Boolean = if (Color.alpha(color) == 0) fallback else luminance(color) < 0.25
    }
}
