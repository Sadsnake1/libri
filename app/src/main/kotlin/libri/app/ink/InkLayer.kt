package libri.app.ink

import libri.app.platform.Device
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.util.Log
import libri.app.shell.CrashLog
import libri.core.reader.LabInk
import libri.core.reader.LabPage
import libri.core.reader.dentOn
import libri.core.reader.hairAlpha
import libri.core.reader.sheetNumbers
import libri.engine.book.Work
import kotlin.math.ceil

/**
 * The ink for a page's text. Each page is baked once, off the main thread, into a page-sized picture in two steps: the
 * text alone, then the ink shader over it. The page view draws and turns that picture; no shader runs per frame. Clean
 * ink has no shader. A seed per page keeps pages from sharing specks.
 */
class InkLayer(private val work: Work) {
    var params: InkParams? = null
        private set
    /** Changes with every new ink, so a page baked with an older one is baked again. */
    var version = 0
        private set
    private var sheet: Sheet? = null

    /** Whether pages are inked: an ink is set and the phone runs the shader (else they are drawn clean). */
    val usable: Boolean get() = params != null && Device.inkRuns

    /** Sets the ink (null for Clean) and what the paper gives it (PaperPainter.sheet). */
    fun set(params: InkParams?, sheet: Sheet? = null) {
        // The sheet compares by its key, as every paper bake makes a new one.
        val lab = params?.lab != null
        val same = params == this.params && sheet?.key == this.sheet?.key
        this.params = params
        this.sheet = sheet
        if (same) return
        version++
        if (params == null) return
        // Armed once per process and when the shader changes, Clean between or not: the check reads a whole page back from the GPU.
        val was = inkedLab
        inkedLab = lab
        if (!armedOnce || (was != null && lab != was)) { checks = CHECKED_PAGES; armedOnce = true }
    }

    /** Whether the last ink this layer had used the Lab shader; kept through Clean. Null before its first ink. */
    private var inkedLab: Boolean? = null

    /** How many more pages are checked for coming back blank (Baker.blank) before they are shown. */
    private var checks = 0

    /**
     * Bakes a page's text through the ink off the main thread; `done` comes on the main thread with the picture, or null
     * when there is no ink or none could be made (the page draws its text clean). `wanted` is read on the ink thread
     * first: when false, nothing is drawn and `skipped` comes instead, so a slider's every step is not baked.
     */
    fun bake(
        text: RenderNode, width: Int, height: Int, page: Int, marks: PageLetters? = null,
        wanted: () -> Boolean = { true }, skipped: () -> Unit = {}, done: (Bitmap?) -> Unit,
    ) {
        val p = params ?: run { done(null); return }
        if (!Device.inkRuns) { done(null); return }
        val given = sheet
        val lab = p.lab
        val check = checks > 0
        if (check) checks--
        // Both steps on the ink thread back to back: no wait for the main thread, busy drawing while pages turn.
        Baker.onInkThread(work) {
            if (!wanted()) {
                work.main { skipped() }
                return@onInkThread
            }
            val foot = if (lab != null && marks != null) FootStrip.shader(marks.lines, height) else null
            val letters = Baker.renderText(text, width, height)
            var picture: Bitmap? = null
            if (letters != null) {
                val step = ceil(reachOf(p, given?.thirst ?: NO_SHEET.thirst)).toInt().coerceAtLeast(1)
                val cover = Baker.coverage(text, width, height, step)
                val inked = RenderNode("ink").neverDarkened()
                inked.setPosition(0, 0, width, height)
                val c = inked.beginRecording(width, height)
                val drawn = try { draw(c, p, page, letters, width.toFloat(), height.toFloat(), given, foot, marks?.cap, cover, step.toFloat()) } finally { inked.endRecording() }
                if (drawn) picture = Baker.render(inked, width, height)
                if (picture != null && check && Baker.blank(picture)) {
                    CrashLog.step("ink came back blank")
                    picture = null
                }
            }
            work.main { done(picture) }
        }
    }

    /** Lets go of what the ink holds (the pages' pictures belong to the page view). */
    fun release() {
        params = null
        sheet = null
        version++
    }

    companion object {
        /**
         * The ink shader, made once and used only on the ink thread: its uniforms are set before each draw is recorded,
         * and a recording keeps what they were.
         */
        private var shader: RuntimeShader? = null
        private val paint = Paint()

        /** A coverage that says "a letter is near" everywhere, for when the small picture could not be made. */
        private fun everywhere(): Shader = solid
            ?: BitmapShader(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also { solid = it }
        private var solid: Shader? = null

        /**
         * How far from a letter each shader can change a pixel, in device px (rough edge, blur, grain, bleed, dent). The
         * coverage picture is drawn at 1 / this, rounded up.
         */
        fun reachOf(p: InkParams, thirst: Float): Float {
            val l = p.lab
            if (l == null) {
                val f = p.fine
                return maxOf(0.42f * f.rough.toFloat() + 1.45f * f.blur.toFloat(), 0.5f, if (f.finish == "specked") 0.66f else 0f) * p.unit + 0.45f * p.css + 1.5f
            }
            val u = p.fontPx / LAB_TYPE
            val sigma = (l.softness * 0.55 * 0.7).toFloat() * u
            val rp = l.reach * (0.35 + 1.3 * thirst) * u
            return maxOf(rp * 2.4, 2.0 * sigma + 1, 1.2 * u.toDouble(), 2.0).toFloat() + 1.5f
        }

        /**
         * Readies the ink before a book is opened (the shelf's read-ahead): a blank page of `width` by `height` baked
         * through it once, on the ink thread, so the shader is made and the renderers stand at the page's size when the
         * first page comes. On the phone the ink was the largest slice of a cold opening (123 ms of 336, 2026-12-20).
         * Once a process for each of the two shaders; nothing shown, nothing kept but what the bakes keep anyway. Main thread.
         */
        fun warm(work: Work, p: InkParams, width: Int, height: Int) {
            val lab = p.lab != null
            if (lab in warmed || !Device.inkRuns || width <= 0 || height <= 0) return
            warmed += lab
            Baker.onInkThread(work) {
                val text = RenderNode("warm").neverDarkened()
                text.setPosition(0, 0, width, height)
                text.beginRecording(width, height)
                text.endRecording()
                val letters = Baker.renderText(text, width, height) ?: return@onInkThread
                val step = ceil(reachOf(p, NO_SHEET.thirst)).toInt().coerceAtLeast(1)
                val cover = Baker.coverage(text, width, height, step)
                val inked = RenderNode("warm-ink").neverDarkened()
                inked.setPosition(0, 0, width, height)
                val c = inked.beginRecording(width, height)
                val drawn = try { draw(c, p, 0, letters, width.toFloat(), height.toFloat(), null, null, null, cover, step.toFloat()) } finally { inked.endRecording() }
                if (drawn) Baker.render(inked, width, height)?.recycle()
                cover?.recycle()
            }
        }
        /** The shaders warmed so far: the lab inks' (true) and the others' (false). */
        private val warmed = HashSet<Boolean>(2)

        private const val CHECKED_PAGES = 3
        /** Whether the blank-page check has been armed in this process (main thread). */
        private var armedOnce = false

        /**
         * Draws `letters` (text on nothing, at this canvas's size) through the ink, on the ink thread. `cover` is the text
         * at 1/`step` ([Baker.coverage]); with none every pixel is worked out. False when the phone will not take the shader.
         */
        fun draw(
            c: Canvas, p: InkParams, page: Int, letters: Bitmap, width: Float, height: Float, sheet: Sheet? = null,
            foot: Shader? = null, cap: FloatArray? = null, cover: Bitmap? = null, step: Float = 1f,
        ): Boolean {
            if (!Device.inkRuns) return false
            val l = p.lab
            if (l != null && Device.labInkBroken) return false
            val s = try {
                val s = if (l != null) configureLab(p, l, page, letters, sheet ?: NO_SHEET, foot, cap) else configure(p, page, letters, sheet ?: NO_SHEET)
                s.setInputShader("coverage", cover?.let { linear(it) } ?: everywhere())
                s.setFloatUniform("coverStep", step)
                s
            } catch (e: RuntimeException) {
                // The lab inks have a shader of their own: when the phone will not take it, they alone are drawn clean.
                if (l != null) Device.labInkBroken = true else Device.inkBroken = true
                Log.e("Libri", "The ink shader was not taken${if (l != null) " (the lab inks)" else ""}: ${e.message}")
                return false
            }
            paint.shader = s
            c.drawRect(0f, 0f, width, height, paint)
            paint.shader = null
            return true
        }

        private fun linear(b: Bitmap) = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }

        /** A page's seed: two numbers in the noise lattice's 251 cells. */
        private fun seedOf(page: Int): Pair<Float, Float> {
            var h = page * -1640531535 + 0x2545F491
            h = (h xor (h ushr 15)) * 0x2C1B3C6D
            h = h xor (h ushr 12)
            return ((h ushr 1) % 251).toFloat() to ((h ushr 9) % 251).toFloat()
        }

        private fun configure(p: InkParams, page: Int, letters: Bitmap, sheet: Sheet): RuntimeShader {
            val s = shader ?: RuntimeShader(Shaders.INK).also { shader = it }
            s.setColorUniform("inkColor", if (p.text == 0) 0 else p.text or (0xFF shl 24))
            val f = p.fine
            fun pair(v: List<Double>) = Pair(v[0].toFloat(), v.getOrElse(1) { v[0] }.toFloat())
            val unit = p.unit
            s.setFloatUniform("unit", unit)
            s.setFloatUniform("css", p.css)
            s.setFloatUniform("grain", GRAIN)
            seedOf(page).let { s.setFloatUniform("seed", it.first, it.second) }
            pair(f.roughF).let { s.setFloatUniform("roughF", it.first, it.second) }
            s.setFloatUniform("rough", f.rough.toFloat())
            s.setFloatUniform("blur", f.blur.toFloat())
            fun step(i: Int) = f.table.getOrElse(i) { 1.0 }.toFloat()
            s.setFloatUniform("tableA", step(0), step(1), step(2), step(3))
            s.setFloatUniform("tableB", step(4), step(5), step(6))
            pair(f.densF).let { s.setFloatUniform("densF", it.first, it.second) }
            s.setFloatUniform("densMul", f.densMul.toFloat())
            s.setFloatUniform("densAdd", f.densAdd.toFloat())
            pair(f.holesF).let { s.setFloatUniform("holesF", it.first, it.second) }
            s.setFloatUniform("holesMul", f.holesMul.toFloat())
            s.setFloatUniform("holesAdd", f.holesAdd.toFloat())
            val hair = hairAlpha(f, p.amount)
            s.setFloatUniform("hair", if (f.hairline && !p.dark && hair > 0.02) hair.toFloat() else 0f)
            s.setFloatUniform("cool", if (!f.cool) 0f else if (p.dark) 2f else 1f)
            s.setFloatUniform("finish", when (f.finish) { "carved" -> 1f; "specked" -> 2f; else -> 0f })
            s.setFloatUniform("opacity", p.opacity.coerceIn(0f, 1f))
            // The weight: about a ten-thousandth of the font's size per side for each step of the weight axis.
            val weight = if (p.dark) f.weightDark else f.weight
            s.setFloatUniform("thicken", (weight - 400) * 1.0e-4f * p.fontPx)
            // The paper's height, felt by its tooth, met by the ink's grip: a dry ink breaks in the valleys.
            s.setFloatUniform("tooth", sheet.tooth)
            s.setFloatUniform("grip", f.grip.toFloat())
            s.setFloatUniform("paperGrain", sheet.grain)
            s.setInputShader("content", linear(letters))
            s.setInputShader("relief", sheet.height ?: level())
            return s
        }

        private var lab: RuntimeShader? = null
        /** What a paper gives that gives nothing: Plain's numbers, no height. */
        private val NO_SHEET = sheetNumbers("none").let { Sheet(null, 0f, it.thirst.toFloat(), it.give.toFloat(), "none") }

        /** The height of a paper that has none: flat, 0.5 everywhere. */
        private var flat: Shader? = null
        private fun level(): Shader = flat
            ?: BitmapShader(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(128, 128, 128)) }, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                .also { flat = it }

        /** The shader for a lab ink, its numbers in device px for this page. */
        private fun configureLab(p: InkParams, l: LabInk, page: Int, letters: Bitmap, sheet: Sheet, foot: Shader?, cap: FloatArray?): RuntimeShader {
            val s = lab ?: RuntimeShader(Shaders.LAB).also { lab = it }
            s.setColorUniform("inkColor", if (p.text == 0) 0 else p.text or (0xFF shl 24))
            // Device pixels per lab pixel: the lab's lengths are CSS px at a type size of 17.
            val u = p.fontPx / LAB_TYPE
            s.setFloatUniform("L", u)
            seedOf(page).let { s.setFloatUniform("seed", it.first, it.second) }
            s.setFloatUniform("strength", l.strength.toFloat())
            s.setFloatUniform("body", l.body.toFloat())
            s.setFloatUniform("floorQ", l.floor.toFloat())
            s.setFloatUniform("thicken", (l.weight * 0.22).toFloat() * u)
            // The lab's edge ramp, softness × 0.55 px to each side, as a blur of about the same width.
            val sigma = (l.softness * 0.55 * 0.7).toFloat() * u
            s.setFloatUniform("sigma", sigma)
            s.setFloatUniform("rough", l.roughness.toFloat())
            s.setFloatUniform("roughGrain", maxOf(l.roughGrain, 0.05).toFloat())
            s.setFloatUniform("heavy", l.heavy.toFloat())
            s.setFloatUniform("rim", l.rim.toFloat())
            s.setFloatUniform("dry", l.dryness.toFloat())
            s.setFloatUniform("dryGrain", maxOf(l.dryGrain, 0.05).toFloat())
            s.setFloatUniform("grip", l.grip.toFloat())
            s.setFloatUniform("bleed", l.bleed.toFloat())
            s.setFloatUniform("bleedReach", l.reach.toFloat() * u)
            s.setFloatUniform("feather", l.feather.toFloat())
            val thirst = sheet.thirst
            s.setFloatUniform("thirst", thirst)
            s.setFloatUniform("tooth", sheet.tooth)
            s.setFloatUniform("paperGrain", sheet.grain)
            // A soft sheet dents more than a hard one, as tuned on Plain.
            s.setFloatUniform("dent", (l.dent * dentOn(sheet.give.toDouble())).toFloat())
            // On a true-black page every pixel between the letters stays off: no bleed, no dent.
            if (p.labPage == LabPage.BLACK) {
                s.setFloatUniform("bleed", 0f)
                s.setFloatUniform("dent", 0f)
            }
            s.setFloatUniform("foot", if (foot != null) l.foot.toFloat() else 0f)
            // The drop cap takes no tone toward the foot: none is an empty box.
            if (cap != null) s.setFloatUniform("capBox", cap[0], cap[1], cap[2], cap[3]) else s.setFloatUniform("capBox", 0f, 0f, 0f, 0f)
            // Kept inside the letters, so on a true black page too.
            s.setFloatUniform("carved", l.carved.toFloat())
            // Which alpha curve: the text paler than the page or darker; the ratio of their luminances.
            val pageLum = luminance(p.page)
            val textLum = luminance(p.text)
            val pale = textLum > pageLum
            s.setFloatUniform("lightText", if (pale) 1f else 0f)
            val ratio = if (l.fixedRatio > 0 && !pale) l.fixedRatio else (textLum + 1e-4) / (pageLum + 1e-4)
            s.setFloatUniform("ratio", ratio.coerceIn(0.003, 0.97).toFloat())
            // The lab mixes ink and page in linear light; the shader turns its shares into alphas over this page.
            fun encode(y: Double) = if (y <= 0.0031308) 12.92 * y else 1.055 * Math.pow(y, 1 / 2.4) - 0.055
            s.setFloatUniform("lums", pageLum.toFloat(), textLum.toFloat())
            s.setFloatUniform("encs", encode(pageLum).toFloat(), encode(textLum).toFloat())
            s.setFloatUniform("opacity", p.opacity.coerceIn(0f, 1f))
            // Never under 4.5:1: the least alpha the text needs over the page, before the theme's text opacity.
            s.setFloatUniform("least", (leastAlpha(p.text, p.page) / p.opacity.coerceIn(0.01f, 1f)).coerceAtMost(1f))
            s.setInputShader("content", linear(letters))
            s.setInputShader("relief", sheet.height ?: level())
            s.setInputShader("footStrip", foot ?: level())
            return s
        }

        /**
         * The least alpha at which `text` over `page` reaches 4.5:1 (WCAG), blended in sRGB as the page is drawn; 1 when
         * solid text does not reach it either.
         */
        private fun leastAlpha(text: Int, page: Int): Float {
            val pageLum = luminance(page)
            fun ratio(a: Double): Double {
                fun ch(t: Int, b: Int) = Math.round(b + (t - b) * a).toInt()
                val mixed = Color.rgb(ch(Color.red(text), Color.red(page)), ch(Color.green(text), Color.green(page)), ch(Color.blue(text), Color.blue(page)))
                val l = luminance(mixed)
                return (maxOf(l, pageLum) + 0.05) / (minOf(l, pageLum) + 0.05)
            }
            if (ratio(1.0) < 4.5) return 1f
            var lo = 0.0
            var hi = 1.0
            repeat(16) { val m = (lo + hi) / 2; if (ratio(m) >= 4.5) hi = m else lo = m }
            return hi.toFloat()
        }

        /** The type size the ink lab measured its lengths at, in CSS px. */
        private const val LAB_TYPE = 17f

        /** How much of a CSS px (InkParams.css) widens the blur: none. */
        private const val GRAIN = 0f
    }
}

/** A color's relative luminance (WCAG), 0..1. */
internal fun luminance(c: Int): Double {
    fun ch(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4) }
    return 0.2126 * ch(Color.red(c)) + 0.7152 * ch(Color.green(c)) + 0.0722 * ch(Color.blue(c))
}
